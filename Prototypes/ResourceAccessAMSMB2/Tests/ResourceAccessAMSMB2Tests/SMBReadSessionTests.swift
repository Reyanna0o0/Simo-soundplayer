import Foundation
import XCTest
import ResourceAccessCore
import ResourceAccessSMB
@testable import ResourceAccessAMSMB2

private actor ConnectionObserver {
    var opens = 0
    var closes: [Int] = []
    var running = 0
    var maxRunning = 0
    func open() -> Int { opens += 1; return opens }
    func close(_ id: Int) { closes.append(id) }
    func enter() { running += 1; maxRunning = max(maxRunning, running) }
    func leave() { running -= 1 }
    nonisolated func session(_ idle: UInt64 = 10_000_000_000) -> SMBReadSession<Int> {
        SMBReadSession(idleNanoseconds: idle, open: { _ in await self.open() }, close: { await self.close($0) })
    }
}

final class SMBReadSessionTests: XCTestCase {
    private func request(_ path: String = "Music/track.wav", password: String? = "fixture",
                         share: String = "Music", encrypted: Bool = false) throws -> SMBRequest {
        let source = try SourceConnection(kind: .smb, endpoint: URL(string: "smb://localhost/\(share)")!)
        return SMBRequest(configuration: try SMBConnectionConfiguration(connection: source, requiresEncryption: encrypted),
                          path: try ResourcePath(path),
                          credential: password.map { .usernamePassword(username: "probe", password: $0) })
    }

    func testStatListAndRangeWorkShareOneLeaseButDoNotCrossBinding() async throws {
        let observer = ConnectionObserver(), session = observer.session()
        let requests = try [request(), request("Music"), request("Other/track.mp3"), request(password: "a"),
            request(password: nil), request(password: nil, share: "Other"),
            request(password: nil, share: "Other", encrypted: true),
            request(password: "\u{00e9}"), request(password: "e\u{0301}")]
        var ids: [Int] = []
        for row in requests { ids.append(try await session.read(row) { $0 }) }
        XCTAssertEqual(ids, [1, 1, 1, 2, 3, 4, 5, 6, 7])
    }

    func testParallelRequestsDoNotDisconnectOneAnother() async throws {
        let observer = ConnectionObserver(), session = observer.session(), row = try request()
        try await withThrowingTaskGroup(of: Void.self) { group in
            for _ in 0..<32 {
                group.addTask {
                    let client = try await session.read(row) { id in
                        await observer.enter()
                        try await Task.sleep(nanoseconds: 500_000)
                        await observer.leave()
                        return id
                    }
                    XCTAssertEqual(client, 1)
                }
            }
            try await group.waitForAll()
        }
        let maximum = await observer.maxRunning
        XCTAssertEqual(maximum, 1)
    }

    func testIdleConnectionExpiresAndIsClosed() async throws {
        let observer = ConnectionObserver(), session = observer.session(10_000_000), row = try request()
        _ = try await session.read(row) { $0 }
        for _ in 0..<100 {
            if await !observer.closes.isEmpty { break }
            try await Task.sleep(nanoseconds: 5_000_000)
        }
        let closes = await observer.closes
        XCTAssertEqual(closes, [1])
        let next = try await session.read(row) { $0 }
        XCTAssertEqual(next, 2)
    }

    func testLoopbackSocketHangupIsRetryableButGenericSDKFailureIsNot() {
        let hangup = NSError(domain: NSPOSIXErrorDomain, code: Int(EPERM), userInfo: [
            NSLocalizedDescriptionKey: "Error code 1: smb2_service: POLLHUP, socket error."
        ])
        XCTAssertEqual(AMSMB2Transport.transportError(hangup), .unavailable)
        let other = NSError(domain: NSPOSIXErrorDomain, code: Int(EPERM), userInfo: [
            NSLocalizedDescriptionKey: "SMB response validation failed"
        ])
        XCTAssertEqual(AMSMB2Transport.transportError(other), .invalidResponse)
    }

    func testStaleSocketGetsOneFreshConnectionAndNoOtherRetry() async throws {
        let observer = ConnectionObserver(), session = observer.session(), row = try request()
        _ = try await session.read(row) { $0 }
        let second = try await session.read(row) { id in
            if id == 1 { throw SMBTransportError.unavailable }
            return id
        }
        XCTAssertEqual(second, 2)
        do {
            _ = try await session.read(row) { _ -> Int in throw SMBTransportError.timedOut }
            XCTFail("Only one retry is allowed")
        } catch { XCTAssertEqual(error as? SMBTransportError, .timedOut) }
        let opens = await observer.opens
        XCTAssertEqual(opens, 3)
    }

    func testAuthenticationAndRevisionFailuresAreNeverReplayed() async throws {
        for error in [SMBTransportError.authenticationRequired, .permissionDenied, .notFound,
                      .resourceChanged, .invalidResponse, .cancelled] {
            let observer = ConnectionObserver(), session = observer.session(), row = try request()
            _ = try await session.read(row) { $0 }
            do {
                _ = try await session.read(row) { _ -> Int in throw error }
                XCTFail("A rejected read must fail")
            } catch let failure { XCTAssertEqual(failure as? SMBTransportError, error) }
            let count = await observer.opens
            XCTAssertEqual(count, 1)
        }
    }

    func testCancelledWaiterNeverTakesOverConnection() async throws {
        let observer = ConnectionObserver(), session = observer.session(), row = try request()
        let occupying = Task {
            try await session.read(row) { id in
                await observer.enter()
                try await Task.sleep(nanoseconds: 80_000_000)
                await observer.leave()
                return id
            }
        }
        while await observer.running == 0 { await Task.yield() }
        let waiting = Task { try await session.read(row) { id in XCTFail("Cancelled operation executed"); return id } }
        try await Task.sleep(nanoseconds: 1_000_000)
        waiting.cancel()
        do { _ = try await waiting.value; XCTFail() } catch is CancellationError {}
        let first = try await occupying.value
        let next = try await session.read(row) { $0 }
        XCTAssertEqual(first, next)
    }

    func testLoopbackProductionSessionReadsRangesAndRejectsRotatedPassword() async throws {
        let env = ProcessInfo.processInfo.environment
        guard env["SUMO_SMB_LOOPBACK_SMOKE"] == "1" else { throw XCTSkip("Local SMB fixture not started") }
        let port = Int(env["SUMO_SMB_LOOPBACK_PORT"] ?? "14455") ?? 14455
        guard (1024...65535).contains(port) else { throw SMBTransportError.invalidResponse }
        let ref = CredentialReference("loopback-test")
        let credentials = InMemoryCredentialStore()
        await credentials.set(.usernamePassword(username: "probe", password: "fixture-only"), for: ref)
        let source = try SourceConnection(kind: .smb, endpoint: URL(string: "smb://127.0.0.1:\(port)/Probe")!,
                                          credentialReference: ref)
        let adapter = try SMBResourceAdapter(connection: source, credentialProvider: credentials,
                                             transport: AMSMB2Transport(operationTimeout: 5))
        let path = try ResourcePath("fixture.bin")
        let entries = try await adapter.listChildren(at: .root)
        let file = try XCTUnwrap(entries.first { $0.path == path })
        for offset in [0, 8192, 32768, 16384, 65530] {
            let range = try ByteRange(offset: Int64(offset), length: 4096)
            let chunk = try await adapter.read(at: path, range: range, expectedRevision: file.metadata.revision)
            XCTAssertEqual(chunk.data, Data((offset..<min(offset + 4096, 65536)).map { UInt8($0 % 251) }))
        }
        await credentials.set(.usernamePassword(username: "probe", password: "invalid-test"), for: ref)
        do {
            _ = try await adapter.metadata(at: path)
            XCTFail("Changing credentials should not keep using the authenticated session")
        } catch { XCTAssertEqual(error as? ResourceAccessError, .authorizationRequired) }
    }
}
