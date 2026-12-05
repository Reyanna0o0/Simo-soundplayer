import SwiftUI
import UniformTypeIdentifiers

struct IndividualFileRelinkSheet: View {
    let work: WorkRecord
    let mediaID: WorkMediaID
    let name: String
    @ObservedObject var store: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var expected: MediaFileLinkSnapshot?
    @State private var selected: SelectedFileLink?
    @State private var error: String?
    @State private var choosing = false

    var body: some View {
        NavigationStack {
            AppForm {
                Section("原音轨或附件") { Text(name) }
                Section {
                    Button("选择对应文件", systemImage: "folder") { choosing = true }
                        .disabled(expected == nil).accessibilityIdentifier("individualRelinkChoose")
                    if let selected {
                        Text(selected.url.lastPathComponent).accessibilityIdentifier("individualRelinkSelection")
                        Text(ByteCountFormatter.string(fromByteCount: Int64(selected.size), countStyle: .file))
                            .font(.caption).foregroundStyle(AppTheme.secondaryText)
                    }
                } footer: {
                    Text("只关联这个文件的位置，不复制文件。保留原有字幕、排序与播放记录，其余音轨和附件不变。")
                }
                if let error { Text(error).foregroundStyle(.red) }
            }
            .appNavigationColors().navigationTitle(L10n.text("重新关联单个文件"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") { save() }.disabled(selected == nil || expected == nil)
                        .accessibilityIdentifier("individualRelinkSave")
                }
            }
            // `.item` also makes directory containers selectable. This flow
            // needs regular files; folders must remain navigation destinations.
            .fileImporter(isPresented: $choosing, allowedContentTypes: [.data]) { result in
                do {
                    let candidate = try SelectedFileLink(url: result.get())
                    guard let expected else { return }
                    let ext = candidate.url.pathExtension.lowercased()
                    let matches = expected.attachmentKind.map { WorkAttachmentFinder.kind(forExtension: ext) == $0 }
                        ?? (ext == expected.fileExtension)
                    guard matches else { throw MediaFileLinkError.invalidFile }
                    selected = candidate; error = nil
                } catch {
                    if (error as? CocoaError)?.code != .userCancelled { self.error = error.localizedDescription }
                }
            }
            .task {
                do {
                    guard let repository = store.repository else { throw LibraryEditingError.unavailable }
                    expected = try repository.mediaFileLinkSnapshot(workID: work.id, mediaID: mediaID)
                } catch { self.error = error.localizedDescription }
            }
        }
    }
    private func save() {
        guard let selected, let expected else { return }
        do { try store.relinkIndividualFile(selected, expected: expected); dismiss() }
        catch { self.error = error.localizedDescription }
    }
}
