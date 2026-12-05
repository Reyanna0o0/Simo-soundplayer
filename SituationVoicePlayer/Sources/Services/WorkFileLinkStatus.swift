import Combine
import Foundation
import UIKit

@MainActor
final class WorkFileLinkStatusCache: ObservableObject {
    @Published private(set) var refreshRevision: UInt = 0
    private struct Key: Equatable {
        let sourceID: Int64
        let contentRevision: UInt
        let refreshRevision: UInt
    }
    private struct Entry { let key: Key; let results: [WorkMediaID: WorkFileLinkProbe.Result] }
    private struct Pending { let key: Key; let task: Task<[WorkMediaID: WorkFileLinkProbe.Result], Never> }
    private var entries: [Int64: Entry] = [:]
    private var pending: [Int64: Pending] = [:]
    private var foreground: AnyCancellable?

    init() {
        foreground = NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)
            .sink { [weak self] _ in self?.invalidate() }
    }

    func invalidate() {
        for value in pending.values { value.task.cancel() }
        pending.removeAll(); entries.removeAll()
        refreshRevision &+= 1
    }

    func result(for work: WorkRecord, store: LibraryStore) async -> WorkFileLinkProbe.Result {
        WorkFileLinkProbe.summary(Array(await results(for: work, store: store).values))
    }

    func result(for media: WorkMediaID, work: WorkRecord, store: LibraryStore) async -> WorkFileLinkProbe.Result {
        await results(for: work, store: store)[media] ?? .unknown
    }

    private func results(for work: WorkRecord, store: LibraryStore) async -> [WorkMediaID: WorkFileLinkProbe.Result] {
        let key = Key(sourceID: work.sourceID, contentRevision: store.contentRevision, refreshRevision: refreshRevision)
        if let entry = entries[work.id], entry.key == key { return entry.results }
        if let operation = pending[work.id], operation.key == key { return await operation.task.value }
        pending[work.id]?.task.cancel()
        guard let repo = store.repository, let assets = try? WorkAssetImporter.directory(),
              let tracks = try? repo.tracks(workID: work.id),
              let attachments = try? repo.attachmentRecords(workID: work.id),
              let links = try? repo.mediaFileLinks(workID: work.id) else { return [:] }
        // A disconnected NAS is not a missing local file.
        let isNetworkSource = store.sources.contains { $0.id == work.sourceID && [.smb, .http, .webdav].contains($0.type) }
        let ids = tracks.map { WorkMediaID.track($0.id) } + attachments.map { WorkMediaID.attachment($0.id) }
        var references = tracks.map { track -> WorkFileLinkProbe.Reference in
            if let link = links[.track(track.id)] { return .linked(link) }
            if let asset = track.assetRelativePath { return .owned(asset) }
            if isNetworkSource { return .unavailable }
            let relative = track.relativePath.flatMap { $0.isEmpty ? nil : $0 }
            return .source(relative: relative ?? track.fileName, legacyAbsolute: relative == nil ? track.filePath : nil)
        }
        references += attachments.map { record in
            if let link = links[.attachment(record.id)] { return .linked(link) }
            if let asset = record.assetRelativePath { return .owned(asset) }
            return isNetworkSource ? .unavailable : .attachment(relative: record.attachment.relativePath)
        }
        let snapshot = WorkFileLinkProbe.Snapshot(assetsRoot: assets.path, appHome: NSHomeDirectory(),
            source: store.attachmentSource(for: work), references: references)
        let operation = Task.detached(priority: .utility) {
            Dictionary(uniqueKeysWithValues: zip(ids, WorkFileLinkProbe.inspectEach(snapshot)))
        }
        pending[work.id] = Pending(key: key, task: operation)
        let results = await operation.value
        guard pending[work.id]?.key == key else { return [:] }
        pending[work.id] = nil
        guard store.contentRevision == key.contentRevision, refreshRevision == key.refreshRevision else { return [:] }
        entries[work.id] = Entry(key: key, results: results)
        return results
    }
}
