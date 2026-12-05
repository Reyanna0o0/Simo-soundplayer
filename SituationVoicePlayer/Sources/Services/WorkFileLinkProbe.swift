import Foundation
import FileProvider
#if FILE_LINK_CHECKS
import HibikiCore
#endif

/// A failed-link hint is derived from current media references, never persisted
/// as a change to the work. Unknown provider/access states are not called missing.
enum WorkFileLinkProbe {
    enum Result: Equatable, Sendable { case available, missing, unknown }
    enum Reference: Sendable {
        case unavailable
        case owned(String)
        case linked(MediaFileLink)
        case source(relative: String, legacyAbsolute: String? = nil)
        case attachment(relative: String)
    }
    struct Snapshot: Sendable {
        let assetsRoot: String
        let appHome: String
        let source: WorkAttachmentSource?
        let references: [Reference]
    }

    static func summary(_ values: [Result]) -> Result {
        if values.contains(.missing) { return .missing }
        return values.contains(.unknown) ? .unknown : .available
    }

    static func inspect(_ snapshot: Snapshot,
                        startAccessing: (URL) -> Bool = { $0.startAccessingSecurityScopedResource() },
                        resolveBookmark: (Data) throws -> (url: URL, needsStop: Bool) = { try FolderImporter.resolve(bookmark: $0) }) -> Result {
        summary(inspectEach(snapshot, startAccessing: startAccessing, resolveBookmark: resolveBookmark))
    }

    /// One source grant per work, with an independent result for every reference.
    /// Permission/provider failures remain unknown; they do not mark files missing.
    static func inspectEach(_ snapshot: Snapshot,
                        startAccessing: (URL) -> Bool = { $0.startAccessingSecurityScopedResource() },
                        resolveBookmark: (Data) throws -> (url: URL, needsStop: Bool) = { try FolderImporter.resolve(bookmark: $0) }) -> [Result] {
        var results = Array(repeating: Result.unknown, count: snapshot.references.count)
        var sourceFiles: [(index: Int, relative: String, legacy: String?, isAttachment: Bool)] = []
        for (index, reference) in snapshot.references.enumerated() {
            if Task.isCancelled { return results }
            switch reference {
            case .unavailable: break
            case .owned(let relative):
                if let path = LibraryPathResolver.assetPath(relative: relative, assetsRoot: snapshot.assetsRoot) {
                    results[index] = file(URL(fileURLWithPath: path))
                }
            case .linked(let link):
                do {
                    let opened = try resolveBookmark(link.bookmark)
                    defer { if opened.needsStop { opened.url.stopAccessingSecurityScopedResource() } }
                    // A resolved bookmark may not need another scope, or the
                    // scope may no longer start after the file is removed.
                    // Let the metadata read distinguish absence from denial.
                    results[index] = file(opened.url)
                } catch {
                    let error = error as NSError
                    if link.bookmark.isEmpty || isMissing(error) || (error.domain == NSCocoaErrorDomain
                        && error.code == NSFileReadCorruptFileError) {
                        results[index] = .missing
                    }
                }
            case .source(let relative, let legacy): sourceFiles.append((index, relative, legacy, false))
            case .attachment(let relative): sourceFiles.append((index, relative, nil, true))
            }
        }
        guard !sourceFiles.isEmpty, let source = snapshot.source else { return results }
        let fallback = URL(fileURLWithPath: source.sourceRootPath, isDirectory: true)
        var restored: (url: URL, needsStop: Bool)?
        var missingSource = false
        if let bookmark = source.bookmark {
            do { restored = try resolveBookmark(bookmark) }
            catch {
                let error = error as NSError
                missingSource = bookmark.isEmpty || isMissing(error) || (error.domain == NSCocoaErrorDomain
                    && error.code == NSFileReadCorruptFileError)
            }
        }
        var root = restored?.url ?? fallback
        var needsStop = restored?.needsStop ?? startAccessing(root)
        if root.standardizedFileURL != fallback.standardizedFileURL,
           !FileManager.default.fileExists(atPath: root.path), FileManager.default.fileExists(atPath: fallback.path) {
            if needsStop { root.stopAccessingSecurityScopedResource() }
            root = fallback; needsStop = startAccessing(root)
        }
        if !FileManager.default.fileExists(atPath: root.path), let relocated = relocatedLocalRoot(root.path, appHome: snapshot.appHome) {
            if needsStop { root.stopAccessingSecurityScopedResource() }
            root = URL(fileURLWithPath: relocated, isDirectory: true); needsStop = false
        }
        defer { if needsStop { root.stopAccessingSecurityScopedResource() } }
        guard needsStop || isInside(root.path, snapshot.appHome) else {
            for entry in sourceFiles { results[entry.index] = missingSource ? .missing : .unknown }
            return results
        }
        let workDirectory = LibraryPathResolver.workDirectory(root: root.path,
            workRelativePath: source.workRelativePath, grouping: source.grouping)
        let attachmentDirectory = source.includeSourceRootAttachments && WorkAttachmentFinder.isLegacyFormatFolder(source.workRelativePath)
            ? root.path : workDirectory
        for entry in sourceFiles {
            if Task.isCancelled { return results }
            if let legacy = entry.legacy, (isInside(legacy, root.path) || isInside(legacy, snapshot.appHome)),
               file(URL(fileURLWithPath: legacy)) == .available {
                results[entry.index] = .available; continue
            }
            if let path = LibraryPathResolver.assetPath(relative: entry.relative,
                assetsRoot: entry.isAttachment ? attachmentDirectory : workDirectory) {
                results[entry.index] = file(URL(fileURLWithPath: path))
            }
        }
        return results
    }

    private static func relocatedLocalRoot(_ stored: String, appHome: String) -> String? {
        let path = URL(fileURLWithPath: stored).standardizedFileURL.resolvingSymlinksInPath().path
        let current = URL(fileURLWithPath: appHome).standardizedFileURL.resolvingSymlinksInPath()
        guard let documents = path.range(of: "/Documents/"),
              UUID(uuidString: current.lastPathComponent) != nil else { return nil }
        let previous = URL(fileURLWithPath: String(path[..<documents.lowerBound]), isDirectory: true)
        // Only a previous sibling App container is a migration candidate. An
        // arbitrary provider folder named Documents must not be reinterpreted.
        guard UUID(uuidString: previous.lastPathComponent) != nil,
              previous.path != current.path,
              previous.deletingLastPathComponent().path == current.deletingLastPathComponent().path else { return nil }
        return LibraryPathResolver.reanchor(storedRoot: path,
            currentDocumentsRoot: current.appendingPathComponent("Documents", isDirectory: true).path)
    }

    private static func isInside(_ path: String, _ root: String) -> Bool {
        let normalized = URL(fileURLWithPath: path).standardizedFileURL.resolvingSymlinksInPath().path
        let base = URL(fileURLWithPath: root).standardizedFileURL.resolvingSymlinksInPath().path
        return normalized == base || normalized.hasPrefix(base + "/")
    }

    private static func file(_ url: URL) -> Result {
        do {
            // Metadata only: never open the audio or request cloud downloading.
            let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isUbiquitousItemKey])
            if values.isUbiquitousItem == true { return .available }
            return values.isRegularFile == true ? .available : .unknown
        } catch {
            let error = error as NSError
            guard isMissing(error) else { return .unknown }
            // Older iCloud providers expose an evicted item as a sibling stub.
            let placeholder = url.deletingLastPathComponent().appendingPathComponent("." + url.lastPathComponent + ".icloud")
            if FileManager.default.fileExists(atPath: placeholder.path) { return .unknown }
            return .missing
        }
    }

    private static func isMissing(_ error: NSError) -> Bool {
        (error.domain == NSCocoaErrorDomain &&
            [NSFileNoSuchFileError, NSFileReadNoSuchFileError].contains(error.code)) ||
        (error.domain == NSPOSIXErrorDomain && error.code == Int(ENOENT)) ||
        (error.domain == NSFileProviderErrorDomain &&
            error.code == NSFileProviderError.Code.noSuchItem.rawValue)
    }
}

