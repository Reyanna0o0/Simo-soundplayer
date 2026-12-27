import Foundation

/// A bounded, read-only enumeration. The caller explicitly selects the scope, and commits
/// the entire result only after success. Direct children never leave the selected root.
public struct NASFolderListing: Sendable, Equatable, Codable {
    public let folder: ResourcePath
    public let audio: [ResourcePath]
    public let cover: ResourcePath?
    public let unsupportedCount: Int
    public let revision: ResourceRevision?
    /// Non-track entries are kept relative to their work root, with no extension filter.
    /// nil also decodes old snapshots, which did not contain a file inventory.
    public private(set) var otherFiles: [ResourcePath]? = nil
    /// Relative to the work, collected during the existing directory traversal.
    /// Missing metadata is not evidence of a deletion or of matching content.
    public private(set) var fileRevisions: [String: ResourceRevision]? = nil
    public private(set) var deferred: Bool? = nil

    public var attachmentRevisions: [ResourceRevision]? {
        guard let otherFiles, let fileRevisions else { return nil }
        return otherFiles.map { fileRevisions[$0.string] ?? ResourceRevision() }
    }

    public struct Result: Sendable {
        public let folders: [NASFolderListing]
        public let unsupportedCount: Int
        public let skippedEmpty: Int
        /// An absent folder is a reason to suggest verification, never to delete a saved row.
        public let missingKnownFolders: Bool
        public let directoriesRead: Int
    }

    public static func isBrowsable(_ path: ResourcePath) -> Bool {
        path.components.allSatisfy {
            let name = $0.lowercased()
            return !name.hasPrefix(".") && !["#recycle", "$recycle.bin", "@eadir", "staging", "@recycle", "#snapshot", ".trash"].contains(name)
                && ![".download", ".part", ".crdownload", ".tmp"].contains(where: name.hasSuffix)
        }
    }

    /// A validated, short-lived listing for one picker location. It has no
    /// credentials or open session, and cannot be manufactured by callers.
    public struct DirectoryPreview: Sendable {
        fileprivate let connection: SourceConnection
        fileprivate let root: ResourcePath
        fileprivate let captured: ContinuousClock.Instant
        fileprivate let directories: [ResourceEntry]
        public var children: [ResourcePath] { directories.map(\.path) }
    }

    public static func preview(adapter: any ResourceAdapter, root: ResourcePath) async throws -> DirectoryPreview {
        guard isBrowsable(root), [.smb,.webDAV].contains(adapter.connection.kind) else {
            throw ResourceAccessError.invalidPath("Unsupported directory")
        }
        try Task.checkCancellation()
        let children = try await adapter.listChildren(at:root)
        try Task.checkCancellation()
        guard children.count <= 120_000 else { throw ResourceAccessError.limitExceeded }
        var seen = Set<ResourcePath>()
        var folders = [ResourceEntry]()
        for entry in children {
            try Task.checkCancellation()
            let path = entry.path
            guard path.components.count == root.components.count + 1,
                  path.components.starts(with:root.components), seen.insert(path).inserted else {
                throw ResourceAccessError.invalidResponse("Expected a unique child")
            }
            if entry.metadata.isDirectory && isBrowsable(path) { folders.append(entry) }
        }
        folders.sort { $0.path.string.localizedStandardCompare($1.path.string) == .orderedAscending }
        return DirectoryPreview(connection:adapter.connection,root:root,captured:.now,directories:folders)
    }

    /// Folder discovery only. No stat, cover read or per-work request. The empty
    /// audio arrays in this result are candidates, never proof of a playable work.
    public static func matchFolders(adapter: any ResourceAdapter, root: ResourcePath,
                                    preview cached: DirectoryPreview? = nil,
                                    indexedFolders: Set<ResourcePath> = [],
                                    matching: @Sendable (String) -> Bool) async throws -> Result {
        try Task.checkCancellation()
        let listing: DirectoryPreview
        let reads: Int
        if let cached, cached.root == root, cached.connection == adapter.connection,
           cached.captured.duration(to:.now) < .seconds(60) {
            listing = cached
            reads = 0
        } else {
            listing = try await preview(adapter:adapter,root:root)
            reads = 1
        }
        var unseen = Set(indexedFolders.filter { $0.components.count == root.components.count + 1 })
        var folders: [NASFolderListing] = []
        for entry in listing.directories {
            try Task.checkCancellation()
            if unseen.remove(entry.path) != nil { continue }
            guard let name = entry.path.components.last, matching(name) else { continue }
            guard folders.count < 10_000 else { throw ResourceAccessError.limitExceeded }
            folders.append(NASFolderListing(folder:entry.path,audio:[],cover:nil,unsupportedCount:0,
                                            revision:entry.metadata.revision))
        }
        try Task.checkCancellation()
        return Result(folders:folders,unsupportedCount:0,skippedEmpty:0,
                      missingKnownFolders:!unseen.isEmpty,directoriesRead:reads)
    }

    public static let maximumSMBReaders = NASDirectoryWindow.maximum

    /// Single-work mode combines versions and extras below one chosen work.
    /// Collection mode groups by immediate child, or a more specific RJ folder.
    public static func scan(adapter: any ResourceAdapter, root: ResourcePath, singleWork: Bool,
                            supported: Set<String>, maxDirectories: Int = 10_000,
                            maxEntries: Int = 120_000, maxDepth: Int = 24,
                            indexedFolders: Set<ResourcePath> = [],
                            includeTopLevel: (@Sendable (String) -> Bool)? = nil,
                            deferTopLevel: (@Sendable (String) -> Bool)? = nil,
                            companions: [any ResourceAdapter] = [],
                            budget: NASReadBudget? = nil,
                            metrics: NASScanMetrics? = nil,
                            progress: (@Sendable (Int, Int) async -> Void)? = nil) async throws -> Result {
        guard isBrowsable(root), [.smb, .webDAV].contains(adapter.connection.kind),
              !singleWork || (indexedFolders.isEmpty && includeTopLevel == nil) else {
            throw ResourceAccessError.invalidPath("Unsupported directory")
        }
        struct Bucket {
            var audio: [ResourcePath] = []
            var covers: [ResourcePath] = []
            var other: [ResourcePath] = []
            var revisions = [String: ResourceRevision]()
            var deferred = false
            var hasNonemptyFile = false
            var unsupported = 0
            var revision: ResourceRevision?
        }
        var buckets: [ResourcePath: Bucket] = [:]
        // A work with direct audio may also contain indexed RJ children. Skipping
        // that parent means those children were not inspected, not that they vanished.
        var unseen = Set(indexedFolders.filter { path in
            guard path != root else { return false }
            var parent = path.components.dropLast()
            while parent.count > root.components.count {
                if let candidate = try? ResourcePath(parent.joined(separator:"/")), indexedFolders.contains(candidate) { return false }
                parent = parent.dropLast()
            }
            return true
        })
        var pending = [(root, root, false)]
        var visited = Set<ResourcePath>()
        var count = 0, skipped = 0, unsupported = 0
        typealias Node = (ResourcePath, ResourcePath, Bool)
        var lastProgress = ContinuousClock.now
        // A separate SMB session per reader avoids queuing parallel requests
        // behind a single serial session. WebDAV can share its URLSession.
        guard companions.count < NASDirectoryWindow.maximum,
              companions.allSatisfy({ $0.connection == adapter.connection }),
              companions.isEmpty || adapter.connection.kind == .smb else {
            throw ResourceAccessError.invalidConfiguration("Invalid NAS directory readers")
        }
        let readers: [any ResourceAdapter] = adapter.connection.kind == .webDAV
            ? [adapter, adapter, adapter] : [adapter] + companions
        typealias Row = (lane: Int, node: Node, children: [ResourceEntry]?)
        var completed = 0
        var inFlight = 0
        var available = Array(readers.indices.reversed())
        var serialOnly = false
        var window = NASDirectoryWindow(capacity: readers.count)
        var retry = [Node]()
        try await withThrowingTaskGroup(of: Row.self) { group in
            while !pending.isEmpty || !retry.isEmpty || inFlight > 0 {
                try Task.checkCancellation()
                let allowed = budget?.limit(for: adapter.connection.id, idleLimit: readers.count) ?? readers.count
                let width = min(serialOnly ? 1 : window.width, allowed)
                while (!pending.isEmpty || !retry.isEmpty) && inFlight < width {
                    let index: Int?
                    if !retry.isEmpty, let primary = available.firstIndex(of: 0) {
                        index = primary
                    } else {
                        guard !pending.isEmpty else { break }
                        // Do not open unused connections while playing or after
                        // reducing the window. The first readers stay warm.
                        index = available.lastIndex(where: { $0 < width })
                    }
                    guard let index else { break }
                    let lane = available.remove(at: index)
                    let node = lane == 0 && !retry.isEmpty ? retry.removeLast() : pending.removeLast()
                    let path = node.0
                    guard visited.count < maxDirectories, path.components.count - root.components.count <= maxDepth,
                          visited.insert(path).inserted else { throw ResourceAccessError.limitExceeded }
                    let reader = readers[lane]
                    inFlight += 1
                    group.addTask(priority: .utility) {
                        try Task.checkCancellation()
                        do {
                            let started = metrics.map { _ in ContinuousClock.now }
                            let children = try await reader.listChildren(at: path)
                            if let started { metrics?.record(.directory, since: started, width: width) }
                            try Task.checkCancellation()
                            return (lane, node, children)
                        } catch let error as ResourceAccessError
                            where lane > 0 && reader.connection.kind == .smb &&
                                  (error == .temporarilyUnavailable || error == .timedOut) {
                            // Some appliances cap simultaneous SMB sessions.
                            // Retry once on the primary, never downgrade auth or validation.
                            try Task.checkCancellation()
                            return (lane, node, nil)
                        }
                    }
                }
                if inFlight == 0 {
                    // No active reads. An opening track or seek owns the next
                    // short interval. Sleep cancellably off the main thread.
                    let paused = metrics.map { _ in ContinuousClock.now }
                    try await Task.sleep(for: .milliseconds(40))
                    if let paused { metrics?.record(.suspended, since: paused) }
                    continue
                }
                guard let row = try await group.next() else { throw ResourceAccessError.cancelled }
                inFlight -= 1
                available.append(row.lane)
                guard let children = row.children else {
                    metrics?.fallback()
                    if row.lane < 3 { serialOnly = true }
                    window.retireExtras()
                    visited.remove(row.node.0)
                    retry.append(row.node)
                    continue
                }
                let (directory, owner, identified) = row.node
                completed += 1
                try Task.checkCancellation()
                guard maxEntries >= count, children.count <= maxEntries - count else { throw ResourceAccessError.limitExceeded }
                count += children.count
                var seen = Set<ResourcePath>()
                for entry in children {
                    try Task.checkCancellation()
                    let p = entry.path
                    guard p.components.count == directory.components.count + 1,
                          p.components.starts(with: directory.components), seen.insert(p).inserted,
                          let name = p.components.last else { throw ResourceAccessError.invalidResponse("Expected a unique child") }
                    guard isBrowsable(p) else { continue }
                    if entry.metadata.isDirectory {
                        if unseen.remove(p) != nil { continue }
                        // A paid-only pass is deliberately shallow. Do not walk through
                        // unrelated directories looking for possible name matches.
                        if directory == root, let includeTopLevel, !includeTopLevel(name) { continue }
                        let coded = !singleWork && !identified && name.range(of: #"(?i)(?<![a-z0-9])RJ\s*[0-9]{6,8}(?![0-9])"#, options: .regularExpression) != nil
                        let next = !singleWork && (directory == root || coded) ? p : owner
                        if next == p { buckets[next,default: Bucket()].revision = entry.metadata.revision }
                        if !singleWork, directory == root, coded, deferTopLevel?(name) == true {
                            buckets[next,default:Bucket()].deferred = true
                        } else {
                            pending.append((p, next, identified || coded))
                        }
                    } else {
                        if directory == root && (includeTopLevel != nil || indexedFolders.contains(root)) { continue }
                        let suffix = (name as NSString).pathExtension.lowercased()
                        let empty = entry.metadata.size.map { $0 <= 0 } ?? false
                        if !empty { buckets[owner,default:Bucket()].hasNonemptyFile = true }
                        let relative = try ResourcePath(p.components.dropFirst(owner.components.count).joined(separator: "/"))
                        let v = entry.metadata.revision
                        buckets[owner, default: Bucket()].revisions[relative.string] =
                            ResourceRevision(size: entry.metadata.size ?? v.size, etag: v.etag,
                                             modifiedAt: v.modifiedAt, contentHash: v.contentHash)
                        if supported.contains(suffix), !empty {
                            buckets[owner,default:Bucket()].audio.append(p)
                        } else {
                            // Include even formats the phone cannot decode, and keep zero-byte
                            // entries visible alongside other files without adding empty tracks.
                            buckets[owner,default:Bucket()].other.append(relative)
                            if empty { skipped += 1 }
                            else if ["jpg","jpeg","png","webp","heic","heif","avif"].contains(suffix) {
                                buckets[owner,default: Bucket()].covers.append(p)
                            } else if ["flac","ogg","oga","opus","aac","aif","aiff","mka","wma","alac","mp4","caf","dsf","ape","m4b","wave"].contains(suffix) {
                                buckets[owner,default: Bucket()].unsupported += 1
                                unsupported += 1
                            }
                        }
                    }
                }
                if !serialOnly {
                    window.observe(idle: allowed == readers.count, backlog: pending.count)
                }
                if let progress, completed == 1 || (pending.isEmpty && retry.isEmpty && inFlight == 0) ||
                    lastProgress.duration(to:.now) > .milliseconds(220) {
                    lastProgress = .now
                    await progress(completed,count)
                    metrics?.record(.progress, since: lastProgress)
                }
            }
        }
        let sorting = metrics.map { _ in ContinuousClock.now }
        func coverScore(_ item: ResourcePath) -> Int {
            let stem = ((item.components.last ?? "") as NSString).deletingPathExtension.lowercased()
            return item.components.count * 2 + (["cover","folder","front","表紙","ジャケット"].contains(stem) ? 0 : 1)
        }
        func natural(_ lhs: ResourcePath, _ rhs: ResourcePath) -> Bool {
            let comparison = lhs.string.localizedStandardCompare(rhs.string)
            return comparison == .orderedSame ? lhs.string < rhs.string : comparison == .orderedAscending
        }
        let folders = buckets.compactMap { path, bucket -> NASFolderListing? in
            // Loose files at a collection root do not form a phantom work.
            guard !bucket.audio.isEmpty || bucket.deferred ||
                    (bucket.hasNonemptyFile && (singleWork || path != root)) else { return nil }
            let image = bucket.covers.min {
                let a = coverScore($0), b = coverScore($1)
                return a == b ? natural($0,$1) : a < b
            }
            return NASFolderListing(folder:path, audio:bucket.audio.sorted(by:natural), cover:image,
                                    unsupportedCount:bucket.unsupported, revision:bucket.revision,
                                    otherFiles:bucket.deferred ? nil : bucket.other.sorted(by:natural),
                                    fileRevisions:bucket.deferred ? nil : bucket.revisions,
                                    deferred:bucket.deferred ? true : nil)
        }.sorted { natural($0.folder,$1.folder) }
        try Task.checkCancellation()
        if let sorting { metrics?.record(.sorting, since: sorting) }
        return Result(folders:folders, unsupportedCount:unsupported, skippedEmpty:skipped,
                      missingKnownFolders:includeTopLevel == nil && !unseen.isEmpty, directoriesRead:visited.count)
    }
}

/// A separate, opt-in capability; listing/reading cannot issue a write. Only sibling
/// directory renames are allowed; implementations must refuse replacement server-side.
public protocol NASFolderRenaming: ResourceAdapter {
    func renameDirectory(_ path: ResourcePath, to name: String, expected: ResourceRevision?) async throws
}
extension ResourcePath {
    public func siblingDirectory(named name: String) throws -> ResourcePath {
        guard let old = components.last, !name.isEmpty, name.trimmingCharacters(in:.whitespacesAndNewlines) == name,
              !name.contains("/"), !name.contains("\\"), !name.contains("%"), !name.contains(":"),
              !name.hasSuffix("."), name.utf8.count <= 255, name.rangeOfCharacter(from:.controlCharacters) == nil,
              old.caseInsensitiveCompare(name) != .orderedSame else { throw ResourceAccessError.invalidPath("Invalid directory name") }
        let target = try ResourcePath((components.dropLast() + [name]).joined(separator:"/"))
        guard NASFolderListing.isBrowsable(target) else { throw ResourceAccessError.invalidPath("Hidden directory") }
        return target
    }
}
