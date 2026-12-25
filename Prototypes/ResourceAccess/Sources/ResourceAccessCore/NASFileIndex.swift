import Foundation

/// Index only existing paths, never open files to build filters.
public struct NASFileIndex: Sendable {
    public enum Kind: String, CaseIterable, Sendable {
        case audio, art, document, movie, other
        public static func classify(_ name:String) -> Kind {
            switch (name as NSString).pathExtension.lowercased() {
            case "wav","wave","mp3","flac","mp2","m4a","m4b","dsf","ac3","caf","ape","aac","aiff","aif","aifc","alac","opus","oga","ogg","wma","mka": return .audio
            case "jpg","jpeg","webp","png","bmp","gif","avif","heif","heic","tiff","tif","psd","svg": return .art
            case "txt","vtt","lrc","srt","md","markdown","json","epub","ssa","ass","pdf","rtf","rtfd","html","htm","doc","docx","cue","csv","tsv","xlsx","xls","odt","nfo": return .document
            case "avi","m4v","mp4","mpg","webm","mov","mkv","wmv","mpeg": return .movie
            default: return .other
            }
        }
    }
    public struct File: Sendable {
        public let entry: ResourceEntry
        public let parent: String
        public let kind: Kind
        fileprivate let searchKey: String
    }
    public let files: [File]
    public let counts: [Kind:Int]
    public let folderCounts: [ResourcePath:Int]
    public init(paths:[ResourcePath], directory:ResourcePath, root:ResourcePath, live:[ResourceEntry]? = nil) throws {
        guard directory.components.starts(with:root.components), NASFolderListing.isBrowsable(directory),
              paths.count <= 120_000 else { throw ResourceAccessError.limitExceeded }
        let depth = directory.components.count
        var rows = [ResourcePath:ResourceEntry]()
        var children = Set<ResourcePath>()
        if let live {
            for child in try NASImportInventory.children(live,in:directory,below:root) {
                if child.metadata.isDirectory { children.insert(child.path) }
                else { rows[child.path] = child }
            }
        }
        var nested = [ResourcePath:Int]()
        for path in paths where path.components.starts(with:directory.components) && path.components.count > depth {
            try Task.checkCancellation()
            guard NASFolderListing.isBrowsable(path) else { continue }
            if path.components.count > depth + 1 {
                let child = try directory.appending(path.components[depth])
                if live != nil && !children.contains(child) { continue }
                if rows[path] == nil { nested[child,default:0] += 1 }
            } else if live != nil { continue }
            rows[path] = .init(path:path, metadata:.init(isDirectory:false))
        }
        var kinds = [Kind:Int]()
        files = rows.values.map { value in
            let relative = value.path.components.dropFirst(depth)
            let kind = Kind.classify(relative.last ?? "")
            kinds[kind,default:0] += 1
            return File(entry:value,parent:relative.dropLast().joined(separator:" / "),kind:kind,
                        searchKey:Self.fold(relative.joined(separator:" ")))
        }.sorted { a,b in
            let cmp = a.searchKey.localizedStandardCompare(b.searchKey)
            return cmp == .orderedSame ? a.entry.path.string < b.entry.path.string : cmp == .orderedAscending
        }
        counts = kinds
        folderCounts = nested
    }
    private static func fold(_ value:String) -> String {
        value.precomposedStringWithCompatibilityMapping.lowercased()
    }
    public func filtered(_ query:String, kind:Kind?) -> [File] {
        let terms = Self.fold(query).split { $0.isWhitespace || $0 == "/" }.map(String.init)
        return files.filter { file in
            (kind == nil || file.kind == kind) && terms.allSatisfy(file.searchKey.contains)
        }
    }
}
