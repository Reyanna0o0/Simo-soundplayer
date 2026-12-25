import Foundation

/// Grouping is exact and relative to one adapter. A listing can replace repeated
/// stat requests only for children actually returned by that directory.
public enum NASImportInventory {
    public static func metadata(_ paths:[ResourcePath], using adapter:any ResourceAdapter) async throws
        -> [ResourcePath:ResourceMetadata] {
        guard paths.count <= 500, Set(paths).count == paths.count else { throw ResourceAccessError.limitExceeded }
        let groups = try Dictionary(grouping: paths) { path -> ResourcePath in
            guard path != .root else { throw ResourceAccessError.invalidPath("Expected file") }
            return try ResourcePath(path.components.dropLast().joined(separator:"/"))
        }
        var found = [ResourcePath:ResourceMetadata]()
        for (parent,members) in groups {
            try Task.checkCancellation()
            if adapter.connection.kind == .smb && members.count >= 3 {
                let selected = Set(members)
                do {
                    for entry in try await adapter.listChildren(at:parent) where selected.contains(entry.path) {
                        guard found[entry.path] == nil else { throw ResourceAccessError.invalidResponse("Duplicate selection") }
                        if entry.metadata.size != nil && !entry.metadata.isDirectory {
                            found[entry.path] = entry.metadata
                        }
                    }
                } catch ResourceAccessError.permissionDenied {
                    // Some shares permit opening specific files without directory listing.
                } catch ResourceAccessError.limitExceeded {
                    // A large directory must not prevent a small, explicit selection.
                }
            }
            for path in members where found[path] == nil {
                try Task.checkCancellation()
                found[path] = try await adapter.metadata(at:path)
            }
        }
        try Task.checkCancellation()
        return found
    }

    /// Legacy manual selections can span several works. Never guess a shared root
    /// beyond a known work or a selected file's parent just because paths overlap.
    public static func roots(for paths:[ResourcePath], indexed:[ResourcePath]) throws -> [ResourcePath] {
        let selected = Set(indexed)
        var roots = Set<ResourcePath>()
        for path in paths where path != .root {
            let parent = Array(path.components.dropLast())
            var root = try ResourcePath(parent.joined(separator:"/"))
            for count in stride(from:parent.count, through:0, by:-1) {
                let candidate = try ResourcePath(parent.prefix(count).joined(separator:"/"))
                if selected.contains(candidate) || candidate.components.last?.range(
                    of:#"(?i)(?<![a-z0-9])(?:RJ|BJ)\s*[0-9]{6,8}(?![0-9])"#,options:.regularExpression) != nil {
                    root = candidate
                    break
                }
            }
            roots.insert(root)
        }
        return roots.sorted { $0.string.localizedStandardCompare($1.string) == .orderedAscending }
    }

    public static func children(_ entries:[ResourceEntry], in directory:ResourcePath,
                                below root:ResourcePath) throws -> [ResourceEntry] {
        guard directory.components.starts(with:root.components), NASFolderListing.isBrowsable(directory),
              entries.count <= 120_000 else { throw ResourceAccessError.invalidPath("Outside work") }
        var seen=Set<ResourcePath>()
        var visible=[ResourceEntry]()
        for entry in entries {
            try Task.checkCancellation()
            let path=entry.path
            guard path.components.count == directory.components.count + 1,
                  path.components.starts(with:directory.components), seen.insert(path).inserted else {
                throw ResourceAccessError.invalidResponse("Unexpected child")
            }
            if NASFolderListing.isBrowsable(path) { visible.append(entry) }
        }
        return visible.sorted { a,b in
            if a.metadata.isDirectory != b.metadata.isDirectory { return a.metadata.isDirectory }
            return (a.path.components.last ?? "").localizedStandardCompare(b.path.components.last ?? "") == .orderedAscending
        }
    }

    public static func cachedChildren(_ paths:[ResourcePath], in directory:ResourcePath,
                                      below root:ResourcePath) throws -> [ResourceEntry] {
        var children=[ResourcePath:ResourceEntry]()
        for path in paths where path.components.starts(with:directory.components) &&
            path.components.count > directory.components.count {
            let child = try directory.appending(path.components[directory.components.count])
            children[child] = ResourceEntry(path:child,metadata:.init(isDirectory:child != path))
        }
        return try self.children(Array(children.values),in:directory,below:root)
    }
}
