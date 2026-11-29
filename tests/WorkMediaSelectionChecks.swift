// Actual copy/presenter/catalog code is compiled by test-work-media-selection.sh.
// Stubs below isolate models and directory authorization; this is not a device authorization test.
import Foundation

enum WorkAttachmentKind: Sendable { case image, video, pdf }
struct WorkAttachment: Sendable {
    let kind: WorkAttachmentKind
    let relativePath: String
    var fileName: String { (relativePath as NSString).lastPathComponent }
}
struct WorkAttachmentRecord: Sendable {
    let id: Int64
    let attachment: WorkAttachment
    var assetRelativePath: String? = nil
}
struct WorkRecord: Sendable {
    let id: Int64
    var coverAssetPath: String? = nil
    var coverPath: String? = nil
    var folderRelativePath = ""
}
public enum ScanOptions { public enum Grouping { case automatic, filesAsWorks } }
struct WorkAttachmentSource { let root: URL; let grouping = ScanOptions.Grouping.automatic }
final class WorkAttachmentDirectoryLease: @unchecked Sendable {
    let directory: URL
    let accessedURL: URL
    init(directory: URL, accessedURL: URL, needsStop: Bool) { self.directory = directory; self.accessedURL = accessedURL }
}
enum WorkAttachmentAccess {
    static func open(_ source: WorkAttachmentSource) throws -> WorkAttachmentDirectoryLease {
        WorkAttachmentDirectoryLease(directory: source.root, accessedURL: source.root, needsStop: false)
    }
}
enum LibraryEditingError: Error { case unavailable }
enum L10n { static func text(_ text: String) -> String { text } }
enum WorkAssetImporter {
    static func path(for relative: String) -> String? { nil }
    static func originalImageForCropping(at path: String) -> URL { URL(fileURLWithPath: path) }
}
@MainActor final class ProbeRepository {
    var records: [WorkAttachmentRecord] = []
    func attachmentRecords(workID: Int64) throws -> [WorkAttachmentRecord] { records }
}
@MainActor final class LibraryStore {
    var repository: ProbeRepository? = ProbeRepository()
    var root: URL?
    func attachmentSource(for work: WorkRecord) -> WorkAttachmentSource? { root.map { WorkAttachmentSource(root: $0) } }
    func openAttachment(_ record: WorkAttachmentRecord, in work: WorkRecord) throws -> (url: URL, lease: WorkAttachmentDirectoryLease) {
        throw LibraryEditingError.unavailable
    }
}

@main struct WorkMediaSelectionChecks {
    @MainActor static func main() async throws {
        var passed = 0
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("WorkMediaSelectionChecks-" + UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let source = root.appendingPathComponent("own-fixture.png")
        let bytes = Data([1, 8, 32, 64, 127, 255])
        try bytes.write(to: source)
        let lease = WorkAttachmentDirectoryLease(directory: root, accessedURL: root, needsStop: false)
        func staging() throws -> Set<String> {
            Set(try FileManager.default.contentsOfDirectory(atPath: FileManager.default.temporaryDirectory.path)
                .filter { $0.hasPrefix("WorkMediaSelection-") })
        }
        let before = try staging()

        do {
            var selection: WorkMediaSelection? = try await WorkMediaSelection.copy(from: source, kind: .image, lease: lease)
            let destination = selection!.url
            precondition(destination != source && destination.pathExtension == "png")
            let copiedBytes = try Data(contentsOf: destination); precondition(copiedBytes == bytes)
            precondition(FileManager.default.contents(atPath: source.path) == bytes)
            selection = nil
            precondition(!FileManager.default.fileExists(atPath: destination.path))
            precondition(FileManager.default.contents(atPath: source.path) == bytes)
            passed += 1
        }
        do {
            do {
                _ = try await WorkMediaSelection.copy(from: root.appendingPathComponent("missing.png"), kind: .image, lease: lease)
                preconditionFailure("Missing source must fail")
            } catch {}
            let remaining = try staging(); precondition(remaining == before)
            passed += 1
        }
        do {
            do {
                _ = try await WorkMediaSelection.copy(from: root, kind: .image, lease: lease)
                preconditionFailure("A directory cannot be selected as an image")
            } catch {}
            let remaining = try staging(); precondition(remaining == before)
            passed += 1
        }
        do {
            let task = Task { try await WorkMediaSelection.copy(from: source, kind: .image, lease: lease) }
            task.cancel()
            do { _ = try await task.value; preconditionFailure("Cancelled copy must not deliver a selection") }
            catch is CancellationError {}
            let remaining = try staging(); precondition(remaining == before)
            passed += 1
        }
        do {
            let presenter = WorkMediaPickerPresenter()
            var count = 0
            let work = WorkRecord(id: 1)
            let request = WorkMediaPickerRequest(works: [work]) { _ in count += 1 }
            let selected = try await WorkMediaSelection.copy(from: source, kind: .image, lease: lease)
            presenter.present(request)
            presenter.finish(request, selection: selected)
            precondition(count == 0 && presenter.request == nil)
            presenter.finish(request, selection: selected)
            presenter.didDismiss(); presenter.didDismiss()
            precondition(count == 1)
            passed += 1
        }
        do {
            let presenter = WorkMediaPickerPresenter()
            var count = 0
            let request = WorkMediaPickerRequest(works: [WorkRecord(id: 1)]) { _ in count += 1 }
            let selected = try await WorkMediaSelection.copy(from: source, kind: .image, lease: lease)
            presenter.present(request)
            presenter.request = nil
            presenter.finish(request, selection: selected)
            presenter.didDismiss()
            precondition(count == 0)
            presenter.present(request)
            precondition(presenter.request?.id == request.id)
            presenter.request = nil; presenter.didDismiss()
            passed += 1
        }
        do {
            let store = LibraryStore()
            store.repository!.records = [
                WorkAttachmentRecord(id: 10, attachment: .init(kind: .image, relativePath: "image.png")),
                WorkAttachmentRecord(id: 11, attachment: .init(kind: .video, relativePath: "movie.mp4")),
                WorkAttachmentRecord(id: 12, attachment: .init(kind: .pdf, relativePath: "script.pdf")),
            ]
            let work = WorkRecord(id: 1, coverPath: "cover.png")
            let images = try WorkMediaCatalog.candidates(for: work, store: store, allowsVideo: false)
            precondition(images.map(\.id) == ["cover", "attachment-10"])
            let media = try WorkMediaCatalog.candidates(for: work, store: store, allowsVideo: true)
            precondition(media.map(\.id) == ["cover", "attachment-10", "attachment-11"])
            passed += 1
        }
        do {
            let store = LibraryStore()
            store.root = root
            let work = WorkRecord(id: 1, coverPath: "../outside.png")
            let cover = try WorkMediaCatalog.candidates(for: work, store: store, allowsVideo: false)[0]
            do { _ = try WorkMediaCatalog.open(cover, work: work, store: store); preconditionFailure("Cover must stay inside authorized source") }
            catch let error as CocoaError { precondition(error.code == .fileReadNoPermission) }
            passed += 1
        }
        let remaining = try staging(); precondition(remaining == before)
        print("Work media selection checks: \(passed) passed, 0 failed")
    }
}
