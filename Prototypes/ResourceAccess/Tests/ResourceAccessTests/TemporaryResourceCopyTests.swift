import Foundation
import XCTest
import CryptoKit
@testable import ResourceAccessCore

private actor ForegroundCopyFixture: ResourceAdapter {
    enum Failure { case none, truncated, redirectedOffset, size, changed, finalChanged, noSize, empty, folder }
    nonisolated let connection = try! SourceConnection(kind: .smb, endpoint: URL(string:"smb://example.invalid/share/")!)
    let bytes: Data
    let failure: Failure
    let modified = Date(timeIntervalSince1970: 1_000)
    var starts: [Int64] = []
    var stats = 0
    var progressValues = [Int64]()

    init(_ mode: Failure = .none) {
        failure = mode
        bytes = mode == .empty ? Data() : Data(repeating: 0x37, count: ByteRange.maximumLength) + Data([1,2,3,4])
    }
    func note(_ done: Int64) { progressValues.append(done) }
    func metadata(at path: ResourcePath) async throws -> ResourceMetadata {
        stats += 1
        let size = failure == .noSize ? nil : Int64(bytes.count)
        let changed = failure == .finalChanged && stats > 1
        return .init(size: size, isDirectory: failure == .folder,
                     revision: .init(size: size, modifiedAt: changed ? modified.addingTimeInterval(60) : modified))
    }
    func read(at path: ResourcePath, range: ByteRange, expectedRevision: ResourceRevision?) async throws -> ResourceChunk {
        starts.append(range.offset)
        let n = failure == .truncated ? range.length - 1 : range.length
        let start = Int(range.offset)
        let size = Int64(bytes.count)
        return .init(data: Data(bytes[start..<(start+n)]), offset: failure == .redirectedOffset ? 1 : range.offset,
                     totalLength: failure == .size ? size + 1 : size,
                     revision: .init(size: size, modifiedAt: failure == .changed ? modified.addingTimeInterval(60) : modified))
    }
    func listChildren(at path: ResourcePath) async throws -> [ResourceEntry] { fatalError("No directory walk") }
    func probe(at path: ResourcePath) async throws -> ResourceProbe { fatalError("No side probes") }
}

final class TemporaryResourceCopyTests: XCTestCase {
    let path = try! ResourcePath("作品/音声 + #100%/選択.wav")
    func target() throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("simo-copy-" + UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: folder) }
        return folder.appendingPathComponent("選択 + #100%.wav")
    }
    func files(_ url: URL) throws -> [String] {
        try FileManager.default.contentsOfDirectory(atPath: url.deletingLastPathComponent().path)
    }
    func testSMBFileIsAtomicBoundedAndComplete() async throws {
        let source = ForegroundCopyFixture(), url = try target()
        let bytes = source.bytes
        let hash = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        try await TemporaryResourceCopy.write(from: source, path: path, to: url,
            expectedRevision: .init(size: Int64(bytes.count), contentHash: hash)) { value, total in
            XCTAssertFalse(FileManager.default.fileExists(atPath: url.path))
            XCTAssertEqual(total, Int64(bytes.count))
            await source.note(value)
        }
        let starts = await source.starts, progress = await source.progressValues
        XCTAssertEqual(starts, [0, 1_048_576])
        XCTAssertEqual(progress,[0,1_048_576,1_048_580])
        XCTAssertEqual(try Data(contentsOf: url),bytes)
        XCTAssertEqual(try files(url), [url.lastPathComponent])
    }
    func testRejectsMissingOrMutatedDataAndTruncatedReadsWithoutPublishing() async throws {
        for failure: ForegroundCopyFixture.Failure in [.truncated, .redirectedOffset, .size, .changed, .finalChanged, .noSize, .folder] {
            let source = ForegroundCopyFixture(failure), url = try target()
            do {
                try await TemporaryResourceCopy.write(from: source, path: path, to: url)
                XCTFail("Unexpected successful copy \(failure)")
            } catch is ResourceAccessError {}
            XCTAssertEqual(try files(url), [])
        }
    }
    func testCancellationStopsAtFirstChunkAndRemovesPartial() async throws {
        let source = ForegroundCopyFixture(), url = try target()
        let task = Task {
            try await TemporaryResourceCopy.write(from: source, path: path, to: url) { count,_ in
                if count > 0 { withUnsafeCurrentTask { $0?.cancel() } }
            }
        }
        do { _ = try await task.value; XCTFail("Published canceled copy") } catch is CancellationError {}
        let starts = await source.starts
        XCTAssertEqual(starts,[0])
        XCTAssertEqual(try files(url), [])
    }
    func testEarlyRefusalAndExistingFileProtection() async throws {
        let source = ForegroundCopyFixture(), url = try target()
        do { try await TemporaryResourceCopy.write(from: source, path: path, to: url, byteLimit: 1); XCTFail() }
        catch ResourceAccessError.limitExceeded {}
        do { try await TemporaryResourceCopy.write(from: source, path: path, to: url, expectedRevision: .init(size: 132)); XCTFail() }
        catch ResourceAccessError.resourceChanged {}
        let bytes = Data("keep".utf8)
        try bytes.write(to: url)
        do { try await TemporaryResourceCopy.write(from: source, path: path, to: url); XCTFail() }
        catch let e as CocoaError { XCTAssertEqual(e.code,.fileWriteFileExists) }
        XCTAssertEqual(try Data(contentsOf: url), bytes)
        let starts = await source.starts
        XCTAssertEqual(starts,[])
    }
    func testExpectedDigestMustMatch() async throws {
        let source = ForegroundCopyFixture(), url = try target()
        do { try await TemporaryResourceCopy.write(from: source, path: path, to: url, expectedRevision: .init(contentHash: String(repeating:"0",count:64))); XCTFail() }
        catch ResourceAccessError.resourceChanged {}
        XCTAssertEqual(try files(url), [])
    }
    func testEmptyCompanionFileIsVisibleAndNeedsNoByteRead() async throws {
        let source = ForegroundCopyFixture(.empty), url = try target()
        try await TemporaryResourceCopy.write(from:source, path:path, to:url)
        XCTAssertEqual(try Data(contentsOf:url),Data())
        let starts = await source.starts
        XCTAssertEqual(starts,[])
    }
}

extension TemporaryResourceCopyTests {
    func testNormalClipCopyAlsoLearnsContentWithoutExtraRead() async throws {
        let source = ForegroundCopyFixture(), url = try target()
        let snapshot = ResourceRevision(size: Int64(source.bytes.count), modifiedAt: source.modified)
        let proof = try await TemporaryResourceCopy.write(from: source, path: path, to: url,
            expectedRevision: snapshot, computeSHA256: true)
        let actual = SHA256.hash(data: source.bytes).map { String(format: "%02x", $0) }.joined()
        let offsets = await source.starts, stats = await source.stats
        XCTAssertEqual(proof, actual)
        XCTAssertEqual(offsets, [0, 1_048_576])
        XCTAssertEqual(stats, 2)
    }
}
