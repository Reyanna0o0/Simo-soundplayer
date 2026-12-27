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
    func inferredNASRoot(_ work: WorkRecord, source: NetworkLibrarySource,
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
        // Do not consume a pending preview, or re-add a file from a stale
        // catalog snapshot after a single-work update.
        if !rescan, initial != nil {
            if nasUpdates[work.id] != nil { return }
            if try repository.setting("nasAccepted.v1." + work.folderPath) != nil { return }
        }
        let paths: [ResourcePath]
        if !rescan, let files = indexed.first(where: { $0.folder == root })?.otherFiles {
            paths = files
        } else {
            if !rescan, try repository.attachmentRecords(workID: work.id).contains(where: { $0.assetRelativePath == nil }) { return }
            let adapter = try await service.catalogAdapter(for: source)
            let scan = try await NASFolderListing.scan(adapter: adapter, root: root, singleWork: true,
                                                        supported: NetworkLibraryService.supportedAudio, budget: .shared)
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

// MARK: - NAS timed subtitles

/// The real NAS path, never the queue's empty file path or a temporary copy,
/// identifies a subtitle. A receipt only exists after the cues have been saved.
struct NASSubtitleLink: Codable, Equatable {
    let trackID: Int64
    let subtitleID: Int64
    let sourceID: UUID
    let audio: ResourcePath
    let files: [ResourcePath]

    static func key(_ work: WorkRecord) -> String { "networkSidecars.v1." + work.folderPath }

    static func saved(_ work: WorkRecord, repository: LibraryRepository) throws -> [Self] {
        guard let raw = try repository.setting(key(work)) else { return [] }
        return try JSONDecoder().decode([Self].self, from: Data(raw.utf8))
    }

    func valid(for resource: NetworkTrackResource, tracks: [SubtitleTrackRecord]) -> Bool {
        resource.sourceID == sourceID && resource.path == audio &&
            tracks.contains { $0.id == subtitleID && $0.kind == .sidecar && $0.cueCount > 0 }
    }
}

struct NASSubtitleResult {
    var matched = Set<Int64>()
    var discovered = Set<String>()
    var attached = Set<String>()
}

extension LibraryStore {
    /// Older works can be upgraded when opened. Revisit a partial or deliberately
    /// removed association only on playback or explicit rematch.
    func prepareLegacyNASSubtitles(for work: WorkRecord) {
        guard work.folderPath.hasPrefix("network-work:"), let repository,
              nasUpdates[work.id] == nil,
              (try? repository.setting(NASSubtitleLink.key(work))) == nil,
              attachmentRecords(for: work).contains(where: {
                  $0.assetRelativePath == nil && SubtitleFormat.from(fileExtension: $0.attachment.fileExtension) != nil
              }) else { return }
        prepareNASSubtitles(workID: work.id)
    }

    /// Only the presentation list is filtered. The organizer, the file browser,
    /// the rescan and the playback queue all retain the original inventory.
    func detailSections(for work: WorkRecord) -> [WorkMediaSection] {
        let sections = organizedSections(for: work)
        guard work.folderPath.hasPrefix("network-work:"), let repository, let subtitleRepository,
              let reference = try? NetworkLibraryService.shared.fileReference(work),
              let links = try? NASSubtitleLink.saved(work, repository: repository), !links.isEmpty else { return sections }
        let ids = Set(sections.flatMap(\.items).compactMap { item -> Int64? in
            if case .track(let row) = item { return row.id }
            return nil
        })
        var hidden = Set<ResourcePath>()
        for link in links where ids.contains(link.trackID) && reference.sourceID == link.sourceID {
            guard let resource = try? NetworkLibraryService.shared.resource(for: link.trackID),
                  let tracks = try? subtitleRepository.tracks(forTrackID: link.trackID),
                  link.valid(for: resource, tracks: tracks) else { continue }
            hidden.formUnion(link.files)
        }
        guard !hidden.isEmpty else { return sections }
        return sections.compactMap { original in
            var section = original
            section.items.removeAll { item in
                guard case .attachment(let record) = item, record.assetRelativePath == nil,
                      SubtitleFormat.from(fileExtension: record.attachment.fileExtension) != nil,
                      let path = try? reference.path(record.attachment) else { return false }
                return hidden.contains(path)
            }
            return section.items.isEmpty ? nil : section
        }
    }

    /// Import, explicit rematch and first playback of older works share the same
    /// path matching, read limits, ownership checks and activation policy.
    func matchNASSubtitles(for work: WorkRecord, only trackID: Int64? = nil,
                           listSiblings: Bool = false) async throws -> NASSubtitleResult {
        var result = NASSubtitleResult()
        let service = NetworkLibraryService.shared
        guard work.folderPath.hasPrefix("network-work:"), let repository, let subtitleRepository,
              !LibraryBackupCoordinator.shared.playbackLocked,
              let source = service.sources.first(where: { $0.librarySourceID == work.sourceID }),
              source.enabled, [.smb, .webDAV].contains(source.connection.kind) else { return result }
        let ref = try service.fileReference(work)
        guard ref == nil || ref?.sourceID == source.id else { throw NetworkLibraryError.changedDuringOperation }
        let revision = fileRelinkRevision
        let rows = try repository.tracks(workID: work.id)
        var resources: [Int64: NetworkTrackResource] = [:]
        for row in rows where row.filePath.hasPrefix("network-track:") {
            guard let resource = try service.resource(for: row.id), resource.sourceID == source.id,
                  NASFolderListing.isBrowsable(resource.path), resource.path != .root else { continue }
            resources[row.id] = resource
        }
        let targets = rows.compactMap { row in
            resources[row.id] != nil && (trackID == nil || row.id == trackID) ? row.id : nil
        }
        guard !targets.isEmpty else { return result }
        var paths = Set<ResourcePath>()
        if let ref {
            for file in try repository.attachmentRecords(workID: work.id) where file.assetRelativePath == nil {
                guard SubtitleFormat.from(fileExtension: file.attachment.fileExtension) != nil,
                      let path = try? ref.path(file.attachment) else { continue }
                paths.insert(path)
            }
        }
        let originals = resources.values.map(\.path.string)
        func validate() throws {
            try Task.checkCancellation()
            guard !LibraryBackupCoordinator.shared.playbackLocked, self.repository === repository,
                  self.subtitleRepository === subtitleRepository, service.sources.contains(source),
                  revision == fileRelinkRevision, let current = try repository.work(id: work.id),
                  current.folderPath == work.folderPath, current.sourceID == work.sourceID,
                  try service.fileReference(current) == ref else { throw NetworkLibraryError.changedDuringOperation }
        }
        var adapter: (any ResourceAdapter)?
        func reader() async throws -> any ResourceAdapter {
            try validate()
            if let adapter { return adapter }
            let client = try await service.catalogAdapter(for: source)
            try validate()
            adapter = client
            return client
        }
        // Older track-only imports have no work root. Do not infer a common
        // ancestor, scan other works or start a full NAS refresh.
        if ref == nil || listSiblings || (paths.isEmpty && trackID != nil) {
            let parents = Set(targets.compactMap { id in resources[id]?.path.components.dropLast().joined(separator: "/") })
            for name in parents.sorted() {
                let parent = try ResourcePath(name)
                let children = try await reader().listChildren(at: parent)
                try validate()
                for child in children where !child.metadata.isDirectory {
                    let path = child.path
                    guard Array(path.components.dropLast()) == parent.components, NASFolderListing.isBrowsable(path),
                          SubtitleFormat.from(fileExtension: (path.string as NSString).pathExtension) != nil else { continue }
                    paths.insert(path)
                }
            }
        }
        guard !paths.isEmpty else { return result }
        let subtitles = paths.map(\.string).sorted()
        result.discovered = Set(subtitles)
        let matches = await Task.detached(priority: .utility) {
            SubtitleSidecarFinder.importMatches(audioPaths: originals, subtitlePaths: subtitles,
                                                selectedAudioPaths: Set(originals))
        }.value
        try validate()
        var remaining: Int64 = 128 * 1024 * 1024
        func read(_ match: SidecarSubtitleMatch) async throws -> [SubtitleCue] {
            let path = try ResourcePath(match.path)
            guard paths.contains(path) else { throw ResourceAccessError.notFound }
            let client = try await reader()
            let lease = try WorkAttachmentDirectoryLease.temporary()
            defer { withExtendedLifetime(lease) {} }
            let url = lease.directory.appendingPathComponent("sidecar")
            try await TemporaryResourceCopy.write(from: client, path: path, to: url,
                                                   byteLimit: min(remaining, 32 * 1024 * 1024))
            try validate()
            remaining -= Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0)
            return try await Task.detached(priority: .utility) {
                let data = try Data(contentsOf: url)
                guard let text = SubtitleTextDecoder.decode(data: data) else { return [] }
                return SubtitleParser.parse(text, formatHint: match.format).cues
            }.value
        }
        let knownLinks = Dictionary(grouping: try NASSubtitleLink.saved(work, repository: repository), by: \.trackID)
        var inserted = Set<Int64>()
        defer { if !inserted.isEmpty { importedSubtitleTracks.send(inserted) } }
        for id in targets {
            try validate()
            guard let resource = resources[id], let match = matches[resource.path.string],
                  match.confidence > 0.5 else { continue }
            let pair = SubtitleSidecarFinder.importPair(for: match, subtitlePaths: subtitles)
            let primary = try ResourcePath(pair.primary.path)
            let label = primary.components.last ?? pair.primary.path
            let existing = try subtitleRepository.tracks(forTrackID: id)
            if let link = knownLinks[id]?.first(where: { $0.files.first == primary &&
                $0.valid(for: resource, tracks: existing) }) {
                result.matched.insert(id)
                result.attached.formUnion(link.files.map(\.string))
                continue
            }
            guard !existing.contains(where: { $0.kind == .sidecar && $0.label == label }) else { continue }
            do {
                var cues = try await read(pair.primary)
                guard cues.contains(where: { $0.hasTiming && !$0.text.isEmpty }) else { continue }
                var files = [primary]
                if let translation = pair.secondary, let other = try? await read(translation), !other.isEmpty {
                    let original = cues
                    let merged = await Task.detached(priority: .utility) {
                        SubtitleTranslationMerger.merge(primary: original, secondary: other)
                    }.value
                    if merged.contains(where: { $0.translatedText?.isEmpty == false }) {
                        cues = merged
                        files.append(try ResourcePath(translation.path))
                    }
                }
                try validate()
                guard let current = try service.resource(for: id), current.sameBinding(as: resource),
                      try repository.track(id: id)?.workID == work.id else { throw CancellationError() }
                // Re-read after suspension: playback, manual edits and bulk import may overlap.
                let latest = try subtitleRepository.tracks(forTrackID: id)
                guard latest == existing else { continue }
                try repository.networkTransaction {
                    let saved = try subtitleRepository.createTrack(trackID: id, kind: .sidecar,
                        language: pair.primary.languageHint, label: label, cues: cues,
                        note: "导入作品时自动配对", activate: subtitleRepository.shouldActivateNewSidecar(alongside: latest))
                    var links = try NASSubtitleLink.saved(work, repository: repository)
                    links.removeAll { $0.trackID == id && !$0.valid(for: resource, tracks: latest) }
                    links.append(NASSubtitleLink(trackID: id, subtitleID: saved.track, sourceID: source.id,
                                                 audio: resource.path, files: files))
                    try repository.setSetting(NASSubtitleLink.key(work), String(decoding: try JSONEncoder().encode(links), as: UTF8.self))
                }
                inserted.insert(id)
                result.matched.insert(id)
                result.attached.formUnion(files.map(\.string))
            } catch is CancellationError { throw CancellationError() }
            catch {
                try validate()
                // An unavailable subtitle cannot roll back usable audio or suppress the attachment.
                DebugLog.write("网络字幕读取或保存失败，已保留原附件。")
            }
        }
        return result
    }
}
