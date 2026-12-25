import XCTest
import CryptoKit
@testable import ResourceAccessCore

final class AudioRevisionCheckTests: XCTestCase {
    private let oldTime = Date(timeIntervalSinceReferenceDate: 1234)
    private let newTime = Date(timeIntervalSinceReferenceDate: 5678)
    private let data = Data(repeating: 85, count: 2_100_000)
    private func hash(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
    private var old: ResourceRevision { .init(size: Int64(data.count), modifiedAt: oldTime) }
    private var candidate: ResourceMetadata {
        .init(size: Int64(data.count), isDirectory: false, revision: .init(size: Int64(data.count), modifiedAt: newTime))
    }

    private actor Reader: ResourceAdapter {
        let connection = try! SourceConnection(kind: .smb, endpoint: URL(string:"smb://sample.invalid/root")!)
        let bytes: Data
        let initial: ResourceMetadata
        var final: ResourceMetadata
        var reads = 0
        var delivered = 0
        var badBlock = false
        var shortBlock = false
        init(_ data: Data, _ initial: ResourceMetadata) { bytes = data; self.initial = initial; final = initial }
        func changeEnd(_ value: ResourceMetadata) { final = value }
        func breakBlock(truncate: Bool) { badBlock = !truncate; shortBlock = truncate }
        func metadata(at path: ResourcePath) async throws -> ResourceMetadata { final }
        func listChildren(at path: ResourcePath) async throws -> [ResourceEntry] { XCTFail(); return [] }
        func probe(at path: ResourcePath) async throws -> ResourceProbe { throw ResourceAccessError.notFound }
        func read(at path: ResourcePath, range: ByteRange, expectedRevision: ResourceRevision?) async throws -> ResourceChunk {
            XCTAssertEqual(expectedRevision, initial.revision)
            reads += 1
            let from = Int(range.offset)
            let part = bytes.subdata(in: from..<(from + range.length - (shortBlock ? 1 : 0)))
            delivered += part.count
            return .init(data: part, offset: range.offset, totalLength: Int64(bytes.count),
                         revision: badBlock ? .init(size: initial.size, modifiedAt: Date()) : initial.revision)
        }
    }

    func testPlanNeverApprovesSizeOrWeakTagAlone() {
        let known = hash(data), n = Int64(data.count)
        func plan(_ saved: String?, _ a: ResourceRevision, _ b: ResourceRevision) -> AudioRevisionCheck.Plan {
            AudioRevisionCheck.plan(expected: a, byteCount: n, savedDigest: saved,
                current: .init(size: b.size, isDirectory: false, revision: b))
        }
        XCTAssertEqual(plan(nil, old, old), .ordinary)
        XCTAssertEqual(plan(known, old, old), .ordinary)
        XCTAssertEqual(plan(nil, old, candidate.revision), .review)
        XCTAssertEqual(plan("invalid", old, candidate.revision), .review)
        XCTAssertEqual(plan(known, old, candidate.revision), .compare(known))
        XCTAssertEqual(plan(known, old, .init(size:n+1,modifiedAt:newTime)), .review)
        XCTAssertEqual(plan(known, old, .init(size:n,modifiedAt:newTime,contentHash:known)), .refresh)
        XCTAssertEqual(plan(known, old, .init(size:n,modifiedAt:newTime,contentHash:hash(Data()))), .review)
        let tag = "\"entity-v1\""
        for (name, result) in [(tag, AudioRevisionCheck.Plan.refresh), ("W/"+tag, .review)] {
            XCTAssertEqual(plan(nil, .init(size:n,etag:name,modifiedAt:oldTime),
                                      .init(size:n,etag:name,modifiedAt:newTime)), result)
        }
    }

    func testOverlappingReadsAndGaps() async throws {
        let collector = try XCTUnwrap(AudioDigestCollector(revision: old))
        func chunk(_ start: Int, _ end: Int) -> ResourceChunk {
            .init(data:data.subdata(in:start..<end),offset:Int64(start),totalLength:old.size,revision:old)
        }
        for c in [chunk(2_000_000,data.count),chunk(0,750_000),chunk(0,750_000),chunk(740_000,1_250_000)] {
            let result = await collector.accept(c)
            XCTAssertNil(result)
        }
        let result = await collector.accept(chunk(1_250_000,2_000_000))
        XCTAssertEqual(result,hash(data))
        let repeated = await collector.accept(chunk(0,data.count))
        XCTAssertNil(repeated)
        let rejected = try XCTUnwrap(AudioDigestCollector(revision:old))
        _ = await rejected.accept(.init(data:Data([0]),offset:0,totalLength:old.size,revision:candidate.revision))
        let invalid = await rejected.accept(chunk(0,data.count))
        XCTAssertNil(invalid)
    }

    func testVerifiedCopyReadsOnceThenDisappears() async throws {
        let remote = Reader(data,candidate), path = try ResourcePath("本篇/01.wav")
        var file = try await AudioRevisionCheck.verify(hash(data),adapter:remote,path:path,candidate:candidate)
        let url = try XCTUnwrap(file?.url)
        XCTAssertEqual(try Data(contentsOf:url),data)
        let count = await remote.reads, bytes = await remote.delivered
        XCTAssertEqual(count,3)
        XCTAssertEqual(bytes,data.count)
        file = nil
        XCTAssertFalse(FileManager.default.fileExists(atPath:url.path))
        let noCopy = try await AudioRevisionCheck.verify(hash(data),adapter:remote,path:path,candidate:candidate,keepTemporaryCopy:false)
        XCTAssertNil(noCopy)
    }

    func testChangedMiddleByteAndUnstableReadNeverCommit() async throws {
        let path = try ResourcePath("file.wav")
        for scenario in 0...3 {
            var bytes = data
            if scenario == 0 { bytes[1_267_004] ^= 1 }
            let r = Reader(bytes,candidate)
            if scenario == 1 { await r.changeEnd(.init(size:old.size,isDirectory:false,revision:old)) }
            if scenario > 1 { await r.breakBlock(truncate:scenario==3) }
            do {
                _ = try await AudioRevisionCheck.verify(hash(data),adapter:r,path:path,candidate:candidate)
                XCTFail("Invalid file accepted")
            } catch ResourceAccessError.resourceChanged {}
        }
    }

    func testCancelStopsAtChunkBoundary() async throws {
        let r = Reader(data,candidate)
        do {
            _ = try await AudioRevisionCheck.verify(hash(data),adapter:r,path:ResourcePath("track.wav"),candidate:candidate) {
                amount,_ in if amount > 0 { throw CancellationError() }
            }
            XCTFail("Expected cancellation")
        } catch is CancellationError {}
        let count = await r.reads
        XCTAssertEqual(count,1)
    }
}
