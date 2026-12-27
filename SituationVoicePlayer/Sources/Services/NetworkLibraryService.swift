import Foundation
import Combine
import ResourceAccessCore
import ResourceAccessHTTP
import ResourceAccessSMB
import ResourceAccessAMSMB2

struct NetworkTrackResource: Codable, Equatable, Sendable {
    let sourceID: UUID
    let path: ResourcePath
    let expectedRevision: ResourceRevision?
    let byteCount: Int64?
    // Local content evidence is distinct from the remote revision. Older
    // networkTrack records decode without it. Rebinds start with no evidence.
    var verifiedSHA256: String? = nil

    func sameBinding(as other: Self) -> Bool {
        sourceID == other.sourceID && path == other.path && expectedRevision == other.expectedRevision
            && byteCount == other.byteCount
    }
}

struct NetworkLibrarySource: Codable, Equatable, Identifiable, Sendable {
    var id: UUID { connection.id }
    var librarySourceID: Int64
    var name: String
    var connection: SourceConnection
    var directHTTPPath: ResourcePath?
    var enabled: Bool
    var requiresSMBEncryption: Bool
    var revision: UUID
    var address: String { directHTTPPath?.url(relativeTo: connection.endpoint).absoluteString ?? connection.endpoint.absoluteString }
}

enum NetworkLibraryKind: String, CaseIterable, Identifiable {
    case smb = "SMB", http = "HTTP / HTTPS", webDAV = "WebDAV"
    var id: String { rawValue }
    var kind: SourceKind { switch self { case .smb: return .smb; case .http: return .http; case .webDAV: return .webDAV } }
    var sourceType: SourceType { switch self { case .smb: return .smb; case .http: return .http; case .webDAV: return .webdav } }
    var placeholder: String {
        switch self {
        case .smb: return InterfaceLocalization.text("smb://服务器/共享名/目录")
        case .http: return InterfaceLocalization.text("https://服务器/音频.mp3")
        case .webDAV: return InterfaceLocalization.text("https://服务器/选定目录/")
        }
    }
    init(_ kind: SourceKind) { self = kind == .smb ? .smb : kind == .webDAV ? .webDAV : .http }
}

enum NetworkLibraryError: LocalizedError {
    case unavailable, blankName, duplicateSelection, changedDuringOperation, emptySelection, rebindNeedsConfirmation, backupInProgress, unreadableRegistry
    var errorDescription: String? {
        switch self {
        case .unavailable: return InterfaceLocalization.text("网络来源已停用或暂不可用，请在设置中检查连接。")
        case .blankName: return InterfaceLocalization.text("请输入名称。")
        case .duplicateSelection: return InterfaceLocalization.text("所选文件中有已经导入的音轨，请保留原作品，或取消选择这些文件。")
        case .changedDuringOperation: return InterfaceLocalization.text("操作期间来源已改变，请重新连接后再试。")
        case .emptySelection: return InterfaceLocalization.text("请选择可播放的音频，单次最多 500 轨。其他格式可在作品文件中浏览。")
        case .rebindNeedsConfirmation: return InterfaceLocalization.text("请先确认新位置包含同一批原文件，再重新绑定。")
        case .backupInProgress: return InterfaceLocalization.text("正在备份或准备恢复，请完成后再修改网络来源或导入作品。")
        case .unreadableRegistry: return InterfaceLocalization.text("网络来源配置无法读取。为保护现有资料，暂不覆盖配置；本地媒体库仍可使用。")
        }
    }
}

/// Sources are connection records, not a third library. Only explicit selection
/// imports catalogue rows; reconnecting or listing never imports or deletes works.
@MainActor
final class NetworkLibraryService: ObservableObject {
    static let shared = NetworkLibraryService()
    @Published private(set) var sources: [NetworkLibrarySource] = []
    @Published private(set) var configurationIssues: [String] = []
    private var repository: LibraryRepository?
    private var unreadableSourceRecords: [Any] = []
    private var registryIsUnreadable = false
    private var pendingSourceEdits: [UUID: Int] = [:]
    private var renamingSource: UUID?
    private let credentials = NetworkLibraryCredentials()
    private let sourcesKey = "networkLibrary.sources.v1"
    static let supportedAudio: Set<String> = [
        "mp3", "m4a", "m4b", "aac", "wav", "wave", "aif", "aiff", "flac", "caf"
    ]

    func attach(repository: LibraryRepository) throws {
        self.repository = repository
        var restored: [NetworkLibrarySource] = [], issues: [String] = [], unreadable: [Any] = []
        registryIsUnreadable = false
        do {
            if let json = try repository.setting(sourcesKey) {
                guard let records = try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [Any] else {
                    throw NetworkLibraryError.unreadableRegistry
                }
                var seen = Set<UUID>()
                for record in records {
                    do {
                        guard record is [String: Any] else { throw NetworkLibraryError.unreadableRegistry }
                        let data = try JSONSerialization.data(withJSONObject: record)
                        let source = try JSONDecoder().decode(NetworkLibrarySource.self, from: data)
                        guard [.smb, .http, .webDAV].contains(source.connection.kind),
                              source.librarySourceID > 0, seen.insert(source.id).inserted else {
                            throw NetworkLibraryError.unreadableRegistry
                        }
                        restored.append(source)
                    } catch {
                        unreadable.append(record)
                        issues.append((record as? [String: Any])?["name"] as? String ?? InterfaceLocalization.text("未命名来源"))
                    }
                }
            }
        } catch {
            registryIsUnreadable = true
            issues = [InterfaceLocalization.text("网络来源配置")]
        }
        sources = restored; configurationIssues = issues; unreadableSourceRecords = unreadable
        NASCatalog.shared.attach(repository:repository, sources:restored)
    }

    func resource(for trackID: Int64) throws -> NetworkTrackResource? {
        guard let repository else { throw NetworkLibraryError.unavailable }
        guard try repository.track(id: trackID) != nil,
              let json = try repository.setting("networkTrack.\(trackID)") else { return nil }
        return try JSONDecoder().decode(NetworkTrackResource.self, from: Data(json.utf8))
    }

    func adapter(for sourceID: UUID) async throws -> any ResourceAdapter {
        guard let source = sources.first(where: { $0.id == sourceID && $0.enabled }) else {
            throw NetworkLibraryError.unavailable
        }
        return try await catalogAdapter(for:source)
    }

    /// Hold only the credentials belonging to this exact configuration for the
    /// current scan. A rebind must never send the new password to the old server.
    func catalogAdapter(for source: NetworkLibrarySource) async throws -> any ResourceAdapter {
        try await catalogReaders(for: source, parallel: false)[0]
    }

    /// Each SMB transport lazily connects only when a worker actually gets a
    /// directory. All workers use one credential snapshot, never a new login.
    func catalogReaders(for source: NetworkLibrarySource, parallel: Bool, adaptive: Bool = false,
                        metrics: NASScanMetrics? = nil) async throws -> [any ResourceAdapter] {
        let locked = try await credentialSnapshot(for: source)
        let count = parallel && source.connection.kind == .smb
            ? (adaptive ? NASFolderListing.maximumSMBReaders : 3) : 1
        return try (0..<count).map { _ in try makeAdapter(source, credentials: locked, metrics: metrics) }
    }

    private func credentialSnapshot(for source: NetworkLibrarySource) async throws -> InMemoryCredentialStore {
        guard sources.contains(source), source.enabled else { throw NetworkLibraryError.changedDuringOperation }
        let locked = InMemoryCredentialStore()
        if let ref = source.connection.credentialReference {
            let provider = credentials
            let resolved = try await Task.detached(priority:.userInitiated) { try provider.read(ref) }.value
            try Task.checkCancellation()
            guard let credential = resolved else { throw ResourceAccessError.authorizationRequired }
            await locked.set(credential,for:ref)
        }
        guard sources.contains(source) else { throw NetworkLibraryError.changedDuringOperation }
        return locked
    }

    /// Playback owns its socket. Indexing, imports, attachment reads and writes retain their normal timeouts.
    func playbackAdapter(for source: NetworkLibrarySource) async throws -> any ResourceAdapter {
        let locked = try await credentialSnapshot(for: source)
        return try makeAdapter(source, credentials: locked, playback: true)
    }

    func storedCredential(for source: NetworkLibrarySource) throws -> ResourceCredential? {
        try source.connection.credentialReference.flatMap { try credentials.read($0) }
    }

    /// Rebinding keeps the database source/work/track IDs and checks only already
    /// imported locators, never the entire remote directory tree.
    func save(existing: NetworkLibrarySource?, name: String, kind: NetworkLibraryKind,
              address: String, username: String, password: String, domain: String,
              allowsHTTP: Bool, requiresEncryption: Bool, confirmRebind: Bool = false) async throws {
        try requireWritable()
        guard let repository else { throw NetworkLibraryError.unavailable }
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { throw NetworkLibraryError.blankName }
        let id = existing?.id ?? UUID()
        try startEditing(id)
        defer { finishEditing(id) }
        let user = username.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !user.isEmpty || password.isEmpty else { throw ResourceAccessError.authorizationRequired }
        guard let url = URL(string: address.trimmingCharacters(in: .whitespacesAndNewlines)),
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil else {
            throw ResourceAccessError.invalidConfiguration("Address")
        }
        let root: URL
        let directPath: ResourcePath?
        if kind == .http {
            guard !url.hasDirectoryPath, !url.lastPathComponent.isEmpty, url.path != "/",
                  Self.supportedAudio.contains(url.pathExtension.lowercased()) else {
                throw ResourceAccessError.invalidConfiguration("Expected direct audio URL")
            }
            directPath = try ResourcePath("").appending(url.lastPathComponent)
            root = url.deletingLastPathComponent()
        } else { root = url; directPath = nil }
        let reference = user.isEmpty ? nil : CredentialReference("network-source-" + id.uuidString)
        let credential: ResourceCredential? = user.isEmpty ? nil : .usernamePassword(username: user, password: password,
            domain: kind == .smb && !domain.isEmpty ? domain : nil)
        let connection = try SourceConnection(id: id, kind: kind.kind, endpoint: root,
            credentialReference: reference, allowsInsecureHTTP: allowsHTTP)
        let source = NetworkLibrarySource(librarySourceID: existing?.librarySourceID ?? 0, name: name,
            connection: connection, directHTTPPath: directPath, enabled: true,
            requiresSMBEncryption: kind == .smb && requiresEncryption, revision: UUID())
        let locationChanged = existing.map { $0.connection.endpoint != root || $0.connection.kind != connection.kind
            || $0.directHTTPPath != directPath } ?? false
        if locationChanged && !confirmRebind { throw NetworkLibraryError.rebindNeedsConfirmation }
        let temporary = InMemoryCredentialStore()
        if let reference { await temporary.set(credential, for: reference) }
        let adapter = try makeAdapter(source, credentials: temporary)
        if let directPath { _ = try await adapter.metadata(at: directPath) }
        else { _ = try await adapter.listChildren(at: .root) }
        var updatedResources: [Int64: NetworkTrackResource] = [:]
        if locationChanged, let existing {
            let oldTracks = try repository.works(sourceID: existing.librarySourceID).flatMap { try repository.tracks(workID: $0.id) }
            if kind == .http && oldTracks.count > 1 {
                throw ResourceAccessError.invalidConfiguration("Multiple tracks cannot bind to a single HTTP file")
            }
            for work in try repository.works(sourceID: existing.librarySourceID) {
                for track in try repository.tracks(workID: work.id) {
                    guard let old = try resource(for: track.id), old.sourceID == id else { continue }
                    // An HTTP source owns a single explicitly supplied file.
                    let path = kind == .http ? (directPath ?? old.path) : old.path
                    let metadata = try await adapter.metadata(at: path)
                    guard !metadata.isDirectory,
                          old.expectedRevision?.contentMatchAcrossLocations(metadata.revision) != .different else {
                        throw ResourceAccessError.resourceChanged
                    }
                    updatedResources[track.id] = NetworkTrackResource(sourceID: id, path: path,
                        expectedRevision: metadata.revision, byteCount: metadata.size)
                }
            }
        }
        try Task.checkCancellation()
        try requireWritable()
        if let existing, sources.first(where: { $0.id == id }) != existing {
            throw NetworkLibraryError.changedDuringOperation
        }
        let oldReference = existing?.connection.credentialReference
        let oldCredential = try oldReference.flatMap { try credentials.read($0) }
        if let reference { try credentials.set(credential, for: reference) }
        do {
            var all = sources
            var saved = source
            // Rechecking an unchanged connection must not invalidate every persisted
            // directory or a live player. Account, path and transport changes still do.
            if let existing, existing.enabled, !locationChanged,
               existing.connection == source.connection,
               existing.requiresSMBEncryption == source.requiresSMBEncryption,
               Self.sameCredential(oldCredential,credential) {
                saved.revision = existing.revision
            }
            try repository.networkTransaction {
                saved.librarySourceID = try repository.saveSource(LibrarySource(id: source.librarySourceID,
                    name: name, type: kind.sourceType, rootPath: nil, enabled: true))
                all.removeAll { $0.id == id }; all.append(saved)
                try repository.setSetting(sourcesKey, encodedSources(all))
                for (trackID, resource) in updatedResources {
                    try repository.setSetting("networkTrack.\(trackID)", Self.json(resource))
                }
            }
            sources = all
            NASCatalog.shared.attach(repository:repository, sources:all)
            if let oldReference, oldReference != reference { try? credentials.set(nil, for: oldReference) }
        } catch {
            if let reference { try? credentials.set(oldCredential, for: reference) }
            throw error
        }
    }

    private static func sameCredential(_ lhs:ResourceCredential?, _ rhs:ResourceCredential?) -> Bool {
        switch (lhs,rhs) {
        case (nil,nil): return true
        case let (.usernamePassword(a,b,c)?,.usernamePassword(x,y,z)?):
            return a.utf8.elementsEqual(x.utf8) && b.utf8.elementsEqual(y.utf8)
                && (c ?? "").utf8.elementsEqual((z ?? "").utf8)
        default: return false
        }
    }

    func deactivate(_ source: NetworkLibrarySource) throws {
        try startEditing(source.id)
        defer { finishEditing(source.id) }
        try requireWritable()
        guard let repository, let index = sources.firstIndex(where: { $0.id == source.id }) else {
            throw NetworkLibraryError.unavailable
        }
        var all = sources
        all[index].enabled = false; all[index].revision = UUID()
        try repository.networkTransaction {
            _ = try repository.saveSource(LibrarySource(id: source.librarySourceID, name: source.name,
                type: NetworkLibraryKind(source.connection.kind).sourceType, rootPath: nil, enabled: false))
            try repository.setSetting(sourcesKey, encodedSources(all))
        }
        sources = all
        NASCatalog.shared.attach(repository:repository, sources:all)
        if let reference = source.connection.credentialReference { try credentials.set(nil, for: reference) }
    }

    func importSelection(source: NetworkLibrarySource, paths: [ResourcePath], title: String,
                         library: MediaLibraryKind, creatorID: Int64?, coverAssetPath: String?,
                         indexedFolder: NASIndexedWork? = nil, manualFolder:Bool = false, mainVersion: String? = nil,
                         commit: ((LibraryRepository, Int64) throws -> Void)? = nil) async throws -> Int64 {
        try startEditing(source.id)
        defer { finishEditing(source.id) }
        try requireWritable()
        guard let repository, sources.contains(source), source.enabled else { throw NetworkLibraryError.unavailable }
        if let folder = indexedFolder {
            guard folder.revision == source.revision, folder.sourceID == source.id,
                  NASFolderListing.isBrowsable(folder.folder), folder.canImport, folder.paths == paths,
                  paths.allSatisfy({ $0.components.starts(with:folder.folder.components) }),
                  manualFolder || (NASCatalog.shared.source(for:folder) == source && NASCatalog.shared.works.contains(folder)) else { throw NetworkLibraryError.changedDuringOperation }
        }
        guard (!paths.isEmpty || indexedFolder != nil), paths.count <= 500, Set(paths).count == paths.count,
              paths.allSatisfy({ Self.supportedAudio.contains(($0.string as NSString).pathExtension.lowercased()) }) else {
            throw NetworkLibraryError.emptySelection
        }
        try rejectDuplicatePaths(paths, source: source, repository: repository)
        let adapter = try await catalogAdapter(for:source)
        let inventory = try await NASImportInventory.metadata(paths,using:adapter)
        if paths.isEmpty, let folder = indexedFolder {
            // Confirm that a file-only location still exists before committing the reference.
            guard let first = folder.otherFiles?.first else { throw NetworkLibraryError.emptySelection }
            let path = try ResourcePath((folder.folder.components + first.components).joined(separator:"/"))
            let check = try await adapter.metadata(at:path)
            guard !check.isDirectory else { throw NetworkLibraryError.emptySelection }
        }
        var candidates: [NetworkImportTrack] = []
        for path in paths {
            guard let metadata = inventory[path] else { throw ResourceAccessError.notFound }
            guard !metadata.isDirectory else { throw NetworkLibraryError.emptySelection }
            let resource = NetworkTrackResource(sourceID: source.id, path: path,
                expectedRevision: metadata.revision, byteCount: metadata.size)
            candidates.append(NetworkImportTrack(name: path.components.last ?? "", relativePath: path.string,
                fileType: (path.string as NSString).pathExtension.lowercased(), byteCount: metadata.size,
                modifiedAt: metadata.revision.modifiedAt, resourceJSON: try Self.json(resource)))
        }
        try Task.checkCancellation()
        try requireWritable()
        guard sources.contains(source) else { throw NetworkLibraryError.changedDuringOperation }
        // A second import may have committed while this import awaited metadata.
        try rejectDuplicatePaths(paths, source: source, repository: repository)
        let reference = try indexedFolder.map { folder in
            try Self.json(NASWorkReference(sourceID:source.id,root:folder.folder))
        }
        if let folder = indexedFolder {
            for work in try repository.works(sourceID:source.librarySourceID) {
                if let old = try fileReference(work), old.sourceID == source.id, old.root == folder.folder {
                    throw NetworkLibraryError.duplicateSelection
                }
            }
        }
        return try repository.networkTransaction {
            let id = try repository.importNetworkWork(sourceID: source.librarySourceID, title: title, library: library,
                creatorID: library == .personal ? creatorID : nil, coverAssetPath: coverAssetPath, tracks: candidates, folderReferenceJSON:reference)
            if !paths.isEmpty && [.smb,.webDAV].contains(source.connection.kind) {
                let root = NASVersionSelection.root(paths, folder:indexedFolder)
                try repository.prepareCatalogTracks(workID:id,folder:root)
                try repository.groupByDirectories(workID: id, main: mainVersion, includeAttachments: false)
            }
            if let files = indexedFolder?.otherFiles {
                try repository.addNetworkAttachments(workID: id, files: NASWorkReference.attachments(files))
                if let revisions = indexedFolder?.attachmentRevisions, files.count == revisions.count,
                   let work = try repository.work(id: id), let folder = indexedFolder {
                    try NASAcceptedFiles(source: source, root: folder.folder, files:
                        Dictionary(zip(files.map(\.string), revisions), uniquingKeysWith: { a, _ in a }))
                        .save(for: work, in: repository)
                }
            }
            try commit?(repository, id)
            return id
        }
    }

    func fileReference(_ work:WorkRecord) throws -> NASWorkReference? {
        guard let repository, work.folderPath.hasPrefix("network-work:"),
              let row = try repository.setting("networkFiles." + work.folderPath) else { return nil }
        let reference = try JSONDecoder().decode(NASWorkReference.self,from:Data(row.utf8))
        guard NASFolderListing.isBrowsable(reference.root) else { throw NetworkLibraryError.unavailable }
        return reference
    }

    static func message(for error: Error) -> String {
        if let own = error as? NetworkLibraryError { return own.localizedDescription }
        guard let error = error as? ResourceAccessError else {
            if error is CancellationError { return InterfaceLocalization.text("操作已取消。") }
            return InterfaceLocalization.text("暂时无法完成操作，请检查网络与来源设置后重试。")
        }
        let message: String
        switch error {
        case .authorizationRequired: message = "连接需要授权，请检查用户名和密码。"
        case .permissionDenied: message = "此账号没有读取所选目录或文件的权限。"
        case .notFound: message = "找不到所选目录或文件，请检查地址或重新绑定来源。"
        case .temporarilyUnavailable: message = "来源暂时离线，请确认设备和网络连接后重试。"
        case .timedOut: message = "连接超时，请检查网络后重试。"
        case .cancelled: message = "操作已取消。"
        case .resourceChanged: message = "新位置的文件与原记录不一致，未重新绑定，请确认选择的是原文件。"
        case .invalidConfiguration, .invalidPath: message = "地址格式不正确。请填写无账号、查询参数的目录地址；HTTP 请填写可播放音频的文件地址。"
        case .unsupported: message = "服务器暂不支持所需读取方式，请检查协议、文件格式或服务器设置。"
        case .invalidResponse: message = "服务器返回的文件资料不符合预期，请稍后重试。"
        case .limitExceeded: message = "所选目录或文件超出本次读取上限，请选择更小的目录。"
        }
        return InterfaceLocalization.key(message)
    }

    private func makeAdapter(_ source: NetworkLibrarySource, credentials: any CredentialProvider,
                             metrics: NASScanMetrics? = nil, playback: Bool = false) throws -> any ResourceAdapter {
        if source.connection.kind == .smb {
            return try SMBResourceAdapter(connection: source.connection, credentialProvider: credentials,
                transport: AMSMB2Transport(operationTimeout: 25, connectedReadTimeout: playback ? 4 : nil),
                requiresEncryption: source.requiresSMBEncryption,
                metrics: metrics)
        }
        return try HTTPResourceAdapter(connection: source.connection, credentials: credentials, timeout: 25,
            maximumListingBytes:16 * 1024 * 1024, maximumEntries:20_000)
    }

    private static func json<T: Encodable>(_ value: T) throws -> String {
        String(decoding: try JSONEncoder().encode(value), as: UTF8.self)
    }

    private func encodedSources(_ sources: [NetworkLibrarySource]) throws -> String {
        guard let valid = try JSONSerialization.jsonObject(with: JSONEncoder().encode(sources)) as? [Any] else {
            throw NetworkLibraryError.unreadableRegistry
        }
        return String(decoding: try JSONSerialization.data(withJSONObject: valid + unreadableSourceRecords), as: UTF8.self)
    }

    private func rejectDuplicatePaths(_ paths: [ResourcePath], source: NetworkLibrarySource,
                                      repository: LibraryRepository) throws {
        let selected = Set(paths)
        for work in try repository.works(sourceID: source.librarySourceID) {
            for track in try repository.tracks(workID: work.id) {
                if let locator = try resource(for: track.id), selected.contains(locator.path) {
                    throw NetworkLibraryError.duplicateSelection
                }
            }
        }
    }

    private func startEditing(_ id: UUID) throws {
        guard renamingSource == nil else { throw NetworkLibraryError.changedDuringOperation }
        pendingSourceEdits[id, default:0] += 1
    }

    private func finishEditing(_ id: UUID) {
        if let count = pendingSourceEdits[id], count > 1 { pendingSourceEdits[id] = count - 1 }
        else { pendingSourceEdits.removeValue(forKey:id) }
    }

    /// An explicit rename must never invalidate an imported track, including when
    /// another configured source points at a parent or child on the same server.
    func beginFolderRename(_ source: NetworkLibrarySource, folder: ResourcePath, destination: ResourcePath) throws {
        try requireWritable()
        guard renamingSource == nil, pendingSourceEdits.isEmpty, source.enabled, sources.contains(source),
              let repository else { throw NetworkLibraryError.changedDuringOperation }
        let protected = [folder,destination].map { $0.url(relativeTo:source.connection.endpoint).pathComponents.map { $0.lowercased() } }
        func overlaps(_ url: URL) -> Bool {
            let components = url.pathComponents.map { $0.lowercased() }
            return protected.contains { components.starts(with:$0) }
        }
        for saved in sources where saved.connection.endpoint.host?.lowercased() == source.connection.endpoint.host?.lowercased() {
            let base = saved.connection.endpoint
            guard saved.id == source.id || !overlaps(base) else {
                throw NASCatalogError.referenced
            }
            for work in try repository.works(sourceID:saved.librarySourceID) {
                if let reference = try fileReference(work),
                   overlaps(reference.root.url(relativeTo:base)) { throw NASCatalogError.referenced }
                for track in try repository.tracks(workID:work.id) {
                    guard let locator = try resource(for:track.id), locator.sourceID == saved.id else {
                        throw NASCatalogError.referenced
                    }
                    if overlaps(locator.path.url(relativeTo:base)) {
                        throw NASCatalogError.referenced
                    }
                }
            }
        }
        renamingSource = source.id
    }

    func endFolderRename(_ id: UUID) {
        if renamingSource == id { renamingSource = nil }
    }

    private func requireWritable() throws {
        guard !registryIsUnreadable else { throw NetworkLibraryError.unreadableRegistry }
        guard !LibraryBackupCoordinator.shared.playbackLocked,
              !LibraryBackupCoordinator.shared.isBusy && !LibraryBackupCoordinator.shared.restoreReady else {
            throw NetworkLibraryError.backupInProgress
        }
    }
}

/// A review is tied to one failed playback generation and the exact device
/// binding shown to the user. Reconnecting without approval never rewrites it.
struct NetworkTrackReview: Identifiable {
    let id: UUID
    let item: PlaybackQueueItem
    let source: NetworkLibrarySource
    let previous: NetworkTrackResource
    let previousJSON: String
    let metadata: ResourceMetadata

    var summary: String {
        func bytes(_ size: Int64?) -> String {
            size.map { ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) } ?? "—"
        }
        var lines = [source.name, previous.path.components.last ?? previous.path.string]
        if let old = previous.byteCount, let new = metadata.size, old != new {
            lines.append("\(old) B → \(new) B")
        } else if let size = previous.byteCount, size == metadata.size {
            lines.append("大小相同（\(bytes(size))），仍需核对内容。")
        } else {
            lines.append("\(bytes(previous.byteCount)) → \(bytes(metadata.size))")
        }
        if let old = previous.expectedRevision?.modifiedAt, let new = metadata.revision.modifiedAt, old != new {
            let format = DateFormatter()
            format.locale = Locale(identifier: "en_US_POSIX")
            format.dateFormat = "yyyy-MM-dd HH:mm:ss.SSS Z"
            let dates = [old, new].map { format.string(from: $0) }
            lines.append(dates[0] == dates[1] ? "修改时间相差不足 1 毫秒。" :
                "修改时间（原记录 → 当前文件）\n\(dates[0])\n→ \(dates[1])")
        }
        lines.append(previous.path.string)
        return lines.joined(separator: "\n")
    }
}

extension NetworkLibraryService {
    func reviewChangedTrack(_ item: PlaybackQueueItem, failureID: UUID) async throws -> NetworkTrackReview {
        try requireWritable()
        guard item.isNetworkAudio, let repository,
              let reference = try resource(for: item.trackID), reference.sourceID == item.networkSourceID,
              let json = try repository.setting("networkTrack.\(item.trackID)"),
              let source = sources.first(where: { $0.enabled && $0.id == reference.sourceID }),
              try repository.track(id: item.trackID)?.workID == item.workID,
              try repository.work(id: item.workID)?.sourceID == source.librarySourceID else {
            throw NetworkLibraryError.unavailable
        }
        let adapter = try await catalogAdapter(for: source)
        let metadata = try await adapter.metadata(at: reference.path)
        try Task.checkCancellation()
        guard !metadata.isDirectory, (metadata.size ?? 0) > 0 else { throw ResourceAccessError.notFound }
        guard sources.contains(source), try resource(for: item.trackID) == reference else {
            throw NetworkLibraryError.changedDuringOperation
        }
        return NetworkTrackReview(id: failureID, item: item, source: source, previous: reference,
                                  previousJSON: json, metadata: metadata)
    }

    func confirmChangedTrack(_ review: NetworkTrackReview,
                             isCurrent: @MainActor () -> Bool) async throws {
        try startEditing(review.source.id)
        defer { finishEditing(review.source.id) }
        try requireWritable()
        guard isCurrent(), let repository, sources.contains(review.source),
              try resource(for: review.item.trackID) == review.previous else {
            throw NetworkLibraryError.changedDuringOperation
        }
        let adapter = try await catalogAdapter(for: review.source)
        let check = try await adapter.probe(at: review.previous.path)
        try Task.checkCancellation()
        try requireWritable()
        guard isCurrent(), sources.contains(review.source), self.repository === repository,
              try resource(for: review.item.trackID) == review.previous,
              let size = check.metadata.size, size > 0, !check.metadata.isDirectory,
              check.metadata.size == review.metadata.size, check.metadata.revision == review.metadata.revision else {
            throw NetworkLibraryError.changedDuringOperation
        }
        guard check.capabilities.randomAccess == .supported else {
            throw ResourceAccessError.unsupported("Network file cannot supply the requested audio range")
        }
        let current = NetworkTrackResource(sourceID: review.source.id, path: review.previous.path,
            expectedRevision: check.metadata.revision, byteCount: size)
        try repository.confirmNetworkTrackRevision(workID: review.item.workID, trackID: review.item.trackID,
            sourceID: review.source.librarySourceID, previousJSON: review.previousJSON,
            replacementJSON: Self.json(current), byteCount: size, modifiedAt: check.metadata.revision.modifiedAt)
    }
}

extension NetworkLibraryService {
    struct TrackBinding {
        let repository: LibraryRepository
        let trackID: Int64
        let workID: Int64
        let trackPath: String
        let source: NetworkLibrarySource
        let reference: NetworkTrackResource
    }

    func binding(for item: PlaybackQueueItem) throws -> TrackBinding {
        guard let repository, let file = try resource(for: item.trackID),
              file.sourceID == item.networkSourceID,
              let source = sources.first(where: { $0.id == file.sourceID && $0.enabled }),
              let track = try repository.track(id: item.trackID), track.workID == item.workID,
              try repository.work(id: item.workID)?.sourceID == source.librarySourceID else {
            throw ResourceAccessError.notFound
        }
        return TrackBinding(repository: repository, trackID: item.trackID, workID: item.workID,
            trackPath: track.filePath, source: source, reference: file)
    }

    /// A digest learned during a parallel clip export may be added without
    /// changing the locator. No other mutation may pass this check.
    func validate(_ binding: TrackBinding) throws {
        guard repository === binding.repository, sources.contains(binding.source),
              try binding.repository.track(id: binding.trackID)?.filePath == binding.trackPath,
              let current = try resource(for: binding.trackID),
              binding.reference.sameBinding(as: current),
              binding.reference.verifiedSHA256 == nil || binding.reference.verifiedSHA256 == current.verifiedSHA256
        else { throw NetworkLibraryError.changedDuringOperation }
    }

    /// Atomic, metadata-only commit. No player state or NAS data is written.
    func saveVerified(_ binding: TrackBinding, revision: ResourceRevision, digest: String?) throws {
        try Task.checkCancellation()
        try requireWritable()
        try validate(binding)
        let remote = binding.reference
        let db = binding.repository
        guard renamingSource == nil, pendingSourceEdits[binding.source.id] == nil,
              let old = remote.expectedRevision, let size = remote.byteCount, size > 0,
              size == old.size, size == revision.size,
              let json = try db.setting("networkTrack.\(binding.trackID)") else {
            throw NetworkLibraryError.changedDuringOperation
        }
        let current = try JSONDecoder().decode(NetworkTrackResource.self, from: Data(json.utf8))
        let known = AudioRevisionCheck.digest(current.verifiedSHA256 ?? old.contentHash)
        let proof = AudioRevisionCheck.digest(digest)
        if let known, let proof, known != proof { throw ResourceAccessError.resourceChanged }
        if let hash = revision.contentHash, let proof, AudioRevisionCheck.digest(hash) != proof {
            throw ResourceAccessError.resourceChanged
        }
        if old == revision {
            guard proof != nil, revision.modifiedAt != nil || revision.strongETag != nil else { return }
            if current.verifiedSHA256 == proof { return }
        } else {
            let plan = AudioRevisionCheck.plan(expected: old, byteCount: size, savedDigest: current.verifiedSHA256,
                current: ResourceMetadata(size: size, isDirectory: false, revision: revision))
            guard plan == .refresh || proof.map({ plan == .compare($0) }) == true else {
                throw ResourceAccessError.resourceChanged
            }
        }
        let new = NetworkTrackResource(sourceID: remote.sourceID, path: remote.path,
            expectedRevision: revision, byteCount: size, verifiedSHA256: proof ?? known)
        try db.refreshUnchangedNetworkTrack(workID: binding.workID, trackID: binding.trackID,
            sourceID: binding.source.librarySourceID, trackPath: binding.trackPath, previousJSON: json,
            replacementJSON: Self.json(new), byteCount: size, modifiedAt: revision.modifiedAt)
    }
}

struct NASRecoveryChoice: Identifiable {
    let id = UUID()
    let binding: NetworkLibraryService.TrackBinding
    let path: ResourcePath
    let root: ResourcePath
    let originalRoot: ResourcePath?
    let previousFolder: String?
    let previousJSON: String
    let bytes: Int64
    let metadata: ResourceMetadata?
    var relative: String { path.components.dropFirst(root.components.count).joined(separator:"/") }
}

extension NetworkLibraryService {
    /// Only entered when the actual resource returned notFound. No searching
    /// other sources, no library-wide scan and no login on behalf of a user.
    func recoveryChoices(_ binding:TrackBinding, adapter:any ResourceAdapter) async throws -> [NASRecoveryChoice] {
        try validate(binding)
        let ref=binding.reference, source=binding.source, db=binding.repository
        guard [.smb,.webDAV].contains(source.connection.kind), adapter.connection==source.connection,
              let bytes=ref.byteCount, bytes>0,
              let work=try db.work(id:binding.workID), let track=try db.track(id:binding.trackID),
              let json=try db.setting("networkTrack.\(binding.trackID)") else { return [] }
        let previous=try db.setting("networkFiles."+work.folderPath)
        let reference=try fileReference(work)
        guard reference == nil || reference?.sourceID == source.id else { return [] }
        let root=try reference?.root ?? ResourcePath(ref.path.components.dropLast().joined(separator:"/"))
        let suffix=ref.path.components.starts(with:root.components) ?
            ref.path.components.dropFirst(root.components.count).joined(separator:"/") : (track.relativePath ?? "")
        guard !suffix.isEmpty else { return [] }
        let scopes=NASCatalog.shared.works.filter { $0.sourceID==source.id && $0.revision==source.revision && $0.hasTracks }
        var target=root
        var parent=try ResourcePath((root.components+suffix.split(separator:"/").dropLast().map(String.init)).joined(separator:"/"))
        var nearby=[ResourceEntry]()
        do { nearby=try await adapter.listChildren(at:parent) }
        catch ResourceAccessError.notFound {
            // Only switch the stored work root if it really vanished and a
            // single work in the current source has the exact product code.
            if reference != nil, let last=root.components.last,
               let code=FolderNameParser.rjCode(from:last), FolderNameParser.literalCodes(in:last).count==1 {
                let roots=Set(scopes.filter { $0.rjCode==code && $0.folder != root }.map(\.folder))
                if roots.count==1, let next=roots.first {
                    do { _ = try await adapter.metadata(at:root) }
                    catch ResourceAccessError.notFound {
                        target=next
                        parent=try ResourcePath((target.components+suffix.split(separator:"/").dropLast().map(String.init)).joined(separator:"/"))
                        do { nearby=try await adapter.listChildren(at:parent) }
                        catch ResourceAccessError.notFound { return [] }
                    }
                }
            }
        }
        let occupied=try db.networkAudioPaths(sourceID:source.librarySourceID)
        let entries=try NASImportInventory.children(nearby,in:parent,below:target)
        let live=Dictionary(uniqueKeysWithValues:entries.filter { !$0.metadata.isDirectory }.map { ($0.path,$0.metadata) })
        let indexed=scopes.first(where:{$0.folder==target})?.paths ?? []
        var paths=Set(live.keys)
        // A refreshed index can also find a renamed subfolder. Do not
        // resurrect a stale sibling when a live listing says it is gone.
        for path in indexed where path.components.dropLast() != parent.components[...] {
            if path.components.last?.localizedCaseInsensitiveCompare(ref.path.components.last ?? "") == .orderedSame {
                paths.insert(path)
            }
        }
        try Task.checkCancellation()
        try validate(binding)
        let wanted=(suffix as NSString).pathExtension.lowercased()
        let options=paths.compactMap { path -> NASRecoveryChoice? in
            guard path != ref.path, !occupied.contains(path.string), path.components.starts(with:target.components),
                  NASFolderListing.isBrowsable(path), (path.string as NSString).pathExtension.lowercased()==wanted,
                  live[path]?.size.map({ $0==bytes }) ?? true else { return nil }
            let relative=path.components.dropFirst(target.components.count).joined(separator:"/")
            guard CatalogGrouping.category(relative)==CatalogGrouping.category(suffix),
                  CatalogGrouping.effect(relative)==CatalogGrouping.effect(suffix) else { return nil }
            return NASRecoveryChoice(binding:binding,path:path,root:target,originalRoot:reference?.root,
                previousFolder:previous,previousJSON:json,bytes:bytes,metadata:live[path])
        }
        var ranked: [(choice:NASRecoveryChoice,score:Int)] = []
        for option in options {
            ranked.append((option,MediaRelinkHints.rank(original:suffix,candidate:option.relative)))
        }
        ranked.sort { lhs,rhs in
            if lhs.score != rhs.score { return lhs.score > rhs.score }
            return lhs.choice.relative.localizedStandardCompare(rhs.choice.relative) == .orderedAscending
        }
        return ranked.prefix(12).map { $0.choice }
    }

    func relocate(_ choice:NASRecoveryChoice, adapter:any ResourceAdapter, metadata:ResourceMetadata,
                  proof:String?, isCurrent: @MainActor ()->Bool) async throws -> TrackBinding {
        let binding=choice.binding, db=binding.repository
        try validate(binding)
        guard isCurrent(), adapter.connection==binding.source.connection,
              !metadata.isDirectory, metadata.size==choice.bytes,
              choice.metadata?.size.map({ $0==metadata.size }) ?? true else { throw CatalogError.stale }
        if let proof {
            guard proof == AudioRevisionCheck.digest(binding.reference.verifiedSHA256 ?? binding.reference.expectedRevision?.contentHash) else {
                throw ResourceAccessError.resourceChanged
            }
        }
        // The original may have reappeared during the read or while the
        // choice sheet was open. In that case reconnect in place instead.
        do {
            _ = try await adapter.metadata(at:binding.reference.path)
            throw CatalogError.stale
        } catch ResourceAccessError.notFound {}
        var newRoot:String?
        if let old=choice.originalRoot, old != choice.root {
            do { _ = try await adapter.metadata(at:old); throw CatalogError.stale }
            catch ResourceAccessError.notFound {}
            guard NASCatalog.shared.works.contains(where:{ $0.sourceID==binding.source.id &&
                $0.revision==binding.source.revision && $0.folder==choice.root && $0.paths.contains(choice.path) }) else {
                throw CatalogError.stale
            }
            for other in try db.works(sourceID:binding.source.librarySourceID) where other.id != binding.workID {
                if try fileReference(other)?.root==choice.root { throw CatalogError.conflict }
            }
            newRoot=try Self.json(NASWorkReference(sourceID:binding.source.id,root:choice.root))
        }
        let final=try await adapter.metadata(at:choice.path)
        try Task.checkCancellation()
        try requireWritable()
        try validate(binding)
        guard isCurrent(), final == metadata, renamingSource==nil, pendingSourceEdits[binding.source.id]==nil,
              try db.setting("networkTrack.\(binding.trackID)")==choice.previousJSON else { throw CatalogError.stale }
        guard try !db.networkAudioPaths(sourceID:binding.source.librarySourceID).contains(choice.path.string) else { throw CatalogError.conflict }
        let replacement=NetworkTrackResource(sourceID:binding.source.id,path:choice.path,expectedRevision:final.revision,
            byteCount:choice.bytes,verifiedSHA256:proof)
        try db.moveNetworkLocator(workID:binding.workID,trackID:binding.trackID,sourceID:binding.source.librarySourceID,
            trackPath:binding.trackPath,previousJSON:choice.previousJSON,replacementJSON:Self.json(replacement),
            relative:choice.relative,locator:choice.path.string,bytes:choice.bytes,modifiedAt:metadata.revision.modifiedAt,
            previousFolder:choice.previousFolder,replacementFolder:newRoot,verified:proof != nil)
        return TrackBinding(repository:db,trackID:binding.trackID,workID:binding.workID,trackPath:binding.trackPath,
                            source:binding.source,reference:replacement)
    }
}
