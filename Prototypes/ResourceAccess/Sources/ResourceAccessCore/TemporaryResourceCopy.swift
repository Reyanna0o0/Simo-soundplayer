import Foundation
import CryptoKit

/// A foreground, single-use copy for a preview or a clip. It never registers a
/// durable offline track. Unlike OwnedResourceStore, this accepts SMB snapshots
/// with size and modification date only, and checks them throughout the read.
/// They detect changes but cannot establish identity across server locations.
public enum TemporaryResourceCopy {
    /// The caller supplies a new destination within its own temporary directory
    /// and removes the complete file when its consumer finishes. This function
    /// never overwrites an existing file and removes incomplete copies itself.
    @discardableResult
    public static func write(from adapter: any ResourceAdapter, path: ResourcePath, to destination: URL,
                             expectedRevision: ResourceRevision? = nil, byteLimit: Int64 = .max,
                             computeSHA256: Bool = false,
                             progress: @escaping @Sendable (Int64, Int64) async throws -> Void = { _, _ in }) async throws -> String? {
        try Task.checkCancellation()
        guard destination.isFileURL, !destination.hasDirectoryPath, !path.components.isEmpty, byteLimit >= 0 else {
            throw ResourceAccessError.invalidConfiguration("Invalid temporary copy")
        }
        let fm = FileManager.default
        guard !fm.fileExists(atPath: destination.path) else { throw CocoaError(.fileWriteFileExists) }
        let initial = try await adapter.metadata(at: path)
        try Task.checkCancellation()
        guard !initial.isDirectory, let size = initial.size, size >= 0 else {
            throw ResourceAccessError.unsupported("Reading requires a known file size")
        }
        guard size <= byteLimit else { throw ResourceAccessError.limitExceeded }
        guard expectedRevision?.match(initial.revision) != .different,
              expectedRevision?.size.map({ $0 == size }) ?? true,
              initial.revision.size.map({ $0 == size }) ?? true else { throw ResourceAccessError.resourceChanged }
        let directory = destination.deletingLastPathComponent()
        let space = try directory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeAvailableCapacityKey])
        // The important-usage estimate can report zero when the OS does
        // not expose it, even though the volume reports free space.
        let available = [space.volumeAvailableCapacityForImportantUsage, space.volumeAvailableCapacity.map(Int64.init)]
            .compactMap { $0 }.max()
        if let free = available, size > max(0, free - 10_485_760) { throw CocoaError(.fileWriteOutOfSpace) }
        try await progress(0, size)
        try Task.checkCancellation()
        let partial = directory.appendingPathComponent(".partial-" + UUID().uuidString)
        guard fm.createFile(atPath: partial.path, contents: nil) else { throw CocoaError(.fileWriteUnknown) }
        defer { try? fm.removeItem(at: partial) }
        let file = try FileHandle(forWritingTo: partial)
        var closed = false
        defer { if !closed { try? file.close() } }
        let hash = initial.revision.contentHash ?? expectedRevision?.contentHash
        var digest = SHA256()
        var offset: Int64 = 0
        while offset < size {
            try Task.checkCancellation()
            let length = Int(min(Int64(ByteRange.maximumLength), size - offset))
            let range = try ByteRange(offset: offset, length: length)
            let chunk = try await adapter.read(at: path, range: range, expectedRevision: initial.revision)
            try Task.checkCancellation()
            guard chunk.offset == offset, chunk.data.count == length else {
                throw ResourceAccessError.invalidResponse("Truncated or displaced temporary copy")
            }
            guard chunk.totalLength.map({ $0 == size }) ?? true,
                  initial.revision.match(chunk.revision) != .different,
                  expectedRevision?.match(chunk.revision) != .different else { throw ResourceAccessError.resourceChanged }
            try file.write(contentsOf: chunk.data)
            if computeSHA256 || hash != nil { digest.update(data: chunk.data) }
            offset += Int64(length)
            try await progress(offset, size)
        }
        try file.close()
        closed = true
        try Task.checkCancellation()
        let final = try await adapter.metadata(at: path)
        guard !final.isDirectory, final.size == size, initial.revision.match(final.revision) != .different,
              expectedRevision?.match(final.revision) != .different else { throw ResourceAccessError.resourceChanged }
        let calculated = computeSHA256 || hash != nil
            ? digest.finalize().map({ String(format: "%02x", $0) }).joined() : nil
        if let hash, calculated != hash.lowercased() {
            throw ResourceAccessError.resourceChanged
        }
        try Task.checkCancellation()
        try fm.moveItem(at: partial, to: destination)
        // A complete clip download can establish a baseline only if the same
        // revision remained visible at both ends of the copy.
        return computeSHA256 && initial.revision == final.revision && initial.revision == expectedRevision
            ? calculated : nil
    }
}
