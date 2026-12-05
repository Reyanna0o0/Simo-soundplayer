import Foundation

/// The grant stays open through confirmation. No content is copied or deleted.
final class SelectedFileLink {
    let url: URL
    let bookmark: Data
    let size: Int
    private let modified: Date?
    private let needsStop: Bool
    init(url: URL) throws {
        let accessed = url.startAccessingSecurityScopedResource()
        do {
            let values = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey])
            guard values.isRegularFile == true else { throw MediaFileLinkError.invalidFile }
            self.bookmark = try FolderImporter.makeBookmark(for: url)
            self.url = url; self.size = values.fileSize ?? 0
            self.modified = values.contentModificationDate; self.needsStop = accessed
        } catch {
            if accessed { url.stopAccessingSecurityScopedResource() }
            throw error
        }
    }
    deinit { if needsStop { url.stopAccessingSecurityScopedResource() } }
    func validate() throws {
        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey])
        guard values.isRegularFile == true, values.fileSize == size,
              values.contentModificationDate == modified else { throw MediaFileLinkError.changed }
        let handle = try FileHandle(forReadingFrom: url)
        try handle.close()
    }
}

enum IndividualFileAccess {
    static func open(_ link: MediaFileLink) throws -> (url: URL, lease: WorkAttachmentDirectoryLease) {
        let restored = try FolderImporter.resolve(bookmark: link.bookmark)
        let lease = WorkAttachmentDirectoryLease(directory: restored.url.deletingLastPathComponent(),
            accessedURL: restored.url, needsStop: restored.needsStop)
        return (restored.url, lease)
    }
}

extension LibraryStore {
    func supportsIndividualFileRelinking(_ work: WorkRecord) -> Bool {
        !sources.contains { $0.id == work.sourceID && [.smb, .http, .webdav].contains($0.type) }
    }

    func refreshIndividualFileLinks() throws {
        guard let repository else { return }
        let latest = try repository.mediaFileLinks()
        individualFileLeases = individualFileLeases.filter { individualFileLinks[$0.key] == latest[$0.key] }
        individualFileLinks = latest
    }

    /// Retain grants used by queue construction, exports and background metadata.
    /// Players/readers also hold their own lease while their file is open.
    func individuallyLinkedPath(_ id: WorkMediaID) -> String? {
        guard let link = individualFileLinks[id] else { return nil }
        if let opened = try? IndividualFileAccess.open(link) {
            individualFileLeases[id] = opened.lease
            return opened.url.path
        }
        // An explicit broken override must never silently play the previous file.
        return link.filePath
    }

    func openIndividualFile(_ id: WorkMediaID) throws -> (url: URL, lease: WorkAttachmentDirectoryLease)? {
        guard let link = try repository?.mediaFileLinks()[id] else { return nil }
        return try IndividualFileAccess.open(link)
    }

    func relinkIndividualFile(_ selected: SelectedFileLink, expected: MediaFileLinkSnapshot) throws {
        guard !phase.isBusy, let repository else { throw LibraryEditingError.unavailable }
        guard let work = try repository.work(id: expected.workID), supportsIndividualFileRelinking(work) else { throw LibraryEditingError.unavailable }
        try selected.validate()
        try repository.saveMediaFileLink(MediaFileLink(mediaID: expected.mediaID, workID: expected.workID,
            filePath: selected.url.path, bookmark: selected.bookmark), expected: expected)
        switch expected.mediaID {
        case .track(let id): finishFileRelink([id: selected.url.path])
        case .attachment(let id): finishFileRelink([:], attachmentPaths: [id: selected.url.path])
        }
    }
}
