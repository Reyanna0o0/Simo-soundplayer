import Foundation
import CryptoKit

private extension SHA256 {
    mutating func hexDigest() -> String {
        finalize().map { String(format: "%02x", $0) }.joined()
    }
}

/// A single AVAsset can request the header, tail and overlapping byte ranges
/// out of order. Only a contiguous prefix starting at byte zero contributes to
/// the hash. Gaps, canceled reads and duplicate bytes never count as coverage.
public actor AudioDigestCollector {
    private let revision: ResourceRevision
    private let size: Int64
    private var next: Int64 = 0
    private var state = SHA256()
    private var pending = [Int64: Data]()
    private var pendingSize = 0
    private var closed = false

    public init?(revision: ResourceRevision) {
        guard let size = revision.size, size > 0, revision.contentHash == nil,
              revision.modifiedAt != nil || revision.strongETag != nil else { return nil }
        self.size = size
        self.revision = revision
    }

    /// Keep at most 2 MiB of out-of-order data. A gap larger than the budget
    /// may prevent learning a fingerprint, but never triggers additional I/O.
    public func accept(_ chunk: ResourceChunk) -> String? {
        guard !closed else { return nil }
        let start = chunk.offset, data = chunk.data
        guard chunk.revision == revision, chunk.totalLength == size, start >= 0,
              start < size, !data.isEmpty, Int64(data.count) <= size - start else {
            closed = true
            pending.removeAll()
            return nil
        }
        if start > next {
            let old = pending[start]?.count ?? 0
            guard data.count > old, pending.count < 24,
                  pendingSize - old + data.count <= 2 * 1_024 * 1_024 else { return nil }
            pending[start] = data
            pendingSize += data.count - old
            return nil
        }
        absorb(data, offset: start)
        while let offset = pending.keys.min(), offset <= next, let block = pending.removeValue(forKey: offset) {
            pendingSize -= block.count
            absorb(block, offset: offset)
        }
        guard next == size else { return nil }
        closed = true
        pending.removeAll()
        return state.hexDigest()
    }

    private func absorb(_ data: Data, offset: Int64) {
        let end = offset + Int64(data.count)
        guard end > next else { return }
        state.update(data: data.dropFirst(Int(next - offset)))
        next = end
    }
}

/// A verified temporary file is owned only by the current player. It never
/// becomes an offline download or a persistent location in the library.
public final class VerifiedAudioCopy: Sendable {
    public let url: URL

    fileprivate init?(path: ResourcePath, size: Int64) {
        let fm = FileManager.default, dir = fm.temporaryDirectory
        let ext = (path.string as NSString).pathExtension
        guard (1...12).contains(ext.utf8.count),
              ext.utf8.allSatisfy({ (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) }),
              size <= 512 * 1_024 * 1_024,
              let capacity = try? dir.resourceValues(forKeys: [.volumeAvailableCapacityKey]).volumeAvailableCapacity,
              Int64(capacity) >= size + 128 * 1_024 * 1_024 else { return nil }
        url = dir.appendingPathComponent("verified-" + UUID().uuidString).appendingPathExtension(ext)
        guard fm.createFile(atPath: url.path, contents: nil, attributes: [.posixPermissions: 0o600]) else { return nil }
    }

    deinit { try? FileManager.default.removeItem(at: url) }
}

/// Applicable only to the same source, endpoint and path, with a known original
/// revision. The caller validates that binding before and after this operation.
public enum AudioRevisionCheck {
    public enum Plan: Equatable, Sendable {
        case ordinary
        case refresh
        case compare(String)
        case review
    }

    public static func digest(_ value: String?) -> String? {
        guard let value, value.utf8.count == 64, value.utf8.allSatisfy({
            (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0)
        }) else { return nil }
        return value.lowercased()
    }

    public static func plan(expected: ResourceRevision?, byteCount: Int64?, savedDigest: String?,
                            current: ResourceMetadata) -> Plan {
        let now = current.revision
        guard !current.isDirectory, let count = current.size, count > 0,
              byteCount.map({ $0 == count }) ?? true,
              now.size.map({ $0 == count }) ?? true else { return .review }
        guard let old = expected else { return .ordinary }
        guard old.size.map({ $0 == count }) ?? true else { return .review }
        let known = digest(savedDigest ?? old.contentHash)
        if savedDigest != nil && known == nil { return .review }
        if let hash = old.contentHash, digest(hash) == nil || digest(hash) != known { return .review }
        if let hash = now.contentHash, let known, digest(hash) != known { return .review }
        let dateChanged = old.modifiedAt != nil && now.modifiedAt != nil && old.modifiedAt != now.modifiedAt
        if !dateChanged && old.match(now) != .different { return .ordinary }
        guard dateChanged, old.size == count, now.size == count else { return .review }
        // Same-resource strong validators can establish equality without
        // reading data. A weak ETag or size alone never authorizes an update.
        if let known, digest(now.contentHash) == known { return .refresh }
        if let tag = old.strongETag, tag.utf8.count > 2, tag == now.strongETag { return .refresh }
        guard let known else { return .review }
        return .compare(known)
    }

    /// One foreground pass on a changed file only. Prefer reusing that pass
    /// for playback. Low disk space falls back to hashing without a disk copy.
    public static func verify(_ expectedDigest: String, adapter: any ResourceAdapter, path: ResourcePath,
                              candidate: ResourceMetadata, keepTemporaryCopy: Bool = true,
                              progress: @escaping @Sendable (Int64, Int64) async throws -> Void = { _, _ in }) async throws -> VerifiedAudioCopy? {
        try Task.checkCancellation()
        guard let original = digest(expectedDigest), let size = candidate.size,
              !candidate.isDirectory, size > 0, candidate.revision.size == size,
              candidate.revision.modifiedAt != nil, !path.components.isEmpty else {
            throw ResourceAccessError.resourceChanged
        }
        var copy = keepTemporaryCopy ? VerifiedAudioCopy(path: path, size: size) : nil
        var file = copy.flatMap { try? FileHandle(forWritingTo: $0.url) }
        if file == nil { copy = nil }
        defer { try? file?.close() }
        var state = SHA256()
        var offset: Int64 = 0
        try await progress(0, size)
        while offset < size {
            try Task.checkCancellation()
            let length = Int(min(Int64(ByteRange.maximumLength), size - offset))
            let chunk = try await adapter.read(at: path, range: ByteRange(offset: offset, length: length),
                                               expectedRevision: candidate.revision)
            try Task.checkCancellation()
            guard chunk.offset == offset, chunk.data.count == length, chunk.totalLength == size,
                  chunk.revision == candidate.revision else { throw ResourceAccessError.resourceChanged }
            state.update(data: chunk.data)
            do { try file?.write(contentsOf: chunk.data) }
            catch { try? file?.close(); file = nil; copy = nil }
            offset += Int64(length)
            try await progress(offset, size)
        }
        do { try file?.close() } catch { copy = nil }
        file = nil
        try Task.checkCancellation()
        guard state.hexDigest() == original else { throw ResourceAccessError.resourceChanged }
        let final = try await adapter.metadata(at: path)
        try Task.checkCancellation()
        guard !final.isDirectory, final.size == size, final.revision == candidate.revision else {
            throw ResourceAccessError.resourceChanged
        }
        return copy
    }
}
