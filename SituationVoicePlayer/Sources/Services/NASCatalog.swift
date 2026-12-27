import Foundation
import Combine
import ResourceAccessCore

struct NASIndexedWork: Identifiable, Codable, Equatable, Sendable {
    let id: String
    let sourceID: UUID
    let revision: UUID
    let folder: ResourcePath
    let title: String
    let rjCode: String?
    let paths: [ResourcePath]
    let coverPath: ResourcePath?
    let unsupportedCount: Int
    let folderRevision: ResourceRevision?
    // A missing state means build 48's fully indexed, nonempty track array.
    enum TrackCheck: String, Codable, Sendable { case pending, empty }
    var trackCheck: TrackCheck?
    /// Relative to folder. nil = the saved index predates file inventories.
    var otherFiles: [ResourcePath]?
    // Parallel to otherFiles. Audio already has its own expected revision.
    var attachmentRevisions: [ResourceRevision]?
    var canImport: Bool { hasTracks || (trackCheck == .empty && otherFiles?.isEmpty == false) }
    var hasTracks: Bool { trackCheck == nil && !paths.isEmpty }
    var trackSummary: String {
        switch trackCheck {
        case .pending: return "待核对音轨"
        case .empty: return otherFiles?.isEmpty == false ? "\(otherFiles?.count ?? 0) 个文件 · 无可播放音轨" : "未找到支持的音轨"
        case nil: return "\(paths.count) 轨"
        }
    }
    func validContents(in scope:NASCatalogScope) -> Bool {
        if let files = otherFiles {
            guard files.allSatisfy({ !$0.components.isEmpty && NASFolderListing.isBrowsable($0) }) else { return false }
            if trackCheck == .empty { return paths.isEmpty }
        }
        if trackCheck == nil { return !paths.isEmpty }
        let label = folder.components.last ?? ""
        let codes = FolderNameParser.literalCodes(in:label)
        return !scope.singleWork && paths.isEmpty && coverPath == nil &&
            folder.components.count == scope.root.components.count + 1 &&
            title == label && codes.count == 1 && codes.first?.hasPrefix("RJ") == true &&
            rjCode == FolderNameParser.rjCode(from:label)
    }
}

struct NASCatalogScope: Identifiable, Codable, Equatable, Sendable {
    let root: ResourcePath
    let singleWork: Bool
    let sourceID: UUID
    let revision: UUID
    let updated: Date
    let unsupported: Int
    let emptyFiles: Int
    var entries: [NASIndexedWork]
    // Optional additions preserve saved ranges from build 47.
    var linksPurchases: Bool?
    var checksOnOpen: Bool?
    var checkedAt: Date?
    var addedCount: Int?
    var partial: Bool?
    var needsVerification: Bool?
    var lastPaidOnly: Bool?
    var linked: Bool { linksPurchases ?? true }
    var automatic: Bool { checksOnOpen == true && !singleWork }
    var id: String { sourceID.uuidString + "/" + root.string }
}

enum NASScanMode { case full, additions, purchased, discover }

enum NASCatalogError: LocalizedError {
    case purchasesChanged, overlap, referenced, invalidName, uncertain, concurrent, damaged, conflict
    var errorDescription: String? {
        switch self {
        case .purchasesChanged: return "已购清单为空或已变更。请确认已购清单和关联设置后重试。"
        case .overlap: return "这个目录与已选范围重叠，请刷新原范围或先移除原索引。"
        case .referenced: return "这个文件夹已关联媒体库或其他来源。为保留播放路径，暂不允许改名。"
        case .invalidName: return "请保留原作品编号，使用新的文件夹名称。"
        case .uncertain: return "改名结果尚未确认。请先刷新目录，核对新旧位置后再操作。"
        case .concurrent: return "来源已变更或正在处理其他操作，请刷新后重试。"
        case .damaged: return "这份目录索引无法读取，请移除本机索引后重新选择范围。"
        case .conflict: return "目标文件夹已存在，或原文件夹已变化。请刷新后再试。"
        }
    }
}

@MainActor
final class NASCatalog: ObservableObject {
    static let shared = NASCatalog()
    weak var updateStore: LibraryStore?

    // Developer-only comparisons can cap selected full scans at the prior
    // three readers in the same process. No setting is stored in the library.
    private var comparisonLimits = NetworkTiming.enabled
        ? (ProcessInfo.processInfo.environment["SIMO_NAS_WIDTHS"] ?? "").split(separator: ",").prefix(12).compactMap { Int($0) }
        : []
    @Published private(set) var works: [NASIndexedWork] = []
    @Published private(set) var scopes: [NASCatalogScope] = []
    @Published private(set) var progress: [UUID:String] = [:]
    @Published private(set) var busy: Set<UUID> = []
    @Published private(set) var unreadable: Set<UUID> = []
    @Published private var stale: Set<String> = []
    // A grant is local to this process and this exact configuration. Restoring a
    // backup, rebinding, disabling or relaunching can never enable remote writes.
    @Published private var grants: [UUID:UUID] = [:]
    private(set) var unlinkedFolders = Set<String>()
    private var automaticAttempts: [String:Date] = [:]
    private var byID: [String:NASIndexedWork] = [:]
    private weak var repository: LibraryRepository?
    private var network: NetworkLibraryService { .shared }
    private func key(_ id: UUID) -> String { "nasCatalog.v1." + id.uuidString }
    private func checkWritable() throws {
        guard !LibraryBackupCoordinator.shared.isBusy, !LibraryBackupCoordinator.shared.restoreReady,
              !LibraryBackupCoordinator.shared.playbackLocked else { throw NetworkLibraryError.backupInProgress }
    }

    static func message(_ error: Error) -> String {
        if let error = error as? NASCatalogError { return error.localizedDescription }
        return NetworkLibraryService.message(for:error)
    }

    func attach(repository: LibraryRepository, sources:[NetworkLibrarySource]) {
        if self.repository !== repository { grants.removeAll(); stale.removeAll(); automaticAttempts.removeAll() }
        self.repository = repository
        var next: [NASCatalogScope] = []
        var failed: Set<UUID> = []
        for source in sources where source.enabled && [.smb,.webDAV].contains(source.connection.kind) {
            do {
                guard let data = try repository.setting(key(source.id)) else { continue }
                let records = try JSONDecoder().decode([NASCatalogScope].self, from:Data(data.utf8))
                var ids = Set<String>(), roots = Set<ResourcePath>()
                for scope in records where scope.sourceID == source.id && scope.revision == source.revision {
                    guard roots.insert(scope.root).inserted, NASFolderListing.isBrowsable(scope.root) else { throw NASCatalogError.damaged }
                    for item in scope.entries {
                        guard item.sourceID == source.id, item.revision == source.revision,
                              ids.insert(item.id).inserted, item.validContents(in:scope),
                              NASFolderListing.isBrowsable(item.folder),
                              item.folder.components.starts(with:scope.root.components),
                              item.paths.allSatisfy({ $0.components.starts(with:item.folder.components) &&
                                  $0.components.count > item.folder.components.count && NASFolderListing.isBrowsable($0) }),
                              item.coverPath.map({ $0.components.starts(with:item.folder.components) && NASFolderListing.isBrowsable($0) }) ?? true
                        else { throw NASCatalogError.damaged }
                    }
                    next.append(scope)
                }
            } catch {
                failed.insert(source.id)
                next.removeAll { $0.sourceID == source.id }
            }
        }
        grants = grants.filter { id,rev in sources.contains { $0.id == id && $0.enabled && $0.revision == rev } && !failed.contains(id) }
        unreadable = failed
        let active = Set(next.map(\.id))
        stale.formIntersection(active)
        automaticAttempts = automaticAttempts.filter { active.contains($0.key) }
        publish(next)
    }

    private func publish(_ next: [NASCatalogScope]) {
        let rows = next.flatMap(\.entries)
        let unlinked = Set(next.filter { !$0.linked }.flatMap { $0.entries.map(\.id) })
        // Updating only the last check time must not rebuild every catalog card and tag.
        if rows == works && unlinked == unlinkedFolders {
            scopes = next
            return
        }
        byID = Dictionary(rows.map { ($0.id,$0) }, uniquingKeysWith:{ first,_ in first })
        unlinkedFolders = unlinked
        scopes = next
        works = rows
    }

    func source(for work: NASIndexedWork) -> NetworkLibrarySource? {
        guard let current = byID[work.id], current.sourceID == work.sourceID,
              current.folder == work.folder, current.revision == work.revision else { return nil }
        return network.sources.first { $0.id == work.sourceID && $0.revision == work.revision && $0.enabled }
    }

    func isStale(_ work: NASIndexedWork) -> Bool {
        guard let scope = scopes.first(where:{ $0.sourceID == work.sourceID &&
            $0.revision == work.revision && work.folder.components.starts(with:$0.root.components) }) else { return true }
        return isStale(scope)
    }

    func isStale(_ scope: NASCatalogScope) -> Bool {
        stale.contains(scope.id) || scope.needsVerification == true || Date().timeIntervalSince(scope.updated) > 86_400
    }

    func canManage(_ source: NetworkLibrarySource) -> Bool {
        source.enabled && grants[source.id] == source.revision && network.sources.contains(source)
    }

    func setManagement(_ enabled: Bool, for source: NetworkLibrarySource) {
        guard enabled, source.enabled, !busy.contains(source.id), !unreadable.contains(source.id),
              network.sources.contains(source), [.smb,.webDAV].contains(source.connection.kind) else {
            grants[source.id] = nil
            return
        }
        grants[source.id] = source.revision
    }

    private func saveAfterRead(_ updated: [NASCatalogScope], source: NetworkLibrarySource,
                               validate: () throws -> Void) async throws {
        let encoded = try await Task.detached(priority:.utility) {
            String(decoding:try JSONEncoder().encode(updated), as:UTF8.self)
        }.value
        try Task.checkCancellation()
        try validate()
        try save(updated,for:source,encoded:encoded)
    }

    private func save(_ updated: [NASCatalogScope], for source: NetworkLibrarySource, encoded: String? = nil) throws {
        try checkWritable()
        guard let repository, network.sources.contains(source), source.enabled,
              updated.allSatisfy({ $0.sourceID == source.id && $0.revision == source.revision }) else {
            throw NetworkLibraryError.changedDuringOperation
        }
        let json = try encoded ?? String(decoding:JSONEncoder().encode(updated), as: UTF8.self)
        try repository.setSetting(key(source.id), json)
        publish(scopes.filter { $0.sourceID != source.id } + updated)
    }

    func forget(_ scope: NASCatalogScope?, source: NetworkLibrarySource) throws {
        guard !busy.contains(source.id) else { throw NASCatalogError.concurrent }
        if let scope {
            guard scopes.contains(scope), scope.sourceID == source.id else { throw NASCatalogError.concurrent }
            try save(scopes.filter { $0.sourceID == source.id && $0.id != scope.id },for:source)
            stale.remove(scope.id)
            automaticAttempts[scope.id] = nil
        } else {
            // An alert dismissal or stale selection must not erase every valid scope.
            guard unreadable.contains(source.id) else { throw NASCatalogError.concurrent }
            try save([],for:source)
            unreadable.remove(source.id)
        }
        grants[source.id] = nil
    }

    func configure(_ scope: NASCatalogScope, source: NetworkLibrarySource,
                   linked: Bool? = nil, automatic: Bool? = nil) throws {
        guard !busy.contains(source.id), scope.sourceID == source.id, scopes.contains(scope),
              !unreadable.contains(source.id) else { throw NASCatalogError.concurrent }
        var updated = scope
        if let linked {
            updated.linksPurchases = linked
            if !linked && scope.partial == true { updated.checksOnOpen = false }
        }
        if let automatic, !scope.singleWork { updated.checksOnOpen = automatic }
        try save(scopes.filter { $0.sourceID == source.id }.map { $0.id == scope.id ? updated : $0 }, for:source)
        if automatic != nil { automaticAttempts[scope.id] = nil }
    }

    /// Foreground only. Opt in separately for each collection. Never trigger a login,
    /// grant a write permission, or traverse a work that is already indexed.
    func checkOnOpen() async {
        for scope in scopes.filter(\.automatic) {
            if scope.partial == true && !scope.linked { continue }
            if Task.isCancelled { return }
            guard scopes.contains(scope), !busy.contains(scope.sourceID),
                  let source = network.sources.first(where:{ $0.id == scope.sourceID &&
                      $0.enabled && $0.revision == scope.revision }) else { continue }
            let attemptKey = scope.id
            if let last = automaticAttempts[attemptKey], Date().timeIntervalSince(last) < 900 { continue }
            automaticAttempts[attemptKey] = Date()
            do {
                try await scan(source:source,root:scope.root,singleWork:false,
                               mode:scope.partial == true && scope.linked ? .purchased : .additions)
            } catch {
                if Task.isCancelled { automaticAttempts[attemptKey] = nil; return }
                // Keep the previous snapshot. Manual checks bypass the interval.
            }
        }
    }

    private func report(_ id:UUID, _ directories:Int, _ files:Int) {
        progress[id] = "已读取 \(directories) 个目录 · \(files) 个条目"
    }

    func scan(source: NetworkLibrarySource, root: ResourcePath, singleWork: Bool,
              mode: NASScanMode = .full, linkPurchases: Bool? = nil,
              preview: NASFolderListing.DirectoryPreview? = nil) async throws {
        try checkWritable()
        guard source.enabled, network.sources.contains(source), !busy.contains(source.id),
              [.smb,.webDAV].contains(source.connection.kind) else { throw NASCatalogError.concurrent }
        guard !unreadable.contains(source.id) else { throw NASCatalogError.damaged }
        var saved = scopes.filter { $0.sourceID == source.id }
        let previous = saved.first { $0.root == root }
        guard saved.allSatisfy({ scope in
            scope.root == root ? scope.singleWork == singleWork :
            !scope.root.components.starts(with:root.components) && !root.components.starts(with:scope.root.components)
        }) else { throw NASCatalogError.overlap }
        guard mode == .full || !singleWork && (previous != nil || mode == .purchased || mode == .discover)
            else { throw NASCatalogError.concurrent }
        let linked = previous?.linked ?? linkPurchases ?? true
        let account = DLsiteAccount.shared
        let paidOnly = mode == .purchased
        let accountKey = paidOnly ? account.accountKey : nil
        let purchaseCodes = paidOnly ? Set(account.purchases.map(\.rjCode)) : []
        guard !paidOnly || (linked && accountKey != nil && !purchaseCodes.isEmpty)
            else { throw NASCatalogError.purchasesChanged }
        var filter: (@Sendable (String) -> Bool)?
        if paidOnly {
            filter = { name in
                let codes = FolderNameParser.literalCodes(in:name)
                guard codes.count == 1, let code = codes.first, code.hasPrefix("RJ") else { return false }
                return purchaseCodes.contains(code)
            }
        }
        let full = mode == .full || (mode == .discover && previous == nil)
        NetworkTiming.mark("scan \(mode) start")
        let retained = full ? [] : previous?.entries ?? []
        let priorScopes = saved
        let originalRepository = repository
        busy.insert(source.id)
        progress[source.id] = "正在连接并读取目录…"
        defer { busy.remove(source.id); progress[source.id] = nil }
        do {
            var adaptive = full && !singleWork && source.connection.kind == .smb
            if adaptive && !comparisonLimits.isEmpty { adaptive = comparisonLimits.removeFirst() != 3 }
            let metrics = NetworkTiming.enabled && full ? NASScanMetrics() : nil
            let readers = try await network.catalogReaders(for: source, parallel: !paidOnly && !singleWork,
                adaptive: adaptive, metrics: metrics)
            if metrics != nil { NetworkTiming.mark("directory readers \(readers.count)") }
            let adapter = readers[0]
            let result: NASFolderListing.Result
            let known = Set(retained.map(\.folder))
            if let filter {
                result = try await NASFolderListing.matchFolders(adapter:adapter,root:root,
                    preview:preview,indexedFolders:known,matching:filter)
            } else {
                var deferWork: (@Sendable (String) -> Bool)?
                if mode == .additions || mode == .discover {
                    deferWork = { name in
                        let codes = FolderNameParser.literalCodes(in:name)
                        return codes.count == 1 && codes.first?.hasPrefix("RJ") == true
                    }
                }
                result = try await NASFolderListing.scan(adapter:adapter,root:root,singleWork:singleWork,
                    supported:NetworkLibraryService.supportedAudio,indexedFolders:known,
                    deferTopLevel:deferWork,companions:Array(readers.dropFirst()),
                    budget:.shared,metrics:metrics,progress:{ [weak self] directories,files in
                        await self?.report(source.id,directories,files)
                    })
            }
            try Task.checkCancellation()
            guard network.sources.contains(source), repository === originalRepository,
                  saved == scopes.filter({ $0.sourceID == source.id }) else { throw NetworkLibraryError.changedDuringOperation }
            if paidOnly && (account.accountKey != accountKey || Set(account.purchases.map(\.rjCode)) != purchaseCodes) {
                throw NASCatalogError.purchasesChanged
            }
            NetworkTiming.mark("scan \(mode) read dirs \(result.directoriesRead) works \(result.folders.count)")
            var old: [ResourcePath:String] = [:]
            for row in previous?.entries ?? [] { old[row.folder] = row.id }
            var reserved = Set(saved.flatMap { $0.entries.map(\.id) })
            let entries = result.folders.map { folder -> NASIndexedWork in
                let name = folder.folder.components.last ?? source.connection.endpoint.lastPathComponent
                // Opaque identity is stable across app renames. If another work takes
                // the vacated path later, it must not inherit the previous identity.
                let base = source.id.uuidString + "/" + source.revision.uuidString + "/" + folder.folder.string
                let id = old[folder.folder] ?? (reserved.contains(base) ? UUID().uuidString : base)
                reserved.insert(id)
                return NASIndexedWork(id:id,sourceID:source.id,revision:source.revision,folder:folder.folder,
                    title:name.isEmpty ? source.name : name,rjCode:FolderNameParser.rjCode(from:name),
                    paths:folder.audio,coverPath:folder.cover,unsupportedCount:folder.unsupportedCount,
                    folderRevision:folder.revision,
                    trackCheck:paidOnly || folder.deferred == true ? .pending : (folder.audio.isEmpty ? .empty : nil),
                    otherFiles:folder.otherFiles, attachmentRevisions:folder.attachmentRevisions)
            }
            let now = Date()
            var updated = NASCatalogScope(root:root,singleWork:singleWork,sourceID:source.id,revision:source.revision,
                updated:full ? now : (previous?.updated ?? now),unsupported:(full ? 0 : previous?.unsupported ?? 0) + result.unsupportedCount,
                emptyFiles:(full ? 0 : previous?.emptyFiles ?? 0) + result.skippedEmpty,entries:retained + entries)
            updated.linksPurchases = linked
            updated.checksOnOpen = previous?.checksOnOpen
            updated.checkedAt = full ? nil : now
            updated.addedCount = full ? nil : entries.count
            updated.lastPaidOnly = paidOnly
            updated.partial = paidOnly && (previous == nil || previous?.partial == true)
            updated.needsVerification = !full && (result.missingKnownFolders || previous?.needsVerification == true)
            saved.removeAll { $0.root == root }; saved.append(updated)
            try Task.checkCancellation()
            try await saveAfterRead(saved,source:source) {
                guard repository === originalRepository, priorScopes == scopes.filter({ $0.sourceID == source.id }) else {
                    throw NetworkLibraryError.changedDuringOperation
                }
                if paidOnly && (account.accountKey != accountKey || Set(account.purchases.map(\.rjCode)) != purchaseCodes) {
                    throw NASCatalogError.purchasesChanged
                }
            }
            if let metrics {
                for line in metrics.summary() { NetworkTiming.mark("directory " + line) }
            }
            NetworkTiming.mark("scan \(mode) saved works \(updated.entries.count) audio \(updated.entries.reduce(0) { $0 + $1.paths.count }) other \(updated.entries.reduce(0) { $0 + ($1.otherFiles?.count ?? 0) })")
            if full { stale.remove(updated.id) }
            // Initial discovery can defer opening RJ folders. It is a new
            // index but not evidence that any files disappeared.
            if mode == .full {
                await updateStore?.recordNASChanges(source: source, scope: updated, listings: result.folders)
            }
            // A successful manual check need not run again when returning to the tab.
            if updated.automatic { automaticAttempts[updated.id] = now }
        } catch {
            if !Task.isCancelled, !(error is CancellationError), let previous, network.sources.contains(source) {
                stale.insert(previous.id); works = scopes.flatMap(\.entries)
            }
            throw error
        }
    }

    /// Verify just the selected directory. Never publish a partial traversal, an
    /// obsolete source, or a result that completed after the user left the detail.
    func verifyTracks(_ work:NASIndexedWork) async throws {
        try checkWritable()
        guard let source = source(for:work), byID[work.id] == work, work.trackCheck != nil,
              !busy.contains(source.id), !unreadable.contains(source.id),
              let scope = scopes.first(where: { $0.sourceID == source.id && $0.entries.contains(work) }),
              work.validContents(in:scope) else { throw NASCatalogError.concurrent }
        let originalRepository = repository
        let account = DLsiteAccount.shared.accountKey
        busy.insert(source.id)
        defer { busy.remove(source.id) }
        try Task.checkCancellation()
        let adapter = try await network.catalogAdapter(for:source)
        let result = try await NASFolderListing.scan(adapter:adapter,root:work.folder,singleWork:true,
            supported:NetworkLibraryService.supportedAudio)
        try Task.checkCancellation()
        guard repository === originalRepository, network.sources.contains(source), scopes.contains(scope),
              byID[work.id] == work, !unreadable.contains(source.id),
              account == DLsiteAccount.shared.accountKey else { throw NetworkLibraryError.changedDuringOperation }
        let loaded = result.folders.first
        guard result.folders.count <= 1, loaded == nil || loaded?.folder == work.folder else {
            throw NASCatalogError.damaged
        }
        let verified = NASIndexedWork(id:work.id,sourceID:work.sourceID,revision:work.revision,
            folder:work.folder,title:work.title,rjCode:work.rjCode,paths:loaded?.audio ?? [],
            coverPath:loaded?.cover,unsupportedCount:result.unsupportedCount,folderRevision:work.folderRevision,
            trackCheck:loaded?.audio.isEmpty != false ? .empty : nil, otherFiles:loaded?.otherFiles ?? [], attachmentRevisions:loaded?.attachmentRevisions)
        var updated = scope
        guard let position = updated.entries.firstIndex(of:work) else { throw NASCatalogError.concurrent }
        updated.entries[position] = verified
        try Task.checkCancellation()
        try await saveAfterRead(scopes.filter { $0.sourceID == source.id }.map { $0.id == scope.id ? updated : $0 },source:source) {
            guard repository === originalRepository, scopes.contains(scope), byID[work.id] == work,
                  account == DLsiteAccount.shared.accountKey else { throw NetworkLibraryError.changedDuringOperation }
        }
    }

    /// Explicit detail/import only. Discovery never reads audio or image data.
    func coverData(for work: NASIndexedWork) async throws -> Data? {
        guard let path = work.coverPath, let source = source(for:work),
              works.contains(work), path.components.starts(with:work.folder.components) else { return nil }
        let adapter = try await network.catalogAdapter(for:source)
        let info = try await adapter.metadata(at:path)
        guard !info.isDirectory, let n = info.size, n > 0, n <= 8 * 1024 * 1024 else { return nil }
        var data = Data()
        while data.count < n {
            try Task.checkCancellation()
            guard network.sources.contains(source) else { throw NetworkLibraryError.changedDuringOperation }
            let range = try ByteRange(offset:Int64(data.count),length:min(ByteRange.maximumLength,Int(n)-data.count))
            let chunk = try await adapter.read(at:path, range:range, expectedRevision:info.revision)
            guard chunk.offset == range.offset, chunk.data.count == range.length else { throw ResourceAccessError.resourceChanged }
            data.append(chunk.data)
        }
        guard network.sources.contains(source), works.contains(work) else { throw NetworkLibraryError.changedDuringOperation }
        return data
    }

    /// Never rename selected roots, parent groups, already imported folders, or
    /// folders that changed since enumeration. Do not retry an ambiguous write.
    func rename(_ work: NASIndexedWork, to name: String) async throws {
        try checkWritable()
        guard work.hasTracks, let source = source(for:work), canManage(source), !busy.contains(source.id),
              let scope = scopes.first(where:{ $0.entries.contains(work) }),
              work.folder != scope.root, !isStale(scope),
              !scope.entries.contains(where:{ $0.id != work.id && $0.folder.components.starts(with:work.folder.components) })
        else { throw NASCatalogError.concurrent }
        let pattern = #"(?i)(?<![a-z0-9])RJ\s*[0-9]{6,8}(?![0-9])"#
        func code(in value:String) -> String? {
            value.range(of:pattern,options:.regularExpression).map { String(value[$0]) }
        }
        guard code(in:name) == code(in:work.folder.components.last ?? ""),
              FolderNameParser.rjCode(from:name) == work.rjCode else { throw NASCatalogError.invalidName }
        let target = try work.folder.siblingDirectory(named:name)
        let parent = try ResourcePath(work.folder.components.dropLast().joined(separator:"/"))
        busy.insert(source.id)
        defer { busy.remove(source.id) }
        let adapter = try await network.catalogAdapter(for:source)
        guard let writer = adapter as? any NASFolderRenaming else { throw NASCatalogError.invalidName }
        let peers = try await adapter.listChildren(at:parent)
        guard let before = peers.first(where:{$0.path == work.folder}), before.metadata.isDirectory,
              work.folderRevision?.match(before.metadata.revision) != .different,
              !peers.contains(where:{ $0.path.string.caseInsensitiveCompare(target.string) == .orderedSame }) else {
            throw NASCatalogError.conflict
        }
        try Task.checkCancellation()
        guard canManage(source), scopes.contains(scope) else { throw NASCatalogError.concurrent }
        try network.beginFolderRename(source,folder:work.folder,destination:target)
        defer { network.endFolderRename(source.id) }
        do {
            try await writer.renameDirectory(work.folder,to:name,expected:before.metadata.revision)
            let after = try await adapter.listChildren(at:parent)
            guard let replacement = after.first(where:{ $0.path == target && $0.metadata.isDirectory }),
                  !after.contains(where:{ $0.path == work.folder }) else { throw NASCatalogError.uncertain }
            func relocated(_ path: ResourcePath) throws -> ResourcePath {
                try ResourcePath((target.components + path.components.dropFirst(work.folder.components.count)).joined(separator:"/"))
            }
            let renamed = NASIndexedWork(id:work.id,sourceID:source.id,revision:source.revision,folder:target,
                title:name,rjCode:work.rjCode,paths:try work.paths.map(relocated),coverPath:try work.coverPath.map(relocated),
                unsupportedCount:work.unsupportedCount,folderRevision:replacement.metadata.revision,otherFiles:work.otherFiles,attachmentRevisions:work.attachmentRevisions)
            var updated = scope
            updated.entries = scope.entries.map { $0.id == work.id ? renamed : $0 }
            try save(scopes.filter { $0.sourceID == source.id }.map { $0.id == scope.id ? updated : $0 },for:source)
        } catch {
            stale.insert(scope.id); grants[source.id] = nil
            works = scopes.flatMap(\.entries)
            throw NASCatalogError.uncertain
        }
    }
}
