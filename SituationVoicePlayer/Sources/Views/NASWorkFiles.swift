import SwiftUI
import QuickLook
import ImageIO
import ResourceAccessCore

/// File browsing has no playback filter. An imported work keeps its own folder
/// reference even after the user removes the optional discovery index.
struct NASWorkFilesButton: View {
    enum Origin {
        case indexed(NetworkLibrarySource, NASIndexedWork)
        case imported(WorkRecord, LibraryStore)
        case manual(NetworkLibrarySource, ResourcePath)
    }
    let origin:Origin
    @State private var presented=false

    var body:some View {
        Button {
            presented=true
        } label: {
            Label {
                Text("作品文件").foregroundStyle(AppTheme.primaryText)
            } icon: {
                Image(systemName: "folder").foregroundStyle(AppTheme.iconTint)
            }
            .labelStyle(.titleAndIcon)
            .font(.subheadline.weight(.medium))
        }
        .buttonStyle(WorkFilesButtonStyle())
        .accessibilityIdentifier("nasWorkFiles")
        .sheet(isPresented:$presented) {
            NavigationStack {
                NASWorkFileRoots(origin:origin,close:{presented=false})
                    .navigationTitle("作品文件")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement:.cancellationAction) {
                            Button("完成") { presented=false }.accessibilityIdentifier("nasFilesClose")
                        }
                    }
            }
        }
    }
}

private struct WorkFilesButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var outlineOpacity: Double {
        switch AppearanceSelection.shared.palette {
        case .native, .porcelain: 0.72
        case .graphite: 0.56
        case .purple: 0.68
        }
    }

    func makeBody(configuration: Configuration) -> some View {
        let tint = AppTheme.iconTint
        configuration.label
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .frame(minHeight: 37)
            .background(tint.opacity(configuration.isPressed ? 0.16 : 0.06), in: Capsule())
            .overlay {
                Capsule().strokeBorder(tint.opacity(outlineOpacity), lineWidth: 1.5)
            }
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.963 : 1)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: configuration.isPressed)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
    }
}

private struct NASFileLocation: Identifiable {
    let source:NetworkLibrarySource
    let root:ResourcePath
    let inventory:[ResourcePath]
    var id:ResourcePath { root }

    init(_ source:NetworkLibrarySource, _ root:ResourcePath, _ indexed:NASIndexedWork?) throws {
        guard source.enabled, NASFolderListing.isBrowsable(root),
              [.smb,.webDAV].contains(source.connection.kind) else { throw NetworkLibraryError.unavailable }
        self.source=source
        self.root=root
        if let indexed, indexed.sourceID == source.id, indexed.revision == source.revision, indexed.folder == root {
            inventory = try indexed.paths + (indexed.otherFiles ?? []).map {
                try ResourcePath((root.components + $0.components).joined(separator:"/"))
            }
        } else { inventory=[] }
    }
}

private struct NASWorkFileRoots:View {
    let origin:NASWorkFilesButton.Origin
    let close:()->Void
    @State private var locations:[NASFileLocation]=[]
    @State private var issue:String?
    var body:some View {
        Group {
            if let issue {
                ContentUnavailableView("暂时无法打开作品文件",systemImage:"folder.badge.questionmark",description:Text(issue))
            } else if locations.count == 1, let location=locations.first {
                NASFolderContents(location:location,folder:location.root,close:close,isTop:true)
            } else if !locations.isEmpty {
                AppList {
                    ForEach(locations) { location in
                        NavigationLink {
                            NASFolderContents(location:location,folder:location.root,close:close)
                        } label: {
                            Label(location.root == .root ? location.source.name : location.root.string,systemImage:"folder")
                        }
                    }
                }
            } else { ProgressView("正在查找作品位置…") }
        }
        .appPageBackground().appNavigationColors()
        .task {
            do { locations=try resolve() }
            catch { issue=NetworkLibraryService.message(for:error) }
        }
    }

    @MainActor private func resolve() throws -> [NASFileLocation] {
        let network=NetworkLibraryService.shared
        switch origin {
        case .indexed(let source,let entry):
            guard NASCatalog.shared.source(for:entry) == source else { throw NetworkLibraryError.changedDuringOperation }
            return [try NASFileLocation(source,entry.folder,entry)]
        case .manual(let source,let folder):
            return [try NASFileLocation(source,folder,nil)]
        case .imported(let work,let store):
            guard let source=network.sources.first(where:{$0.librarySourceID == work.sourceID && $0.enabled}),
                  let repo=store.repository, try repo.work(id:work.id)?.folderPath == work.folderPath else {
                throw NetworkLibraryError.unavailable
            }
            let indexed=NASCatalog.shared.works.filter { $0.sourceID == source.id && $0.revision == source.revision }
            let roots:[ResourcePath]
            if let reference=try network.fileReference(work) {
                guard reference.sourceID == source.id else { throw NetworkLibraryError.changedDuringOperation }
                roots=[reference.root]
            } else {
                let paths=try repo.tracks(workID:work.id).compactMap { track -> ResourcePath? in
                    guard let ref=try network.resource(for:track.id), ref.sourceID == source.id else { return nil }
                    return ref.path
                }
                roots=try NASImportInventory.roots(for:paths,indexed:indexed.map(\.folder))
            }
            guard !roots.isEmpty else { throw NetworkLibraryError.unavailable }
            return try roots.map { path in
                try NASFileLocation(source,path,indexed.first { $0.folder == path })
            }
        }
    }
}

private struct NASFolderContents:View {
    let location:NASFileLocation
    let folder:ResourcePath
    let close:()->Void
    var isTop=false
    @ObservedObject private var network=NetworkLibraryService.shared
    @State private var entries:[ResourceEntry]=[]
    @State private var loading=true
    @State private var issue:String?
    @State private var refresh=UUID()
    @State private var search=""
    @State private var showingIndex=false
    @State private var index:NASFileIndex?
    @State private var flat=false
    @State private var kind:NASFileIndex.Kind?
    @State private var descendants:[ResourcePath]?
    @State private var expanding=false
    private var searching:Bool { !search.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty }
    private var snapshot:[ResourcePath] { descendants ?? location.inventory }

    private func label(_ kind:NASFileIndex.Kind) -> LocalizedStringKey {
        switch kind {
        case .audio: return "音频"
        case .art: return "插图"
        case .document: return "台本与文档"
        case .movie: return "视频"
        case .other: return "其他"
        }
    }

    private func chip(_ title: LocalizedStringKey, count:Int?, active:Bool, id:String, action:@escaping ()->Void) -> some View {
        Button(action:action) {
            HStack(spacing:5) {
                Text(title)
                if let count { Text(verbatim:String(count)).monospacedDigit().font(.caption) }
            }
            .font(.subheadline.weight(.medium)).padding(.horizontal,13).frame(minHeight:36)
            .background(Capsule().fill(AppTheme.primaryText.opacity(active ? 0.14 : 0.045)))
            .overlay(Capsule().stroke(AppTheme.primaryText.opacity(active ? 0.5 : 0.08)))
            .foregroundStyle(AppTheme.primaryText)
        }
        .buttonStyle(.plain).accessibilityIdentifier("nasFilter-"+id)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private var filters:some View {
        ScrollView(.horizontal,showsIndicators:false) {
            HStack(spacing:8) {
                chip("目录",count:nil,active:!flat && !searching,id:"folders") {
                    search=""; kind=nil; flat=false
                }
                chip("全部文件",count:index?.files.count,active:(flat || searching) && kind == nil,id:"all") {
                    flat=true; kind=nil
                }
                ForEach(NASFileIndex.Kind.allCases,id:\.self) { value in
                    let n=index?.counts[value] ?? 0
                    if n>0 || value == kind {
                        chip(label(value),count:n,active:kind == value,id:value.rawValue) { flat=true; kind=value }
                    }
                }
            }.padding(.vertical,4)
        }
    }

    @ViewBuilder private var fileList: some View {
        if flat || searching {
            let results = index?.filtered(search,kind:kind) ?? []
            Section {
                ForEach(results,id:\.entry.path) { file in
                    NASFileLink(source:location.source,entry:file.entry,context:file.parent)
                }
                if results.isEmpty && !loading {
                    Text("没有匹配的文件").foregroundStyle(.secondary)
                    Button("清除筛选"){ search="";kind=nil;flat=true }
                }
            } header: {
                Text("\(results.count) 个文件")
            } footer: {
                Text(snapshot.isEmpty ? "目前仅列出本层文件。" : "包含子文件夹的已索引文件。只在打开文件时读取内容。")
            }
        } else {
            Section {
                ForEach(entries,id:\.path) { entry in
                    if entry.metadata.isDirectory {
                        NavigationLink {
                            NASFolderContents(location:location,folder:entry.path,close:close)
                                .navigationTitle(entry.path.components.last ?? "作品文件")
                        } label: {
                            HStack {
                                Label(entry.path.components.last ?? "",systemImage:"folder")
                                Spacer()
                                if let n=index?.folderCounts[entry.path] {
                                    Text("\(n) 个文件").font(.caption).foregroundStyle(AppTheme.secondaryText)
                                }
                            }
                        }.accessibilityIdentifier("nasSubfolder-" + entry.path.string)
                    } else {
                        NASFileLink(source:location.source,entry:entry)
                    }
                }
                if entries.isEmpty && !loading && issue == nil { Text("当前目录为空").foregroundStyle(.secondary) }
            } header: { Text("文件与文件夹 · \(entries.count)") }
        }
    }

    var body:some View {
        AppList {
            Section {
                VStack(alignment:.leading,spacing:7) {
                    HStack {
                        Text(folder == .root ? location.source.name : folder.string)
                            .font(.caption).lineLimit(2).truncationMode(.middle).textSelection(.enabled)
                            .foregroundStyle(AppTheme.secondaryText)
                        Spacer()
                        if loading { ProgressView().controlSize(.small) }
                        Button { refresh=UUID() } label: { Image(systemName:"arrow.clockwise").frame(width:36,height:36) }
                            .buttonStyle(.plain).accessibilityLabel("刷新本层").disabled(loading || expanding)
                    }
                    filters
                    if let issue { Text(issue).font(.footnote).foregroundStyle(.secondary) }
                    if showingIndex && !loading { Text("上次索引 · 连接来源后可查看原文件").font(.caption).foregroundStyle(.secondary) }
                }
                if (flat || searching) && !showingIndex && folder != .root && entries.contains(where:\.metadata.isDirectory) {
                    if expanding { ProgressView("正在查看子文件夹…") }
                    else {
                        Button(snapshot.isEmpty ? "列出子文件夹内的文件" : "刷新含子文件夹的清单",systemImage:"folder.badge.gearshape") {
                            expanding=true
                        }.disabled(loading).accessibilityIdentifier("nasRefreshSubtree")
                    }
                }
            }
            fileList
        }
        .appPageBackground().appNavigationColors()
        .toolbar {
            if !isTop {
                ToolbarItem(placement:.topBarTrailing) {
                    Button("完成",action:close).accessibilityIdentifier("nasFilesClose")
                }
            }
        }
        .searchable(text:$search,prompt:snapshot.isEmpty ? "搜索当前文件夹" : "搜索文件名或子文件夹")
        .task(id:refresh) { await load() }
        .task(id:expanding) { if expanding { await expand() } }
    }

    @MainActor private func expand() async {
        defer { expanding=false }
        let current=folder, root=location.root
        do {
            let adapter=try await network.catalogAdapter(for:location.source)
            let result=try await NASFolderListing.scan(adapter:adapter,root:current,singleWork:true,
                supported:NetworkLibraryService.supportedAudio,budget:.shared)
            let listing=try await Task.detached(priority:.utility) {
                let paths=try result.folders.flatMap { row in
                    try row.audio + (row.otherFiles ?? []).map {
                        try ResourcePath((current.components + $0.components).joined(separator:"/"))
                    }
                }
                return (paths,try NASFileIndex(paths:paths,directory:current,root:root))
            }.value
            try Task.checkCancellation()
            guard network.sources.contains(location.source) else { throw NetworkLibraryError.changedDuringOperation }
            descendants=listing.0; index=listing.1; issue=nil
        } catch { if !Task.isCancelled { issue=NetworkLibraryService.message(for:error) } }
    }


    @MainActor private func load() async {
        let token=refresh
        loading=true
        issue=nil
        defer { if token == refresh { loading=false } }
        do {
            guard network.sources.contains(location.source) else { throw NetworkLibraryError.changedDuringOperation }
            if entries.isEmpty, !location.inventory.isEmpty {
                let snapshot=self.snapshot, root=location.root, current=folder
                let cached = try await Task.detached(priority:.userInitiated) {
                    (try NASImportInventory.cachedChildren(snapshot,in:current,below:root),
                     try NASFileIndex(paths:snapshot,directory:current,root:root))
                }.value
                try Task.checkCancellation()
                guard token == refresh else { return }
                entries=cached.0; index=cached.1
                showingIndex = !entries.isEmpty
            }
            let adapter=try await network.catalogAdapter(for:location.source)
            let values=try await adapter.listChildren(at:folder)
            let root=location.root, current=folder, paths=self.snapshot
            let rows=try await Task.detached(priority:.userInitiated) {
                (try NASImportInventory.children(values,in:current,below:root),
                 try NASFileIndex(paths:paths,directory:current,root:root,live:values))
            }.value
            try Task.checkCancellation()
            guard token == refresh, network.sources.contains(location.source) else { throw NetworkLibraryError.changedDuringOperation }
            entries=rows.0; index=rows.1
            showingIndex=false
        } catch {
            if !Task.isCancelled && token == refresh {
                if !network.sources.contains(location.source) { entries=[]; index=nil }
                showingIndex = !entries.isEmpty
                issue=NetworkLibraryService.message(for:error)
            }
        }
    }
}

struct NASFileLink:View {
    let source:NetworkLibrarySource
    let entry:ResourceEntry
    var context:String = ""
    @State private var open=false
    private var name:String { entry.path.components.last ?? "" }
    private var icon:String {
        let ext=(name as NSString).pathExtension.lowercased()
        if NetworkLibraryService.supportedAudio.contains(ext) { return "waveform" }
        if NASTemporaryPreview.textTypes.contains(ext) { return "doc.text" }
        if ["zip","rar","7z","tar","gz"].contains(ext) { return "doc.zipper" }
        if let kind=WorkAttachmentFinder.kind(forExtension:ext) { return kind.iconName }
        return "doc"
    }
    var body:some View {
        Button { open=true } label: {
            Label {
                VStack(alignment:.leading,spacing:4) {
                    Text(name).multilineTextAlignment(.leading).foregroundStyle(AppTheme.primaryText)
                    if !context.isEmpty {
                        Text(context).lineLimit(2).truncationMode(.middle).font(.caption)
                            .foregroundStyle(AppTheme.secondaryText)
                    }
                    if let size=entry.metadata.size {
                        Text(ByteCountFormatter.string(fromByteCount:size,countStyle:.file))
                            .font(.caption).foregroundStyle(AppTheme.secondaryText)
                    }
                }
            } icon: { Image(systemName:icon) }
        }
        .accessibilityIdentifier("nasFile-" + entry.path.string)
        .sheet(isPresented:$open) { NASTemporaryPreview(source:source,entry:entry) }
    }
}

struct NASTemporaryPreview: View {
    static let textTypes:Set<String>=["txt","md","markdown","vtt","srt","lrc","ass","ssa","csv","tsv","cue","json","log","nfo","yml"]
    let source:NetworkLibrarySource
    let entry:ResourceEntry
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var network=NetworkLibraryService.shared
    var attachmentID: Int64? = nil
    var readingPositions: ReadingPositionRepository? = nil
    @State private var knownSize:Int64?
    @State private var local:URL?
    @State private var total:Int64=0
    @State private var received:Int64=0
    @State private var issue:String?
    @State private var started=false
    @State private var attempt=0
    @State private var task:Task<Void,Never>?
    private var name:String { entry.path.components.last ?? "附件" }

    var body:some View {
        NavigationStack {
            Group {
                if let url=local {
                    if Self.textTypes.contains(url.pathExtension.lowercased()) {
                        WorkAttachmentTextView(url:url,attachmentID:attachmentID,readingPositions:readingPositions)
                    } else if url.pathExtension.lowercased() == "pdf" {
                        WorkAttachmentPDFReader(url:url,attachmentID:attachmentID,repository:readingPositions)
                    } else if MediaExtensions.image.contains(url.pathExtension.lowercased()), url.pathExtension.lowercased() != "gif" {
                        NASIllustration(url: url)
                    } else if QLPreviewController.canPreview(url as NSURL) {
                        WorkAttachmentQuickLook(url:url)
                    } else {
                        ContentUnavailableView("系统无法预览此格式",systemImage:"doc",
                            description:Text("点右上角分享，可存储到「文件」或用其他应用打开。"))
                    }
                } else {
                    VStack(spacing:18) {
                        if let issue { Text(issue).font(.callout).multilineTextAlignment(.center) }
                        if task != nil {
                            if total > 0 {
                                ProgressView(value:Double(received),total:Double(total)) { Text("正在读取原文件…") }
                            } else { ProgressView("正在连接来源…") }
                            Button("取消下载") { cancel(); dismiss() }
                        } else {
                            Text(name).lineLimit(3)
                            if let size=knownSize ?? entry.metadata.size {
                                Text(ByteCountFormatter.string(fromByteCount:size,countStyle:.file)).font(.footnote)
                            }
                            Button(issue == nil ? "临时下载并打开" : "重新读取") { begin() }
                                .buttonStyle(.bordered)
                        }
                    }.padding()
                }
            }.navigationTitle(name).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction) { Button("完成") { cancel(); dismiss() }.accessibilityIdentifier("nasPreviewClose") }
                if let local {
                    ToolbarItem(placement:.topBarTrailing) {
                        ShareLink(item:local) { Image(systemName:"square.and.arrow.up") }
                            .accessibilityLabel("分享文件").accessibilityIdentifier("shareNASFile")
                    }
                }
            }
        }
        .task {
            guard !started else { return }
            if entry.metadata.size == nil {
                do {
                    let adapter=try await network.catalogAdapter(for:source)
                    let latest=try await adapter.metadata(at:entry.path)
                    try Task.checkCancellation()
                    guard !latest.isDirectory, network.sources.contains(source), !started else { return }
                    knownSize=latest.size
                } catch { if !Task.isCancelled && !started { issue=NetworkLibraryService.message(for:error) };return }
            }
            if !started, let n=knownSize ?? entry.metadata.size, n <= 32 * 1024 * 1024 { begin() }
        }
        .onDisappear {
            cancel()
            if let local { try? FileManager.default.removeItem(at:local.deletingLastPathComponent()) }
            local=nil
        }
    }

    private func cancel() { attempt += 1; task?.cancel(); task=nil }
    @MainActor private func begin() {
        guard task == nil else { return }
        started=true; issue=nil; received=0; total=0; attempt += 1
        let token=attempt
        task=Task { @MainActor in
            defer { if attempt == token { task=nil } }
            let base=FileManager.default.temporaryDirectory.appendingPathComponent("SimoNAS-"+UUID().uuidString,isDirectory:true)
            var retained=false
            defer { if !retained { try? FileManager.default.removeItem(at:base) } }
            do {
                let adapter=try await network.catalogAdapter(for:source)
                let dest=base.appendingPathComponent(name,isDirectory:false)
                guard dest.deletingLastPathComponent().standardizedFileURL == base.standardizedFileURL,
                      dest.lastPathComponent == name else { throw ResourceAccessError.invalidPath("Unsafe preview path") }
                try FileManager.default.createDirectory(at:base,withIntermediateDirectories:false)
                try await TemporaryResourceCopy.write(from:adapter,path:entry.path,to:dest,
                    expectedRevision:entry.metadata.revision) { done,count in
                    try await update(done,count,token)
                }
                try Task.checkCancellation()
                guard token == attempt,network.sources.contains(source) else { throw NetworkLibraryError.changedDuringOperation }
                retained=true; local=dest
            } catch {
                guard !Task.isCancelled, token == attempt else { return }
                if case ResourceAccessError.resourceChanged = error {
                    issue="文件已更新，请返回并刷新本层后再打开。"
                } else { issue=NetworkLibraryService.message(for:error) }
            }
        }
    }
    @MainActor private func update(_ bytes:Int64,_ size:Int64,_ token:Int) throws {
        guard token == attempt,network.sources.contains(source) else { throw NetworkLibraryError.changedDuringOperation }
        received=bytes; total=size
    }
}


/// Render static artwork directly, with a bounded decode separate from the
/// cover cache. The share action still uses the untouched full-size file.
private struct NASIllustration: View {
    let url: URL
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        Group {
            if let image {
                NASImageScrollView(image: image)
                    .accessibilityIdentifier("nasIllustration")
            } else if failed {
                if QLPreviewController.canPreview(url as NSURL) {
                    WorkAttachmentQuickLook(url: url)
                } else {
                    ContentUnavailableView("系统无法预览此格式", systemImage: "photo",
                        description: Text("点右上角分享，可存储到「文件」或用其他应用打开。"))
                }
            } else {
                ProgressView("正在读取原文件…")
            }
        }
        .task(id: url) {
            let file = url
            let pixels = await Task.detached(priority: .userInitiated) { () -> CGImage? in
                let options: [CFString: Any] = [
                    kCGImageSourceCreateThumbnailFromImageAlways: true,
                    kCGImageSourceCreateThumbnailWithTransform: true,
                    kCGImageSourceShouldCacheImmediately: true,
                    kCGImageSourceThumbnailMaxPixelSize: 3072
                ]
                guard let source = CGImageSourceCreateWithURL(file as CFURL, nil) else { return nil }
                return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
            }.value
            guard !Task.isCancelled else { return }
            if let pixels { image = UIImage(cgImage: pixels) } else { failed = true }
        }
    }
}

private struct NASImageScrollView: UIViewRepresentable {
    let image: UIImage

    func makeUIView(context: Context) -> Canvas { Canvas(image: image) }
    func updateUIView(_ view: Canvas, context: Context) {}

    final class Canvas: UIScrollView, UIScrollViewDelegate {
        private let picture: UIImageView
        private var viewport = CGSize.zero

        init(image: UIImage) {
            picture = UIImageView(image: image)
            super.init(frame: .zero)
            delegate = self
            contentInsetAdjustmentBehavior = .never
            showsVerticalScrollIndicator = false
            showsHorizontalScrollIndicator = false
            picture.contentMode = .scaleAspectFit
            picture.isAccessibilityElement = true
            picture.accessibilityLabel = L10n.text("图片")
            picture.accessibilityIdentifier = "nasIllustrationImage"
            addSubview(picture)
            let zoom = UITapGestureRecognizer(target: self, action: #selector(toggleZoom(_:)))
            zoom.numberOfTapsRequired = 2
            addGestureRecognizer(zoom)
        }
        required init?(coder: NSCoder) { nil }
        override func layoutSubviews() {
            super.layoutSubviews()
            guard viewport != bounds.size, bounds.width > 0, bounds.height > 0, let size = picture.image?.size else { return }
            viewport = bounds.size
            minimumZoomScale = 1
            maximumZoomScale = 6
            zoomScale = 1
            let scale = min(bounds.width / size.width, bounds.height / size.height)
            picture.frame = CGRect(origin: .zero, size: CGSize(width: size.width * scale, height: size.height * scale))
            contentSize = picture.bounds.size
            scrollViewDidZoom(self)
            contentOffset = CGPoint(x: -contentInset.left, y: -contentInset.top)
        }
        func viewForZooming(in scrollView: UIScrollView) -> UIView? { picture }
        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            let dx = max(0, (bounds.width - picture.frame.width) / 2)
            let dy = max(0, (bounds.height - picture.frame.height) / 2)
            contentInset = UIEdgeInsets(top: dy, left: dx, bottom: dy, right: dx)
        }
        @objc private func toggleZoom(_ gesture: UITapGestureRecognizer) {
            if zoomScale > 1 { setZoomScale(1, animated: true); return }
            let point = gesture.location(in: picture)
            let w = bounds.width / 2.5, h = bounds.height / 2.5
            zoom(to: CGRect(x: point.x - w / 2, y: point.y - h / 2, width: w, height: h), animated: true)
        }
    }
}
