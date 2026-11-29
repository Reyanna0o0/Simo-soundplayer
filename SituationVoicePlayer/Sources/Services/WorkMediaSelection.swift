import Foundation
import Combine

/// A private staging copy. Keep this object alive until the editor finishes
/// copying its URL into the draft; releasing it never touches a source file.
final class WorkMediaSelection: @unchecked Sendable {
    let url: URL
    let kind: WorkAttachmentKind
    private let stagingDirectory: URL

    private init(url: URL, kind: WorkAttachmentKind, stagingDirectory: URL) {
        self.url = url
        self.kind = kind
        self.stagingDirectory = stagingDirectory
    }

    deinit { try? FileManager.default.removeItem(at: stagingDirectory) }

    static func copy(from url: URL, kind: WorkAttachmentKind,
                     lease: WorkAttachmentDirectoryLease) async throws -> WorkMediaSelection {
        let operation = Task.detached(priority: .userInitiated) {
            // Retain the original directory's security scope for the entire
            // coordinated copy, including work done after task cancellation.
            try withExtendedLifetime(lease) {
                try Task.checkCancellation()
                let folder = FileManager.default.temporaryDirectory
                    .appendingPathComponent("WorkMediaSelection-" + UUID().uuidString, isDirectory: true)
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                let filename = url.pathExtension.isEmpty ? "selection" : "selection." + url.pathExtension.lowercased()
                let target = folder.appendingPathComponent(filename)
                var committed = false
                defer { if !committed { try? FileManager.default.removeItem(at: folder) } }
                var coordinationError: NSError?
                var result: Result<Void, Error>?
                NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordinationError) { coordinated in
                    result = Result {
                        let values = try coordinated.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
                        guard values.isRegularFile == true, values.isSymbolicLink != true else {
                            throw CocoaError(.fileReadNoPermission)
                        }
                        try FileManager.default.copyItem(at: coordinated, to: target)
                    }
                }
                if let coordinationError { throw coordinationError }
                guard let result else { throw CocoaError(.fileReadUnknown) }
                try result.get()
                try Task.checkCancellation()
                let selected = WorkMediaSelection(url: target, kind: kind, stagingDirectory: folder)
                committed = true
                return selected
            }
        }
        return try await withTaskCancellationHandler {
            let result = try await operation.value
            try Task.checkCancellation()
            return result
        } onCancel: { operation.cancel() }
    }
}

struct WorkMediaPickerRequest: Identifiable {
    let id = UUID()
    let works: [WorkRecord]
    var allowsVideo = false
    let onSelection: (WorkMediaSelection) -> Void
}

@MainActor
final class WorkMediaPickerPresenter: ObservableObject {
    @Published var request: WorkMediaPickerRequest? {
        didSet { if oldValue != nil, request == nil { isFinishing = true } }
    }
    private var isFinishing = false
    private var pendingSelection: (() -> Void)?

    func present(_ next: WorkMediaPickerRequest) {
        guard request == nil, !isFinishing else { return }
        request = next
    }

    func finish(_ current: WorkMediaPickerRequest, selection: WorkMediaSelection) {
        guard request?.id == current.id, !isFinishing else { return }
        pendingSelection = { current.onSelection(selection) }
        request = nil
    }

    func didDismiss() {
        guard request == nil else { return }
        let callback = pendingSelection
        pendingSelection = nil
        isFinishing = false
        callback?()
    }
}

struct WorkMediaCandidate: Identifiable {
    enum Source { case cover, attachment(WorkAttachmentRecord) }
    let id: String
    let title: String
    let detail: String?
    let kind: WorkAttachmentKind
    let source: Source
}

@MainActor
enum WorkMediaCatalog {
    /// Read only registered assets for the chosen work. Opening this picker
    /// never scans folders, changes the library or traverses a NAS source.
    static func candidates(for work: WorkRecord, store: LibraryStore,
                           allowsVideo: Bool) throws -> [WorkMediaCandidate] {
        guard let repository = store.repository else { throw LibraryEditingError.unavailable }
        var result: [WorkMediaCandidate] = []
        if work.coverAssetPath != nil || !(work.coverPath ?? "").isEmpty {
            result.append(WorkMediaCandidate(id: "cover", title: L10n.text("作品封面"),
                detail: work.coverPath.map { ($0 as NSString).lastPathComponent }, kind: .image, source: .cover))
        }
        for record in try repository.attachmentRecords(workID: work.id) {
            let file = record.attachment
            guard file.kind == .image || (allowsVideo && file.kind == .video) else { continue }
            // An owned cover can also be registered as an attachment.
            if let asset = record.assetRelativePath, asset == work.coverAssetPath { continue }
            result.append(WorkMediaCandidate(id: "attachment-\(record.id)", title: file.fileName,
                detail: file.relativePath == file.fileName ? nil : file.relativePath,
                kind: file.kind, source: .attachment(record)))
        }
        return result
    }

    static func open(_ item: WorkMediaCandidate, work: WorkRecord,
                     store: LibraryStore) throws -> (url: URL, lease: WorkAttachmentDirectoryLease) {
        switch item.source {
        case .attachment(let record): return try store.openAttachment(record, in: work)
        case .cover:
            if let relative = work.coverAssetPath, let path = WorkAssetImporter.path(for: relative) {
                let url = WorkAssetImporter.originalImageForCropping(at: path)
                guard FileManager.default.fileExists(atPath: url.path) else { throw CocoaError(.fileReadNoSuchFile) }
                return (url, WorkAttachmentDirectoryLease(directory: url.deletingLastPathComponent(), accessedURL: url, needsStop: false))
            }
            guard let relative = work.coverPath, !relative.isEmpty,
                  let source = store.attachmentSource(for: work) else { throw LibraryEditingError.unavailable }
            let lease = try WorkAttachmentAccess.open(source)
            let directory = LibraryPathResolver.workDirectory(root: lease.accessedURL.path,
                workRelativePath: work.folderRelativePath, grouping: source.grouping)
            let url = URL(fileURLWithPath: LibraryPathResolver.join(root: directory, relative: relative))
            let root = lease.accessedURL.resolvingSymlinksInPath().standardizedFileURL.path
            let resolved = url.resolvingSymlinksInPath().standardizedFileURL.path
            guard resolved.hasPrefix(root.hasSuffix("/") ? root : root + "/") else { throw CocoaError(.fileReadNoPermission) }
            guard FileManager.default.fileExists(atPath: url.path) else { throw CocoaError(.fileReadNoSuchFile) }
            return (url, lease)
        }
    }
}
