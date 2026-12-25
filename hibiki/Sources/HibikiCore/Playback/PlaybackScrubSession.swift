import Foundation

/// A drag preview belongs to one queue entry. A seek is committed once,
/// independently of when the underlying player finishes moving.
public struct PlaybackScrubSession: Sendable {
    public struct Commit: Equatable, Sendable {
        public let positionMS: Int
        fileprivate let item: UUID
        fileprivate let token: UUID
    }

    private var preview: (item: UUID, position: Int)?
    private var committed: Commit?

    public init() {}

    public func displayedPosition(for item: UUID?, fallback: Int) -> Int {
        guard let preview, preview.item == item else { return fallback }
        return preview.position
    }

    // Some iOS versions send end → begin → the same value synchronously.
    // A begin without a changed value must never freeze the clock.
    public mutating func change(to position: Int, for item: UUID) {
        if let committed, committed.item == item && committed.positionMS == position { return }
        committed = nil
        preview = (item, position)
    }

    public mutating func finish(for item: UUID) -> Commit? {
        guard let preview, preview.item == item else { return nil }
        self.preview = nil
        let result = Commit(positionMS: preview.position, item: item, token: UUID())
        committed = result
        return result
    }

    /// Only suppress the duplicate write for the current main-queue turn.
    /// Never erase another drag or a different item's preview.
    public mutating func endTurn(_ commit: Commit) {
        if committed == commit { committed = nil }
    }

    public mutating func cancel() {
        preview = nil
        committed = nil
    }
}
