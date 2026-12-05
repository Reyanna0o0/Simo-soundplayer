import SwiftUI
import UniformTypeIdentifiers
import Combine

@MainActor
final class SubtitleCoverDraft: ObservableObject {
    struct CropRequest: Identifiable {
        let input: CoverCropInput
        let followsCover: Bool
        let initialCrop: SubtitleCoverCrop?
        var id: UUID { input.id }
    }
    @Published var profile: SubtitleCoverProfile
    @Published var cropRequest: CropRequest?
    @Published private(set) var isLoading = false
    @Published var error: String?
    private var assets = Set<String>()
    private var operation: Task<Void, Never>?
    private var generation = UUID()

    init(profile: SubtitleCoverProfile) { self.profile = profile }

    func prepare(followsCover: Bool = false, initialCrop: SubtitleCoverCrop? = nil,
                 copy: @escaping () async throws -> String) {
        operation?.cancel()
        generation = UUID()
        let expected = generation
        isLoading = true; error = nil
        operation = Task {
            defer { if expected == generation { isLoading = false; operation = nil } }
            do {
                let path = try await copy()
                guard !Task.isCancelled, expected == generation else { WorkAssetImporter.remove(path); return }
                cropRequest = CropRequest(input: CoverCropInput(relativePath: path),
                    followsCover: followsCover, initialCrop: initialCrop)
            } catch {
                if !Task.isCancelled, expected == generation { self.error = error.localizedDescription }
            }
        }
    }

    func accept(_ path: String, crop: SubtitleCoverCrop, request: CropRequest) {
        guard cropRequest?.id == request.id else { WorkAssetImporter.remove(path); return }
        if request.followsCover {
            profile.inheritedCrop = crop
            WorkAssetImporter.remove(path)
        } else {
            profile.mode = .custom; profile.assetPath = path; profile.customCrop = crop
            assets.insert(path)
            for unused in assets where unused != path { WorkAssetImporter.remove(unused) }
            assets = [path]
        }
    }

    func commit() { assets.removeAll() }
    func cancel() {
        generation = UUID(); operation?.cancel(); operation = nil; isLoading = false
        cropRequest = nil
        for path in assets { WorkAssetImporter.remove(path) }
        assets.removeAll()
    }
}

struct SubtitleCoverFields: View {
    @ObservedObject var draft: SubtitleCoverDraft
    let inheritedPath: String?
    let work: WorkRecord
    @Environment(\.presentMediaPicker) private var presentMediaPicker
    @Environment(\.presentWorkMediaPicker) private var presentWorkMediaPicker
    @State private var showActions = false
    @State private var pending: Source?
    private enum Source { case photos, files, work, crop }

    private var previewPath: String? {
        if draft.profile.mode == .custom { return draft.profile.assetPath.flatMap(WorkAssetImporter.path) }
        guard let inheritedPath else { return nil }
        return draft.profile.inheritedCrop == nil ? inheritedPath
            : WorkAssetImporter.originalImageForCropping(at: inheritedPath).path
    }

    var body: some View {
        Section {
            Picker("显示封面", selection: $draft.profile.mode) {
                Text("跟随作品主封面").tag(SubtitleCoverProfile.Mode.inherit)
                Text("自选图片").tag(SubtitleCoverProfile.Mode.custom)
            }.accessibilityIdentifier("subtitleCoverMode")
            CoverImageView(path: previewPath, cornerRadius: 10, contentMode: .fit, maxPixels: 800,
                showsOriginal: true, crop: draft.profile.mode == .inherit ? draft.profile.inheritedCrop : nil)
                .frame(width: 220, height: 165)
                .frame(maxWidth: .infinity).padding(.vertical, 8)
                .contentShape(Rectangle())
                .onLongPressGesture { showActions = true }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("全屏字幕封面预览")
                .accessibilityIdentifier("subtitleCoverPreview")
                .accessibilityAction(named: L10n.text("封面操作")) { showActions = true }
                .popover(isPresented: $showActions, attachmentAnchor: .rect(.bounds), arrowEdge: .top) {
                    VStack(alignment: .leading, spacing: 18) {
                        Button("从照片选择", systemImage: "photo.on.rectangle") { choose(.photos) }
                            .accessibilityIdentifier("subtitleCoverFromPhotos")
                        Button("从文件选择", systemImage: "folder") { choose(.files) }
                            .accessibilityIdentifier("subtitleCoverFromFiles")
                        Button("从作品内选择", systemImage: "square.stack") { choose(.work) }
                            .accessibilityIdentifier("subtitleCoverFromWork")
                        if previewPath != nil {
                            Button("调整裁剪", systemImage: "crop") { choose(.crop) }
                                .accessibilityIdentifier("subtitleCoverCrop")
                        }
                        if draft.profile.mode == .inherit && draft.profile.inheritedCrop != nil {
                            Button("恢复默认裁剪", systemImage: "arrow.uturn.backward") {
                                draft.profile.inheritedCrop = nil; showActions = false
                            }
                        }
                    }.disabled(draft.isLoading).padding(20)
                        .presentationCompactAdaptation(.popover).porcelainCoverPopover()
                        .onDisappear(perform: openPending)
                }
            if draft.isLoading { ProgressView("正在读取封面…") }
            if let error = draft.error { Text(error).font(.footnote).foregroundStyle(.red) }
        } header: { Text("全屏字幕封面") } footer: {
            Text("长按封面选择图片或调整裁剪。跟随主封面时也可独立裁剪，不影响作品主封面。")
        }
    }

    private func choose(_ source: Source) { pending = source; showActions = false }
    private func openPending() {
        guard let source = pending else { return }; pending = nil
        switch source {
        case .photos:
            presentMediaPicker(.photo { photo in
                draft.prepare {
                    let data = try await photo.loadData()
                    try Task.checkCancellation()
                    return try await Task.detached(priority: .userInitiated) { try WorkAssetImporter.copyCover(data: data) }.value
                }
            })
        case .files:
            presentMediaPicker(.file(types: [.image]) { url in prepare(url) })
        case .work:
            presentWorkMediaPicker(.init(works: [work], allowsVideo: false) { selection in
                draft.prepare {
                    try await Task.detached(priority: .userInitiated) {
                        try withExtendedLifetime(selection) { try WorkAssetImporter.copyCover(from: selection.url) }
                    }.value
                }
            })
        case .crop:
            guard let path = previewPath else { return }
            prepare(WorkAssetImporter.originalImageForCropping(at: path), followsCover: draft.profile.mode == .inherit,
                    crop: draft.profile.mode == .inherit ? draft.profile.inheritedCrop : draft.profile.customCrop)
        }
    }
    private func prepare(_ url: URL, followsCover: Bool = false, crop: SubtitleCoverCrop? = nil) {
        draft.prepare(followsCover: followsCover, initialCrop: crop) {
            try await Task.detached(priority: .userInitiated) { try WorkAssetImporter.copyCover(from: url) }.value
        }
    }
}
