import Foundation

/// Coordinates directory work with streaming on the same source. The player
/// never acquires a scan permit or waits for a scan. Only new directory reads
/// are delayed; a read already in the SMB SDK must be allowed to finish.
public final class NASReadBudget: @unchecked Sendable {
    public static let shared = NASReadBudget()
    public enum Playback: Sendable { case buffering, playing }
    private struct Activity {
        let source: UUID
        let phase: Playback
        let since: ContinuousClock.Instant
        var draggingUntil: ContinuousClock.Instant?
    }

    private let lock = NSLock()
    private var sessions = [UUID: Activity]()
    public init() {}

    public func update(_ phase: Playback, source: UUID, session: UUID,
                       now: ContinuousClock.Instant = .now) {
        lock.withLock {
            // A burst of identical AVPlayer notifications must not indefinitely
            // extend the pause on a connection which is already struggling.
            if let old = sessions[session], old.source == source, old.phase == phase { return }
            sessions[session] = Activity(source: source, phase: phase, since: now)
        }
    }

    public func end(_ session: UUID) {
        lock.withLock { sessions[session] = nil }
    }

    /// Yield a reader as soon as the finger touches the slider. Keep one
    /// reader moving. An interrupted gesture cannot leave scanning throttled.
    public func prepareForSeek(_ session: UUID, now: ContinuousClock.Instant = .now) {
        lock.withLock { sessions[session]?.draggingUntil = now + .seconds(4) }
    }

    func limit(for source: UUID, idleLimit: Int = 3, now: ContinuousClock.Instant = .now) -> Int {
        lock.withLock {
            var allowed = idleLimit
            for item in sessions.values where item.source == source {
                if let until = item.draggingUntil, until > now { allowed = 1 }
                switch item.phase {
                case .buffering:
                    if item.since.duration(to: now) < .milliseconds(1250) { return 0 }
                    allowed = 1
                case .playing:
                    // Let playback refill its buffer before increasing concurrency.
                    allowed = min(allowed, item.since.duration(to: now) < .milliseconds(500) ? 1 : 2)
                }
            }
            return allowed
        }
    }
}
