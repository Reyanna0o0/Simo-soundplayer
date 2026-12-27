import Foundation
import ResourceAccessCore

/// Only files actually accepted by this copy of the work belong here. A
/// directory refresh must never acknowledge a still-unapplied replacement.
struct NASAcceptedFiles: Codable {
    let sourceID: UUID
    let revision: UUID
    let root: ResourcePath
    var files: [String: ResourceRevision]

    init(source: NetworkLibrarySource, root: ResourcePath, files: [String: ResourceRevision]) {
        sourceID = source.id
        revision = source.revision
        self.root = root
        self.files = files
    }

    func save(for work: WorkRecord, in repository: LibraryRepository) throws {
        try repository.setSetting("nasAccepted.v1." + work.folderPath,
                                  String(decoding: try JSONEncoder().encode(self), as: UTF8.self))
    }
}

struct NASUpdateNotice: Codable, Equatable, Identifiable {
    let id: Int64
    let sourceID: UUID
    let revision: UUID
    let root: ResourcePath
    let additions: Int
    let changes: Int
    let review: Int
    var canApply: Bool { additions + changes > 0 }
    var summary: String {
        var parts = [String]()
        if additions > 0 { parts.append(L10n.text("新增") + " \(additions)") }
        if changes > 0 { parts.append(L10n.text("更新") + " \(changes)") }
        if review > 0 { parts.append(L10n.text("待核对") + " \(review)") }
        return parts.joined(separator: " · ")
    }
}

struct NASWorkCheck {
    let work: WorkRecord
    let source: NetworkLibrarySource
    let ref: NASWorkReference
    let files: [String:ResourceRevision]
    let audio: Set<String>
    let bindings: [String:Binding]
    let attachments: Set<String>
    let accepted: [String: ResourceRevision]
    let excluded: Set<String>
    var delta: NASFileChanges

    struct Binding: Equatable {
        let id: Int64
        let opaquePath: String
        let json: String
        let resource: NetworkTrackResource
    }

    var notice: NASUpdateNotice? {
        guard delta.applicable + delta.review > 0 else { return nil }
        return NASUpdateNotice(id: work.id, sourceID: source.id, revision: source.revision, root: ref.root,
            additions: delta.newAudio.count + delta.newAttachments.count,
            changes: delta.moves.count + delta.changedAttachments.count, review: delta.review)
    }

    func path(_ relative: String) throws -> ResourcePath {
        let suffix = try ResourcePath(relative)
        guard suffix != .root, NASFolderListing.isBrowsable(suffix), files[relative] != nil else {
            throw LibraryEditingError.invalidAssetPath
        }
        return try ResourcePath((ref.root.components + suffix.components).joined(separator: "/"))
    }

    var readableText: [String] {
        attachments.filter { file in
            guard files[file] != nil, !audio.contains(file), !excluded.contains(file) else { return false }
            let ext = (file as NSString).pathExtension
            return SubtitleFormat.from(fileExtension: ext) != nil ||
                (AutomaticPDFScripts.supports(ext) && !AutomaticPDFScripts.isNotice(file))
        }.sorted(by: NaturalSort.compare)
    }

    /// Comparing a preview to the fresh listing prevents a bulk operation from
    /// silently committing additional files that were never shown.
    func agrees(with newer: Self) -> Bool {
        work.folderPath == newer.work.folderPath && work.id == newer.work.id && source == newer.source &&
        ref == newer.ref && files == newer.files && audio == newer.audio && delta == newer.delta &&
        bindings.mapValues(\.id) == newer.bindings.mapValues(\.id) && attachments == newer.attachments &&
        excluded == newer.excluded
    }
}

extension LibraryStore {
    func restoreNASNotices() {
        guard let repository, let rows = try? repository.networkUpdateNotices() else { return }
        let sources = NetworkLibraryService.shared.sources
        var next: [Int64: NASUpdateNotice] = [:]
        for (id,sourceID,value,folder) in rows {
            guard let n = try? JSONDecoder().decode(NASUpdateNotice.self, from: Data(value.utf8)), n.id == id,
                  let ref = try? JSONDecoder().decode(NASWorkReference.self, from: Data(folder.utf8)),
                  ref.sourceID == n.sourceID, ref.root == n.root,
                  sources.contains(where: { $0.enabled && $0.id == n.sourceID && $0.revision == n.revision &&
                      $0.librarySourceID == sourceID }) else { continue }
            next[id] = n
        }
        if nasUpdates != next { nasUpdates = next }
    }

    private func saveNASNotice(_ value: NASUpdateNotice?, work: WorkRecord, repo: LibraryRepository) throws {
        let key = "nasNotice.v1." + work.folderPath
        let raw = try value.map { String(decoding: try JSONEncoder().encode($0), as: UTF8.self) } ?? ""
        if (try repo.setting(key) ?? "") != raw { try repo.setSetting(key, raw) }
    }

    private func validateNASWork(_ work: WorkRecord, _ source: NetworkLibrarySource, _ ref: NASWorkReference,
                                 repository repo: LibraryRepository) throws {
        try Task.checkCancellation()
        let network = NetworkLibraryService.shared
        guard !LibraryBackupCoordinator.shared.playbackLocked, !LibraryBackupCoordinator.shared.isBusy,
              !LibraryBackupCoordinator.shared.restoreReady, repository === repo,
              network.sources.contains(source), source.enabled, source.librarySourceID == work.sourceID,
              ref.sourceID == source.id, NASFolderListing.isBrowsable(ref.root),
              let current = try repo.work(id: work.id), current.folderPath == work.folderPath,
              current.sourceID == source.librarySourceID, try network.fileReference(current) == ref else {
            throw NetworkLibraryError.changedDuringOperation
        }
    }

    private func makeNASCheck(_ work: WorkRecord, source: NetworkLibrarySource,
                              ref: NASWorkReference, files: [String:ResourceRevision], audio: Set<String>,
                              owners: [String:Int64], repo: LibraryRepository, seed: Bool) throws -> NASWorkCheck {
        let root = ref.root
        let prefix = root == .root ? "" : root.string + "/"
        var bindings: [String:NASWorkCheck.Binding] = [:]
        var oldAudio: [String:ResourceRevision] = [:]
        for (id,key,json) in try repo.networkBindings(workID: work.id) {
            let resource = try JSONDecoder().decode(NetworkTrackResource.self, from: Data(json.utf8))
            guard resource.sourceID == source.id, resource.path.components.starts(with: root.components),
                  resource.path.components.count > root.components.count else { throw CatalogError.stale }
            let relative = resource.path.components.dropFirst(root.components.count).joined(separator: "/")
            guard bindings[relative] == nil else { throw CatalogError.conflict }
            bindings[relative] = .init(id: id, opaquePath: key, json: json, resource: resource)
            let expected = resource.expectedRevision
            oldAudio[relative] = .init(size:resource.byteCount ?? expected?.size, etag:expected?.etag,
                modifiedAt:expected?.modifiedAt, contentHash:resource.verifiedSHA256 ?? expected?.contentHash)
        }
        let attachments = Set(try repo.attachmentRecords(workID:work.id).filter { $0.assetRelativePath == nil }
            .map { $0.attachment.relativePath })
        let excluded = try repo.excludedFiles(workID:work.id,kind:"track")
            .union(repo.excludedFiles(workID:work.id,kind:"attachment"))
        var accepted = NASAcceptedFiles(source:source,root:root,files:[:])
        if let raw = try repo.setting("nasAccepted.v1." + work.folderPath) {
            let saved = try JSONDecoder().decode(NASAcceptedFiles.self, from: Data(raw.utf8))
            if saved.sourceID == source.id, saved.revision == source.revision, saved.root == root { accepted = saved }
        }
        // Pre-65 imports kept names only. Never infer replacement from the
        // absence of a previous timestamp. Manual text recheck is still available.
        if seed {
            let count = accepted.files.count
            for name in attachments where accepted.files[name] == nil { accepted.files[name] = files[name] }
            if count != accepted.files.count { try accepted.save(for: work, in: repo) }
        }
        let occupied = Set(audio.filter { path in owners[prefix + path].map { $0 != work.id } == true })
        let delta = NASFileChanges.compare(audio:oldAudio,files:attachments,accepted:accepted.files,
            current:files,playable:audio,ignored:excluded,occupied:occupied)
        return NASWorkCheck(work:work,source:source,ref:ref,files:files,audio:audio,bindings:bindings,
                            attachments:attachments,accepted:accepted.files,excluded:excluded,delta:delta)
    }

    /// Called only after a complete, validated scope was committed. Never
    /// enumerate network folders a second time or read media in this pass.
    func recordNASChanges(source: NetworkLibrarySource, scope: NASCatalogScope, listings: [NASFolderListing]) async {
        guard let repo = repository, let works = try? repo.works(sourceID: source.librarySourceID),
              let owners = try? repo.networkOwners(sourceID:source.librarySourceID) else { return }
        let byFolder = Dictionary(listings.map { ($0.folder,$0) }, uniquingKeysWith: { first,_ in first })
        for work in works where work.folderPath.hasPrefix("network-work:") {
            await Task.yield()
            do {
                guard let ref = try NetworkLibraryService.shared.fileReference(work),
                      ref.sourceID == source.id, ref.root.components.starts(with:scope.root.components),
                      !scope.singleWork || scope.root == ref.root else { continue }
                try validateNASWork(work,source,ref,repository:repo)
                let notice: NASUpdateNotice?
                if let row = byFolder[ref.root], let files = row.fileRevisions {
                    let audio = Set(row.audio.map { $0.components.dropFirst(ref.root.components.count).joined(separator:"/") })
                    notice = try makeNASCheck(work,source:source,ref:ref,files:files,audio:audio,
                                              owners:owners,repo:repo,seed:true).notice
                } else {
                    // A vanished root is a review, never a request to delete or
                    // associate a different folder sharing the same product code.
                    notice = NASUpdateNotice(id:work.id,sourceID:source.id,revision:source.revision,root:ref.root,
                                             additions:0,changes:0,review:1)
                }
                try saveNASNotice(notice,work:work,repo:repo)
            } catch is CancellationError { break }
            catch { DebugLog.write("略过不能确认来源的作品，保留上一次更新记录。") }
        }
        restoreNASNotices()
    }

    func checkNASContents(workID: Int64) async throws -> NASWorkCheck {
        guard let repo = repository, let work = try repo.work(id:workID), work.folderPath.hasPrefix("network-work:"),
              let source = NetworkLibraryService.shared.sources.first(where: { $0.enabled &&
                  $0.librarySourceID == work.sourceID && [.smb,.webDAV].contains($0.connection.kind) }) else {
            throw NetworkLibraryError.unavailable
        }
        let network = NetworkLibraryService.shared
        guard let ref = try network.fileReference(work) else { throw NASUpdateError.noRoot }
        try validateNASWork(work,source,ref,repository:repo)
        guard !NASCatalog.shared.busy.contains(source.id) else { throw NASCatalogError.concurrent }
        try await NASReadBudget.shared.yieldToPlayback(on:source.id)
        let adapter = try await network.catalogAdapter(for:source)
        let scan = try await NASFolderListing.scan(adapter:adapter,root:ref.root,singleWork:true,
                                                    supported:NetworkLibraryService.supportedAudio,budget:.shared)
        try validateNASWork(work,source,ref,repository:repo)
        guard !NASCatalog.shared.busy.contains(source.id) else { throw NASCatalogError.concurrent }
        let row = scan.folders.first
        let audio = Set((row?.audio ?? []).map { $0.components.dropFirst(ref.root.components.count).joined(separator:"/") })
        let check = try makeNASCheck(work,source:source,ref:ref,files:row?.fileRevisions ?? [:],audio:audio,
                                     owners:repo.networkOwners(sourceID:source.librarySourceID, root:ref.root.string),repo:repo,seed:true)
        try saveNASNotice(check.notice,work:work,repo:repo)
        if nasUpdates[workID] != check.notice { nasUpdates[workID] = check.notice }
        return check
    }
}

enum NASUpdateError: LocalizedError {
    case noRoot, changed, invalidSubtitle
    var errorDescription: String? {
        switch self {
        case .noRoot: return L10n.text("无法确认这部作品的原文件夹。请先在作品文件中核对来源。")
        case .changed: return L10n.text("文件或关联已改变，请重新检查后再更新。")
        case .invalidSubtitle: return L10n.text("字幕没有可用的时间轴，已保留原内容。")
        }
    }
}

extension LibraryStore {
    /// Each selected work commits independently. Recheck the live listing and
    /// compare with the preview; never append a stale or cross-source selection.
    func applyNASUpdate(_ preview: NASWorkCheck, textRecheck: Bool = false) async throws -> Int {
        guard let repo = repository, let sr = subtitleRepository else { throw LibraryEditingError.unavailable }
        let check = try await checkNASContents(workID: preview.work.id)
        guard preview.agrees(with: check) else { throw NASUpdateError.changed }
        let work = check.work, source = check.source, delta = check.delta
        guard delta.applicable > 0 || textRecheck else { return 0 }
        guard delta.newAudio.count <= 500 else { throw NetworkLibraryError.emptySelection }
        let network = NetworkLibraryService.shared
        let adapter = try await network.catalogAdapter(for:source)
        let previousTracks = try repo.tracks(workID:work.id)
        var tracks = [TrackRecord]()
        var projected = [Int64:String]()
        var ids = [String:Int64]()
        let original = Dictionary(uniqueKeysWithValues: previousTracks.map { ($0.id,$0) })
        for (relative,binding) in check.bindings {
            guard var track = original[binding.id] else { throw NASUpdateError.changed }
            let path = delta.moves[relative] ?? relative
            track.relativePath = path
            track.fileName = (path as NSString).lastPathComponent
            ids[path] = track.id
            tracks.append(track)
        }
        var inserts = [NetworkImportTrack]()
        func encoded(_ resource: NetworkTrackResource) throws -> String {
            String(decoding: try JSONEncoder().encode(resource), as: UTF8.self)
        }
        // Verify only the new audio locators, never download the audio for a scan.
        for path in delta.newAudio {
            let url = try check.path(path)
            try await NASReadBudget.shared.yieldToPlayback(on:source.id)
            let metadata = try await adapter.metadata(at:url)
            guard let listed = check.files[path], !metadata.isDirectory, (metadata.size ?? 1) > 0,
                  listed.match(metadata.revision) != .different,
                  metadata.size == nil || listed.size == nil || listed.size == metadata.size else { throw NASUpdateError.changed }
            let item = NetworkTrackResource(sourceID:source.id,path:url,expectedRevision:metadata.revision,byteCount:metadata.size)
            let kind = (path as NSString).pathExtension.lowercased(), name = (path as NSString).lastPathComponent
            let placeholder = -Int64(inserts.count+1)
            projected[placeholder] = path
            tracks.append(TrackRecord(id:placeholder,workID:work.id,fileName:name,filePath:"network-track:planned",
                                      relativePath:path,fileType:kind,category:CatalogGrouping.category(path)))
            inserts.append(.init(name:name,relativePath:url.string,fileType:kind,byteCount:metadata.size,
                                  modifiedAt:metadata.revision.modifiedAt,resourceJSON:try encoded(item)))
        }
        let documents = try await NASUpdateDocuments.prepare(check:check,tracks:tracks,textRecheck:textRecheck,adapter:adapter)
        let durations = Dictionary(uniqueKeysWithValues: previousTracks.compactMap { row in
            row.durationMS.map { (row.id, $0) }
        })
        try validateNASWork(work,source,check.ref,repository:repo)
        guard !NASCatalog.shared.busy.contains(source.id), sr === subtitleRepository else { throw NASCatalogError.concurrent }
        var refreshed = Set<Int64>()
        let notice = try repo.networkTransaction { () -> NASUpdateNotice? in
            let owners = try repo.networkOwners(sourceID:source.librarySourceID,root:check.ref.root.string)
            let latest = try makeNASCheck(work,source:source,ref:check.ref,files:check.files,
                audio:check.audio,owners:owners,repo:repo,seed:false)
            guard check.agrees(with:latest) else { throw NASUpdateError.changed }
            var links = try NASSubtitleLink.saved(work,repository:repo)
            let priorLinks = links
            for (from,to) in delta.moves {
                guard let before = latest.bindings[from], let after = check.files[to], let bytes = after.size,
                      let digest = AudioRevisionCheck.digest(after.contentHash),
                      digest == AudioRevisionCheck.digest(before.resource.verifiedSHA256 ?? before.resource.expectedRevision?.contentHash)
                else { throw NASUpdateError.changed }
                let newPath = try check.path(to)
                let updated = NetworkTrackResource(sourceID:source.id,path:newPath,expectedRevision:after,
                                                    byteCount:bytes,verifiedSHA256:digest)
                try repo.moveNetworkLocator(workID:work.id,trackID:before.id,sourceID:source.librarySourceID,
                    trackPath:before.opaquePath,previousJSON:before.json,replacementJSON:encoded(updated),
                    relative:to,locator:newPath.string,bytes:bytes,modifiedAt:after.modifiedAt,
                    previousFolder:repo.setting("networkFiles."+work.folderPath),replacementFolder:nil,verified:true)
                links = links.map { link in
                    guard link.trackID == before.id, link.sourceID == source.id, link.audio == before.resource.path
                    else { return link }
                    return NASSubtitleLink(trackID:before.id,subtitleID:link.subtitleID,sourceID:source.id,
                                           audio:newPath,files:link.files)
                }
            }
            try repo.appendNetworkAudio(workID:work.id,sourceID:source.librarySourceID,
                                        root:check.ref.root.string,tracks:inserts)
            let paths = try delta.newAttachments.map { try ResourcePath($0) }
            try repo.addNetworkAttachments(workID:work.id,files:NASWorkReference.attachments(paths))
            if !inserts.isEmpty {
                for row in try repo.tracks(workID:work.id) where original[row.id] == nil {
                    guard let path = row.relativePath, ids[path] == nil else { throw NASUpdateError.changed }
                    ids[path] = row.id
                }
            }
            for item in documents.timed {
                try Task.checkCancellation()
                guard let id = ids[item.audio] else { throw NASUpdateError.changed }
                let audio = try check.path(item.audio)
                let files = try item.files.map { try check.path($0) }
                let existing = try sr.tracks(forTrackID:id)
                let sidecars = Set(existing.filter { $0.kind == .sidecar }.map(\.id))
                let prior: NASSubtitleLink? = links.first(where: { link in
                    guard link.trackID == id, link.sourceID == source.id, link.audio == audio else { return false }
                    return link.files.first == files.first && sidecars.contains(link.subtitleID)
                })
                let saved = try sr.saveNetworkSubtitle(trackID:id,previousID:prior?.subtitleID,
                    label:(item.primary.path as NSString).lastPathComponent,language:item.primary.languageHint,cues:item.cues)
                links.removeAll { $0.trackID == id && $0.files.first == files.first }
                links.append(.init(trackID:id,subtitleID:saved,sourceID:source.id,audio:audio,files:files))
                refreshed.insert(id)
            }
            if links != priorLinks {
                try repo.setSetting(NASSubtitleLink.key(work),String(decoding:try JSONEncoder().encode(links),as:UTF8.self))
            }
            for document in documents.scripts.documents {
                try Task.checkCancellation()
                let assignments = try document.assignments.map { assignment in
                    var row = assignment
                    if let temporary = row.trackID, temporary < 0 {
                        guard let path = projected[temporary], let actual = ids[path] else { throw NASUpdateError.changed }
                        row.trackID = actual
                    }
                    return row
                }
                guard assignments.contains(where: { $0.trackID != nil }) else { continue }
                try sr.importScriptSections(assignments,fileName:document.relativePath,automatically:true,
                                            keepImportedHistory:true,durationsMS:durations)
                refreshed.formUnion(assignments.compactMap(\.trackID))
            }
            let applied = check.attachments.union(delta.newAttachments).subtracting(check.audio)
            // A temporarily missing script might return with new contents.
            // Accepting other bonuses must not erase its last known revision.
            var receipt = latest.accepted.filter { applied.contains($0.key) }
            for path in applied {
                if let revision = check.files[path] { receipt[path] = revision }
            }
            try NASAcceptedFiles(source:source,root:check.ref.root,files:receipt).save(for:work,in:repo)
            let remaining = try makeNASCheck(work,source:source,ref:check.ref,files:check.files,audio:check.audio,
                owners:owners,repo:repo,seed:false).notice
            try saveNASNotice(remaining,work:work,repo:repo)
            try Task.checkCancellation()
            return remaining
        }
        nasUpdates[work.id] = notice
        if !refreshed.isEmpty { importedSubtitleTracks.send(refreshed) }
        return documents.review.count
    }
}
