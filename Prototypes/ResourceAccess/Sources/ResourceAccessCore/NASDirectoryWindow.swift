import Foundation

/// Only a full SMB walk supplies more than the three original readers.
/// Compare equal batches of completed directories, allowing for lazy connects.
/// The network operations and validation rules are identical at every width.
struct NASDirectoryWindow {
    static let maximum = 6
    private(set) var width: Int
    private let capacity: Int
    private var warmup = 12
    private var start: ContinuousClock.Instant?
    private var completed = 0
    private var previous: Duration?
    private var bestWidth = 3
    private var settled = false
    private var slowBatches = 0

    init(capacity: Int) {
        self.capacity = min(capacity, Self.maximum)
        width = min(3, self.capacity)
        settled = width == self.capacity
    }

    private mutating func resetBatch() {
        start = nil
        completed = 0
        warmup = 12
    }

    /// An extra reader that cannot connect should not discard working sessions.
    /// Its directory is retried exclusively on the primary reader by the caller.
    mutating func retireExtras() {
        width = min(3, width)
        settled = true
        previous = nil
        resetBatch()
    }

    mutating func observe(idle: Bool, backlog: Int, now: ContinuousClock.Instant = .now) {
        guard capacity > 3, !settled || width > 3 else { return }
        // Tail work, playback back-pressure and short scans are not samples.
        guard idle, backlog >= 12 else {
            resetBatch()
            previous = nil
            slowBatches = 0
            if !idle { width = 3; bestWidth = 3; settled = false }
            return
        }
        if warmup > 0 {
            warmup -= 1
            if warmup == 0 { start = now }
            return
        }
        guard let start else { return }
        completed += 1
        guard completed == 48 else { return }
        let elapsed = start.duration(to: now)
        resetBatch()
        guard elapsed > .zero else { return }
        if settled {
            if let previous, elapsed > previous * 1.5 {
                slowBatches += 1
                if slowBatches >= 2 { retireExtras() }
            } else {
                slowBatches = 0
                previous = elapsed
            }
            return
        }
        // A wider batch must improve elapsed time by at least 8%. Stop at
        // the smallest useful width. Do not churn connections on a busy NAS.
        if let previous, elapsed >= previous * 0.92 {
            width = bestWidth
            settled = true
            return
        }
        previous = elapsed
        bestWidth = width
        if width == capacity {
            settled = true
        } else {
            width = min(capacity, width == 3 ? 5 : width + 1)
        }
    }
}

/// Per-scan timing only for instrumented launches. Durations and counts are
/// the entire payload. No resource names, paths, endpoints or identifiers.
public final class NASScanMetrics: @unchecked Sendable {
    public enum Stage: String, CaseIterable, Sendable {
        case attributes, listing, directory, progress, suspended, sorting
    }
    private let lock = NSLock()
    private var samples = [Stage: [Int]]()
    private var issued = [Int](repeating: 0, count: NASDirectoryWindow.maximum + 1)
    private var retries = 0

    public init() {}

    public func record(_ stage: Stage, since start: ContinuousClock.Instant, width: Int = 0) {
        let parts = start.duration(to: .now).components
        let us = Int(parts.seconds * 1_000_000 + parts.attoseconds / 1_000_000_000_000)
        lock.withLock {
            if samples[stage, default: []].count < 10_000 { samples[stage, default: []].append(us) }
            if stage == .directory && issued.indices.contains(width) { issued[width] += 1 }
        }
    }

    func fallback() { lock.withLock { retries += 1 } }

    public func summary() -> [String] {
        let (data, issued, retries) = lock.withLock { (self.samples, self.issued, self.retries) }
        var lines = ["widths " + issued.dropFirst().map(String.init).joined(separator: " ") + " retries \(retries)"]
        for stage in Stage.allCases {
            guard let sample = data[stage], !sample.isEmpty else { continue }
            let x = sample.sorted(), n = x.count
            lines.append("\(stage.rawValue) count \(n) total \(x.reduce(0,+)) p50 \(x[(n - 1) / 2]) p95 \(x[(n * 95 - 1) / 100]) max \(x[n-1])")
        }
        return lines
    }
}
