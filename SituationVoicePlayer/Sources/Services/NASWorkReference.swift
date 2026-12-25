import Foundation
import ResourceAccessCore

struct NASWorkReference: Codable, Equatable, Sendable {
    let sourceID: UUID
    let root: ResourcePath
}

extension NASWorkReference {
    /// List everything the index retained. Unsupported formats are still
    /// browsable; remote video is a document preview, not a local queue item.
    static func attachments(_ files: [ResourcePath]) -> [WorkAttachment] {
        files.compactMap { path in
            guard path != .root, NASFolderListing.isBrowsable(path) else { return nil }
            let ext = (path.string as NSString).pathExtension.lowercased()
            let kind = WorkAttachmentFinder.kind(forExtension: ext) ?? .document
            return WorkAttachment(relativePath: path.string, kind: kind == .video ? .document : kind, byteCount: 0)
        }
    }

    func path(_ file: WorkAttachment) throws -> ResourcePath {
        let relative = try ResourcePath(file.relativePath)
        guard relative != .root, NASFolderListing.isBrowsable(relative), NASFolderListing.isBrowsable(root) else {
            throw LibraryEditingError.invalidAssetPath
        }
        return try ResourcePath((root.components + relative.components).joined(separator: "/"))
    }
}

struct NASAttachmentLocation: Identifiable {
    var id: Int64 { record.id }
    let source: NetworkLibrarySource
    let reference: NASWorkReference
    let record: WorkAttachmentRecord
    let path: ResourcePath
    var entry: ResourceEntry { ResourceEntry(path: path, metadata: ResourceMetadata()) }
}

extension LibraryStore {
    /// The explicit work folder takes precedence. For an older track-only
    /// selection never infer a whole share or a common ancestor of several works.
    private func inferredNASRoot(_ work: WorkRecord, source: NetworkLibrarySource,
                                 indexed: [NASIndexedWork], repository: LibraryRepository) throws -> ResourcePath? {
        let paths = try repository.tracks(workID: work.id).compactMap { row -> ResourcePath? in
            guard row.filePath.hasPrefix("network-track:") else { return nil }
            guard let resource = try NetworkLibraryService.shared.resource(for: row.id), resource.sourceID == source.id
            else { throw NetworkLibraryError.changedDuringOperation }
            return resource.path
        }
        let roots = try NASImportInventory.roots(for: paths, indexed: indexed.map(\.folder))
        guard roots.count == 1, let root = roots.first, root != .root, NASFolderListing.isBrowsable(root),
              indexed.contains(where: { $0.folder == root }) || FolderNameParser.literalCodes(in: root.components.last ?? "").count == 1
        else { return nil }
        return root
    }

    func refreshNASAttachments(for work: WorkRecord, rescan: Bool) async throws {
        let service = NetworkLibraryService.shared
        guard let repository, let source = service.sources.first(where: { $0.librarySourceID == work.sourceID }),
              source.enabled, [.smb, .webDAV].contains(source.connection.kind) else {
            if rescan { throw NetworkLibraryError.unavailable }
            return
        }
        let indexed = NASCatalog.shared.works.filter { $0.sourceID == source.id && $0.revision == source.revision }
        let initial = try service.fileReference(work)
        let root: ResourcePath
        if let initial {
            guard initial.sourceID == source.id else { throw NetworkLibraryError.changedDuringOperation }
            root = initial.root
        } else if let unique = try inferredNASRoot(work, source: source, indexed: indexed, repository: repository) {
            root = unique
        } else { return }
        let paths: [ResourcePath]
        if !rescan, let files = indexed.first(where: { $0.folder == root })?.otherFiles {
            paths = files
        } else {
            if !rescan, try repository.attachmentRecords(workID: work.id).contains(where: { $0.assetRelativePath == nil }) { return }
            let adapter = try await service.catalogAdapter(for: source)
            let scan = try await NASFolderListing.scan(adapter: adapter, root: root, singleWork: true,
                                                        supported: NetworkLibraryService.supportedAudio)
            paths = scan.folders.first(where: { $0.folder == root })?.otherFiles ?? []
        }
        try Task.checkCancellation()
        guard !LibraryBackupCoordinator.shared.playbackLocked, self.repository === repository,
              service.sources.contains(source), let current = try repository.work(id: work.id),
              current.folderPath == work.folderPath, current.sourceID == work.sourceID,
              try service.fileReference(current) == initial else { throw NetworkLibraryError.changedDuringOperation }
        if initial == nil {
            guard try inferredNASRoot(work, source: source, indexed: indexed, repository: repository) == root,
                  try !repository.works(sourceID: work.sourceID).contains(where: {
                      $0.id != work.id && (try? service.fileReference($0))?.root == root
                  }) else { return }
        }
        try repository.networkTransaction {
            if initial == nil {
                let ref = NASWorkReference(sourceID: source.id, root: root)
                try repository.setSetting("networkFiles." + work.folderPath, String(decoding: try JSONEncoder().encode(ref), as: UTF8.self))
            }
            try repository.addNetworkAttachments(workID: work.id, files: NASWorkReference.attachments(paths))
        }
    }

    func nasLocation(_ record: WorkAttachmentRecord, in work: WorkRecord) throws -> NASAttachmentLocation {
        let service = NetworkLibraryService.shared
        guard record.assetRelativePath == nil, record.workID == work.id, let repository,
              let current = try repository.work(id: work.id), work.folderPath == current.folderPath,
              let ref = try service.fileReference(current),
              let source = service.sources.first(where: { $0.id == ref.sourceID && $0.librarySourceID == current.sourceID }),
              source.enabled, [.smb, .webDAV].contains(source.connection.kind),
              try repository.attachmentRecords(workID: work.id).contains(where: {
                  $0.id == record.id && $0.assetRelativePath == nil && $0.attachment == record.attachment
              }) else { throw NetworkLibraryError.unavailable }
        return NASAttachmentLocation(source: source, reference: ref, record: record, path: try ref.path(record.attachment))
    }

    /// The lease retains a unique, single-use local copy while the importer reads it.
    func readableAttachment(_ record: WorkAttachmentRecord, in work: WorkRecord, limit: Int64 = .max,
                            using adapter: (any ResourceAdapter)? = nil) async throws -> (url: URL, lease: WorkAttachmentDirectoryLease) {
        guard work.folderPath.hasPrefix("network-work:"), record.assetRelativePath == nil else {
            return try openAttachment(record, in: work)
        }
        let location = try nasLocation(record, in: work)
        let reader: any ResourceAdapter
        if let adapter { reader = adapter } else { reader = try await NetworkLibraryService.shared.catalogAdapter(for: location.source) }
        let lease = try WorkAttachmentDirectoryLease.temporary()
        let dest = lease.directory.appendingPathComponent(record.attachment.fileName, isDirectory: false)
        guard dest.deletingLastPathComponent().standardizedFileURL == lease.directory.standardizedFileURL,
              dest.lastPathComponent == location.path.components.last else { throw LibraryEditingError.invalidAssetPath }
        try await TemporaryResourceCopy.write(from: reader, path: location.path, to: dest, byteLimit: limit)
        try Task.checkCancellation()
        let current = try nasLocation(record, in: work)
        guard current.source == location.source, current.path == location.path else { throw NetworkLibraryError.changedDuringOperation }
        return (dest, lease)
    }
}
