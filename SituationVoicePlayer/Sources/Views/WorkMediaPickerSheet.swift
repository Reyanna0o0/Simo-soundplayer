import SwiftUI

private struct WorkMediaPickerActionKey: EnvironmentKey {
    static let defaultValue: (WorkMediaPickerRequest) -> Void = { _ in }
}

extension EnvironmentValues {
    var presentWorkMediaPicker: (WorkMediaPickerRequest) -> Void {
        get { self[WorkMediaPickerActionKey.self] }
        set { self[WorkMediaPickerActionKey.self] = newValue }
    }
}

private struct WorkMediaPickerPresentation: ViewModifier {
    @ObservedObject var presenter: WorkMediaPickerPresenter
    let store: LibraryStore

    func body(content: Content) -> some View {
        content
            .environment(\.presentWorkMediaPicker, presenter.present)
            .sheet(item: $presenter.request, onDismiss: presenter.didDismiss) { request in
                WorkMediaPickerSheet(works: request.works, store: store, allowsVideo: request.allowsVideo) { selection in
                    presenter.finish(request, selection: selection)
                }
            }
    }
}

extension View {
    /// Attach outside lazy rows, alongside the editor's system media presenter.
    func workMediaPickerPresentation(_ presenter: WorkMediaPickerPresenter, store: LibraryStore) -> some View {
        modifier(WorkMediaPickerPresentation(presenter: presenter, store: store))
    }
}

/// This sheet only prepares a private copy. Its host delivers the selection
/// from onDismiss, so the editor can safely open a crop sheet afterwards.
struct WorkMediaPickerSheet: View {
    let works: [WorkRecord]
    let store: LibraryStore
    var allowsVideo = false
    let onSelect: (WorkMediaSelection) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var isPreparing = false
    @State private var isCancelled = false

    private var uniqueWorks: [WorkRecord] {
        var seen = Set<Int64>()
        return works.filter { seen.insert($0.id).inserted }
    }

    var body: some View {
        NavigationStack {
            Group {
                if uniqueWorks.count == 1, let work = uniqueWorks.first {
                    files(for: work)
                } else if uniqueWorks.isEmpty {
                    ContentUnavailableView("没有可选作品", systemImage: "photo.on.rectangle")
                } else {
                    AppList {
                        ForEach(uniqueWorks) { work in
                            NavigationLink {
                                files(for: work).navigationTitle(work.title)
                            } label: {
                                Label(work.title, systemImage: "rectangle.stack")
                                    .lineLimit(2)
                            }
                            .accessibilityIdentifier("workMediaWork-\(work.id)")
                        }
                    }
                }
            }
            .navigationTitle(L10n.text("从作品内选择"))
            .navigationBarTitleDisplayMode(.inline)
            .appNavigationColors()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") {
                        isCancelled = true
                        dismiss()
                    }
                        .accessibilityIdentifier("cancelWorkMediaPicker")
                }
            }
        }
        .interactiveDismissDisabled(isPreparing)
    }

    private func files(for work: WorkRecord) -> some View {
        WorkMediaCandidateList(work: work, store: store, allowsVideo: allowsVideo,
                              isPreparing: $isPreparing, isCancelled: $isCancelled, onSelect: onSelect)
    }
}

private struct WorkMediaCandidateList: View {
    let work: WorkRecord
    let store: LibraryStore
    let allowsVideo: Bool
    @Binding var isPreparing: Bool
    @Binding var isCancelled: Bool
    let onSelect: (WorkMediaSelection) -> Void
    @State private var candidates: [WorkMediaCandidate] = []
    @State private var loaded = false
    @State private var errorMessage: String?
    @State private var selectionTask: Task<Void, Never>?

    var body: some View {
        Group {
            if !loaded {
                ProgressView()
            } else if candidates.isEmpty {
                ContentUnavailableView {
                    Label(allowsVideo ? L10n.text("作品内没有可选图片或视频") : L10n.text("作品内没有可选图片"), systemImage: "photo.on.rectangle")
                } description: {
                    Text("仅显示已导入的作品封面和附件。")
                }
            } else {
                AppList {
                    Section {
                        ForEach(candidates) { item in
                            Button { select(item) } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: item.kind.iconName)
                                        .font(.title2).frame(width: 36)
                                        .foregroundStyle(AppTheme.textStyle(.tint, AppTheme.emphasisIcon))
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(item.title).foregroundStyle(AppTheme.primaryText).lineLimit(2)
                                        if let detail = item.detail {
                                            Text(detail).font(.caption).foregroundStyle(AppTheme.secondaryText)
                                                .lineLimit(2).truncationMode(.middle)
                                        }
                                    }
                                    Spacer(minLength: 0)
                                    Text(item.kind.title).font(.caption).foregroundStyle(AppTheme.secondaryText)
                                }
                                .frame(minHeight: 44)
                            }
                            .disabled(isPreparing)
                            .accessibilityIdentifier("workMediaAsset-\(work.id)-\(item.id)")
                        }
                    } header: { Text(work.title) } footer: {
                        Text("仅显示已导入的作品封面和附件。")
                    }
                    if isPreparing {
                        ProgressView("正在准备所选文件…")
                            .accessibilityIdentifier("workMediaPreparing")
                    }
                }
            }
        }
        .navigationBarBackButtonHidden(isPreparing)
        .task(id: work.id) {
            do { candidates = try WorkMediaCatalog.candidates(for: work, store: store, allowsVideo: allowsVideo) }
            catch { errorMessage = error.localizedDescription }
            loaded = true
        }
        .alert("无法读取文件", isPresented: Binding(get: { errorMessage != nil },
               set: { if !$0 { errorMessage = nil } })) {
            Button("确定") { errorMessage = nil }
        } message: { Text(errorMessage ?? "") }
        .onDisappear { selectionTask?.cancel() }
    }

    private func select(_ item: WorkMediaCandidate) {
        guard !isPreparing, !isCancelled else { return }
        isPreparing = true
        errorMessage = nil
        selectionTask = Task {
            defer { isPreparing = false; selectionTask = nil }
            do {
                let source: (url: URL, lease: WorkAttachmentDirectoryLease)
                if case .attachment(let record) = item.source {
                    source = try await store.readableAttachment(record, in: work)
                } else {
                    source = try WorkMediaCatalog.open(item, work: work, store: store)
                }
                let selected = try await WorkMediaSelection.copy(from: source.url, kind: item.kind, lease: source.lease)
                try Task.checkCancellation()
                guard !isCancelled else { return }
                onSelect(selected)
            } catch is CancellationError {
                return
            } catch { errorMessage = error.localizedDescription }
        }
    }
}
