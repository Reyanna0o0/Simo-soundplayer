import Foundation
import XCTest
@testable import ResourceAccessCore

final class NASReadBudgetTests: XCTestCase {
    private actor Counter {
        var visits = [String: Int]()
        var lanes = Set<Int>()
        var maxReaders = 0
        var overlap = false

        func enter(_ path: String, lane: Int) {
            visits[path, default: 0] += 1
            if !lanes.insert(lane).inserted { overlap = true }
            maxReaders = max(maxReaders, lanes.count)
        }
        func leave(_ lane: Int) { lanes.remove(lane) }
        func result() -> (Int, Bool, Int, Int, Int) {
            (maxReaders, overlap, visits.count, visits.values.reduce(0,+), lanes.count)
        }
    }

    private struct Reader: ResourceAdapter {
        let connection: SourceConnection
        let counter: Counter
        let lane: Int
        var failure: ResourceAccessError? = nil
        var delay: Duration = .milliseconds(3)
        func metadata(at path: ResourcePath) async throws -> ResourceMetadata { throw ResourceAccessError.notFound }
        func probe(at path: ResourcePath) async throws -> ResourceProbe { throw ResourceAccessError.notFound }
        func read(at path: ResourcePath, range: ByteRange, expectedRevision: ResourceRevision?) async throws -> ResourceChunk {
            XCTFail("Indexing must not read file contents")
            throw ResourceAccessError.notFound
        }

        func listChildren(at path: ResourcePath) async throws -> [ResourceEntry] {
            await counter.enter(path.string, lane: lane)
            do { try await Task.sleep(for: delay) }
            catch { await counter.leave(lane); throw error }
            await counter.leave(lane)
            if let failure { throw failure }
            let names: [String]
            switch path.components.count {
            case 0: names = (0..<24).map { "RJ\(100000 + $0)" }
            case 1: names = ["WAV", "MP3", "特典"]
            default: names = ["01.wav", "02.mp3", "台本.txt", "插图.png", "opaque.xyz", "empty.wav"]
            }
            return try names.map { name in
                let size: Int64 = name == "empty.wav" ? 0 : 4096
                return ResourceEntry(path: try path.appending(name),
                    metadata: .init(size: size, isDirectory: path.components.count < 2))
            }
        }
    }

    private func source() throws -> SourceConnection {
        try SourceConnection(kind: .smb, endpoint: URL(string: "smb://test.invalid/fixture")!)
    }
    private func run(_ readers: [Reader], budget: NASReadBudget? = nil,
                     maximum: Int = 10_000) async throws -> NASFolderListing.Result {
        try await NASFolderListing.scan(adapter: readers[0], root: .root, singleWork: false,
            supported: ["wav", "mp3"], maxDirectories: maximum, companions: Array(readers.dropFirst()), budget: budget)
    }
    private func set(_ source: SourceConnection, _ counter: Counter) -> [Reader] {
        (0..<3).map { Reader(connection: source, counter: counter, lane: $0) }
    }

    func testDirectoryInventoryExactlyMatchesSerialTraversal() async throws {
        let connection = try source()
        let serial = set(connection, Counter())
        let counter = Counter()
        let before = ContinuousClock.now
        let baseline = try await run([serial[0]])
        let middle = ContinuousClock.now
        let fast = try await run(set(connection, counter))
        let after = ContinuousClock.now
        print("BENCH53 synthetic 97 directories, 3 ms latency",before.duration(to: middle),middle.duration(to: after))
        XCTAssertEqual(fast.folders, baseline.folders)
        XCTAssertEqual(fast.folders.count, 24)
        XCTAssertEqual(fast.folders.flatMap(\.audio).count, 144)
        XCTAssertEqual(fast.folders.flatMap { $0.otherFiles ?? [] }.count, 288)
        XCTAssertEqual(fast.skippedEmpty, 72)
        XCTAssertEqual(fast.directoriesRead, 97)
        let stats = await counter.result()
        XCTAssertEqual(stats.0, 3)
        XCTAssertFalse(stats.1)
        XCTAssertEqual(stats.2, 97)
        XCTAssertEqual(stats.3, 97)
        XCTAssertEqual(stats.4, 0)
    }

    func testBudgetIsLocalBoundedAndScopedToSession() throws {
        let b = NASReadBudget(), s = UUID(), a = UUID(), next = UUID(), now = ContinuousClock.now
        b.update(.buffering, source: s, session: a, now: now)
        b.update(.buffering, source: s, session: a, now: now + .seconds(1))
        XCTAssertEqual(b.limit(for: s, now: now + .seconds(1)), 0)
        XCTAssertEqual(b.limit(for: UUID(), now: now), 3)
        XCTAssertEqual(b.limit(for: s, now: now + .seconds(2)), 1)
        b.update(.playing, source: s, session: next, now: now)
        b.end(a)
        XCTAssertEqual(b.limit(for: s, now: now), 1)
        XCTAssertEqual(b.limit(for: s, now: now + .seconds(1)), 2)
        b.end(next)
        XCTAssertEqual(b.limit(for: s, now: now), 3)
    }

    func testPlayingKeepsTwoReadersAndSeekPausesNewWork() async throws {
        let connection = try source(), counter = Counter(), budget = NASReadBudget(), session = UUID()
        let readers = set(connection, counter)
        budget.update(.buffering, source: connection.id, session: session)
        let scan = Task { try await run(readers, budget: budget) }
        try await Task.sleep(for: .milliseconds(60))
        let start = await counter.result()
        XCTAssertEqual(start.2, 0)
        budget.update(.playing, source: connection.id, session: session, now: .now - .seconds(1))
        let result = try await scan.value
        let end = await counter.result()
        XCTAssertEqual(end.0, 2)
        XCTAssertEqual(result.directoriesRead, 97)
    }

    func testSaturatedExtraSessionFallsBackAndPermissionsNeverRetry() async throws {
        let connection = try source(), counter = Counter()
        var readers = set(connection,counter)
        readers[1].failure = .temporarilyUnavailable
        let ok = try await run(readers)
        let end = await counter.result()
        XCTAssertEqual(ok.directoriesRead, 97)
        XCTAssertEqual(end.3, 98)
        XCTAssertEqual(end.4, 0)
        readers[1].failure = .permissionDenied
        do { _ = try await run(readers); XCTFail("Should not retry a denied directory") }
        catch ResourceAccessError.permissionDenied {}
        let drained = await counter.result()
        XCTAssertEqual(drained.4, 0)
    }

    func testCancellationLimitsAndSourceIsolation() async throws {
        let connection = try source(), counter = Counter(), budget = NASReadBudget()
        var readers = set(connection,counter)
        budget.update(.buffering, source: connection.id, session: UUID())
        let active = readers
        let task = Task { try await run(active, budget: budget) }
        try await Task.sleep(for: .milliseconds(15))
        task.cancel()
        do { _ = try await task.value; XCTFail("Expected cancellation") }
        catch is CancellationError {}
        do { _ = try await run(readers, maximum: 4); XCTFail("Directory limit not honored") }
        catch ResourceAccessError.limitExceeded {}
        let count = await counter.result()
        XCTAssertEqual(count.4,0)
        readers[2] = Reader(connection: try source(), counter: counter, lane: 2)
        do { _ = try await run(readers); XCTFail("Cannot mix connection snapshots") }
        catch ResourceAccessError.invalidConfiguration {}
        let done = await counter.result()
        XCTAssertEqual(count.3,done.3)
    }

    private func batch(_ milliseconds: Int, _ window: inout NASDirectoryWindow) {
        let origin = ContinuousClock.now
        for i in 0..<60 {
            window.observe(idle: true, backlog: 220, now: origin + .milliseconds(i * milliseconds))
        }
    }

    func testWindowGrowsOnlyOnThroughputAndRetiresSlowReaders() {
        var w = NASDirectoryWindow(capacity: 6)
        XCTAssertEqual(w.width, 3)
        for _ in 0..<160 { w.observe(idle: true, backlog: 4) }
        XCTAssertEqual(w.width, 3)
        batch(12, &w); XCTAssertEqual(w.width, 5)
        batch(8, &w); XCTAssertEqual(w.width, 6)
        batch(8, &w); XCTAssertEqual(w.width, 5)
        batch(19, &w); batch(18, &w); XCTAssertEqual(w.width, 3)
        var slow = NASDirectoryWindow(capacity: 6)
        batch(9, &slow); batch(12, &slow)
        XCTAssertEqual(slow.width, 3)
        var busy = NASDirectoryWindow(capacity: 6)
        batch(9, &busy)
        busy.observe(idle: false, backlog: 50)
        XCTAssertEqual(busy.width, 3)
        batch(10, &busy); batch(7, &busy); batch(5, &busy)
        XCTAssertEqual(busy.width, 6)
    }

    func testSliderPreemptsWithoutHoldingAStaleLease() {
        let b = NASReadBudget(), src = UUID(), s = UUID(), t = ContinuousClock.now
        b.update(.playing, source: src, session: s, now: t - .seconds(3))
        XCTAssertEqual(b.limit(for: src, idleLimit: 6, now: t), 2)
        b.prepareForSeek(s, now: t)
        XCTAssertEqual(b.limit(for: src, idleLimit: 6, now: t), 1)
        XCTAssertEqual(b.limit(for: UUID(), idleLimit: 6, now: t), 6)
        XCTAssertEqual(b.limit(for: src, idleLimit: 6, now: t + .seconds(5)), 2)
        b.prepareForSeek(s, now: t)
        b.update(.buffering, source: src, session: s, now: t)
        XCTAssertEqual(b.limit(for: src, idleLimit: 6, now: t), 0)
        b.end(s)
        b.prepareForSeek(s)
        XCTAssertEqual(b.limit(for: src, idleLimit: 6), 6)
    }

    private struct Library: ResourceAdapter {
        let connection: SourceConnection
        let counter: Counter
        let lane: Int
        var failure: ResourceAccessError?
        func metadata(at path: ResourcePath) async throws -> ResourceMetadata { throw ResourceAccessError.notFound }
        func probe(at path: ResourcePath) async throws -> ResourceProbe { throw ResourceAccessError.notFound }
        func read(at path: ResourcePath, range: ByteRange, expectedRevision: ResourceRevision?) async throws -> ResourceChunk {
            XCTFail("No media reads allowed during full refresh")
            throw ResourceAccessError.notFound
        }
        func listChildren(at path: ResourcePath) async throws -> [ResourceEntry] {
            await counter.enter(path.string, lane: lane)
            do { try await Task.sleep(for: .milliseconds(2)) }
            catch { await counter.leave(lane); throw error }
            await counter.leave(lane)
            if let failure { throw failure }
            let names: [String]
            switch path.components.count {
            case 0: names = (0..<108).map { "RJ\(100000 + $0)" }
            case 1:
                let work = Int(path.components[0].dropFirst(2))! - 100000
                let start = work * 11 + min(34,work)
                names = (start..<(start + (work < 34 ? 12 : 11))).map(String.init)
            default:
                let i = Int(path.components[1])!
                names = ["01.wav","台本.txt","插图.png","opaque.xyz"] + (i < 657 ? ["02.mp3"] : []) + (i < 133 ? ["特典.pdf"] : [])
            }
            return try names.map {
                ResourceEntry(path: try path.appending($0), metadata: .init(size: 400, isDirectory: path.components.count < 2))
            }
        }
    }

    private func walk(_ connection: SourceConnection, _ count: Int, _ counter: Counter, _ metrics: NASScanMetrics,
                      _ budget: NASReadBudget, extraFailure: ResourceAccessError? = nil) async throws -> NASFolderListing.Result {
        let readers = (0..<count).map { Library(connection: connection, counter: counter, lane: $0, failure: $0 == 3 ? extraFailure : nil) }
        return try await NASFolderListing.scan(adapter: readers[0], root: .root, singleWork: false, supported: ["wav","mp3"],
            companions: Array(readers.dropFirst()), budget: budget, metrics: metrics)
    }

    func testFullInventoryUnderVariableConcurrency() async throws {
        let connection = try source(), budget = NASReadBudget(), metrics = NASScanMetrics(), counter = Counter()
        let a = ContinuousClock.now
        let old = try await walk(connection,3,Counter(),NASScanMetrics(),budget)
        let b = ContinuousClock.now
        let result = try await walk(connection,6,counter,metrics,budget)
        let c = ContinuousClock.now
        print("BENCH55 simulated", a.duration(to:b), b.duration(to:c), metrics.summary())
        XCTAssertEqual(result.folders,old.folders)
        XCTAssertEqual(result.directoriesRead,1331)
        XCTAssertEqual(result.folders.count,108)
        XCTAssertEqual(result.folders.flatMap(\.audio).count,1879)
        XCTAssertEqual(result.folders.flatMap { $0.otherFiles ?? [] }.count,3799)
        let stats = await counter.result()
        XCTAssertTrue((4...6).contains(stats.0))
        XCTAssertFalse(stats.1)
        XCTAssertEqual(stats.2,1331)
        XCTAssertEqual(stats.3,1331)
        XCTAssertEqual(stats.4,0)
        XCTAssertFalse(metrics.summary().joined().contains("RJ"))
        let saturated = Counter()
        let recovered = try await walk(connection,6,saturated,NASScanMetrics(),budget,extraFailure:.temporarilyUnavailable)
        XCTAssertEqual(result.folders,recovered.folders)
        let end = await saturated.result()
        XCTAssertEqual(end.3,1332)
        XCTAssertEqual(end.4,0)
        do {
            _ = try await walk(connection,6,Counter(),NASScanMetrics(),budget,extraFailure:.permissionDenied)
            XCTFail("Permission errors must never be retried")
        } catch ResourceAccessError.permissionDenied {}
        do {
            _ = try await walk(connection,7,Counter(),NASScanMetrics(),budget)
            XCTFail("Oversized reader set accepted")
        } catch ResourceAccessError.invalidConfiguration {}
        let active = Counter()
        budget.update(.playing, source: connection.id, session: UUID(), now: .now - .seconds(2))
        let playing = try await walk(connection,6,active,NASScanMetrics(),budget)
        let restricted = await active.result()
        XCTAssertEqual(restricted.0,2)
        XCTAssertEqual(playing.folders,old.folders)
    }
}
