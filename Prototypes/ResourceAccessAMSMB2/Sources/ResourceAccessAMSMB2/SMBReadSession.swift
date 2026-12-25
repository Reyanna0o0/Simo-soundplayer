import Foundation
import ResourceAccessCore
import ResourceAccessSMB

/// Scoped to one adapter. The SDK must not be disconnected while it is serving
/// another request. Holding a lease across awaits also prevents duplicate opens.
actor SMBReadSession<Client: Sendable> {
    typealias Open = @Sendable (SMBRequest) async throws -> Client
    typealias Close = @Sendable (Client) async -> Void
    private let open: Open
    private let close: Close
    private let idleNanoseconds: UInt64
    private var active: (binding: Binding, client: Client)?
    private var expiry: Task<Void, Never>?
    private var leased = false
    private var waiters: [(id: UUID, continuation: CheckedContinuation<Void, Error>)] = []

    /// Compare the exact credential bytes, including Unicode normalization. No
    /// values or fingerprints are logged, encoded, or shared across adapters.
    private struct Binding {
        let configuration: SMBConnectionConfiguration
        let credential: ResourceCredential?
        func accepts(_ request: SMBRequest) -> Bool {
            guard configuration == request.configuration else { return false }
            switch (credential, request.credential) {
            case (nil, nil): return true
            case let (.usernamePassword(a, b, c), .usernamePassword(x, y, z)):
                return a.utf8.elementsEqual(x.utf8) && b.utf8.elementsEqual(y.utf8)
                    && (c ?? "").utf8.elementsEqual((z ?? "").utf8)
            default: return false
            }
        }
    }

    init(idleNanoseconds: UInt64 = 20_000_000_000, open: @escaping Open, close: @escaping Close) {
        self.idleNanoseconds = idleNanoseconds
        self.open = open
        self.close = close
    }

    func read<Value: Sendable>(_ request: SMBRequest,
                              perform: @Sendable (Client) async throws -> Value) async throws -> Value {
        try await acquire()
        defer { release() }
        try Task.checkCancellation()
        if active?.binding.accepts(request) == false { discard() }
        let reused = active != nil
        for attempt in 0...1 {
            try Task.checkCancellation()
            if active == nil {
                let client = try await open(request)
                active = (Binding(configuration: request.configuration, credential: request.credential), client)
            }
            guard let client = active?.client else { throw SMBTransportError.unavailable }
            try Task.checkCancellation()
            let result: Value
            do {
                result = try await perform(client)
            } catch {
                discard()
                try Task.checkCancellation()
                let failure = AMSMB2Transport.transportError(error)
                // A sleeping NAS may have closed an idle socket. Never replay
                // authentication, permission, revision failures or writes.
                if reused && attempt == 0 && (failure == .unavailable || failure == .timedOut) { continue }
                throw error
            }
            try Task.checkCancellation()
            return result
        }
        throw SMBTransportError.unavailable
    }

    private func acquire() async throws {
        try Task.checkCancellation()
        if !leased {
            leased = true
            expiry?.cancel()
            expiry = nil
            return
        }
        let id = UUID()
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in waiters.append((id, continuation)) }
        } onCancel: {
            Task { await self.cancelWaiter(id) }
        }
    }

    private func cancelWaiter(_ id: UUID) {
        guard let index = waiters.firstIndex(where: { $0.id == id }) else { return }
        waiters.remove(at: index).continuation.resume(throwing: CancellationError())
    }

    private func release() {
        if !waiters.isEmpty {
            waiters.removeFirst().continuation.resume()
            return
        }
        leased = false
        guard active != nil else { return }
        expiry = Task { [weak self, idleNanoseconds] in
            try? await Task.sleep(nanoseconds: idleNanoseconds)
            guard !Task.isCancelled else { return }
            await self?.expire()
        }
    }

    private func expire() {
        guard !leased, !Task.isCancelled else { return }
        discard()
    }

    private func discard() {
        expiry?.cancel()
        expiry = nil
        guard let old = active?.client else { return }
        active = nil
        Task { [close] in await close(old) }
    }

    deinit {
        expiry?.cancel()
        if let old = active?.client { Task { [close] in await close(old) } }
    }
}
