import Foundation

/// System permission to resume is not a request to play. Keep the last explicit
/// playback intent separate from the engine, which iOS can stop independently.
struct PlaybackInterruptionState {
    private(set) var isInterrupted = false
    private var requestedItemID: UUID?
    private var interruptedItemID: UUID?

    mutating func requestPlayback(itemID: UUID?) {
        requestedItemID = itemID
        interruptedItemID = nil
        // An explicit new start supersedes the old interruption. A delayed
        // ended notification must not resume that old session a second time.
        isInterrupted = false
    }

    mutating func cancelPlaybackIntent() {
        requestedItemID = nil
        interruptedItemID = nil
    }

    mutating func begin(itemID: UUID?, wasPlaying: Bool) {
        guard !isInterrupted else { return }
        isInterrupted = true
        interruptedItemID = wasPlaying && requestedItemID == itemID ? itemID : nil
    }

    mutating func end(itemID: UUID?, systemAllowsResume: Bool, appIsActive: Bool) -> Bool {
        guard isInterrupted else { return false }
        isInterrupted = false
        let candidate = interruptedItemID
        interruptedItemID = nil
        // Background/inactive interruption endings never start audio. Consume
        // the candidate now, so returning to the app cannot revive it later.
        let resume = appIsActive && systemAllowsResume && candidate != nil
            && candidate == itemID && requestedItemID == itemID
        if !resume { requestedItemID = nil }
        return resume
    }
}

/// Poll only while the controller still owns an active play request. A playing
/// flag alone cannot tell us that either decoder is advancing. No delayed tasks
/// are allowed to survive a pause, new selection or an external interruption.
struct AudioProgressMonitor {
    enum Action { case wait, retry, stop }
    private var position: Int?
    private var since: TimeInterval = 0
    private var retried = false
    private var advancingSince: TimeInterval?

    mutating func sample(positionMS: Int, uptime: TimeInterval, buffering: Bool, network: Bool) -> Action {
        guard let previous = position, uptime >= since else {
            position = positionMS
            since = uptime
            return .wait
        }
        if positionMS > previous {
            if advancingSince == nil || uptime - since > 0.75 { advancingSince = uptime }
            if let advancingSince, uptime - advancingSince >= 2 { retried = false }
            position = positionMS
            since = uptime
            return .wait
        }
        // A single sample after a retry is not enough to re-arm recovery.
        if uptime - since > 0.75 { advancingSince = nil }
        let timeout: TimeInterval = retried ? (network ? 12 : 4) : (buffering ? 10 : 2)
        guard uptime - since >= timeout else { return .wait }
        if retried { return .stop }
        retried = true
        position = nil
        return .retry
    }

    /// A seek has its own timeout. Keep any outstanding retry budget.
    mutating func suspend() {
        position = nil
        advancingSince = nil
    }
}
