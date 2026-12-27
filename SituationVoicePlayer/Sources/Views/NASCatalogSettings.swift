import SwiftUI
import ResourceAccessCore

struct NASCatalogSettings: View {
    let sourceID: UUID
    @ObservedObject var store: LibraryStore
    @ObservedObject private var network = NetworkLibraryService.shared
    @ObservedObject private var catalog = NASCatalog.shared
    @ObservedObject private var account = DLsiteAccount.shared
    @State private var message: String?
    private struct Removal {
        let source: NetworkLibrarySource
        let scope: NASCatalogScope?
    }
    @State private var removal: Removal?
    @State private var grant: NetworkLibrarySource?
    @State private var task: Task<Void,Never>?

    private var source: NetworkLibrarySource? { network.sources.first { $0.id == sourceID && $0.enabled } }
    private var working: Bool { catalog.busy.contains(sourceID) }
    private var scopes: [NASCatalogScope] { catalog.scopes.filter { $0.sourceID == sourceID } }

    private func configure(_ scope:NASCatalogScope,_ source:NetworkLibrarySource,
                           linked:Bool? = nil,automatic:Bool? = nil) {
        do { try catalog.configure(scope,source:source,linked:linked,automatic:automatic) }
        catch { message = NASCatalog.message(error) }
    }

    private func refresh(_ scope:NASCatalogScope,_ source:NetworkLibrarySource,_ mode:NASScanMode) {
        task = Task {
            defer { task = nil }
            do { try await catalog.scan(source:source,root:scope.root,singleWork:scope.singleWork,mode:mode) }
            catch { if !Task.isCancelled { message = NASCatalog.message(error) } }
        }
    }

    var body: some View {
        AppList {
            if let source {
                Section {
                    NavigationLink { NetworkImportView(source:source,store:store) } label: {
                        Label("手动导入音轨或文件夹",systemImage:"music.note.list")
                    }.accessibilityIdentifier("nasImportTracks")
                } footer: {
                    Text("手动导入仍可选择个人音声或社团作品。目录索引不会自动入库。")
                }
                NASBatchUpdateButton(store:store,sourceID:sourceID).disabled(working)
                if catalog.unreadable.contains(sourceID) {
                    Section {
                        Text(NASCatalogError.damaged.localizedDescription)
                        Button("移除损坏的索引") { removal = Removal(source:source,scope:nil) }
                    }
                } else {
                    Section {
                        NavigationLink { NASFolderPicker(source:source) } label: {
                            Label("选择要显示的文件夹",systemImage:"folder.badge.plus")
                        }.disabled(working).accessibilityIdentifier("nasPickScope")
                        if working {
                            ProgressView(catalog.progress[sourceID] ?? "正在更新作品目录…")
                            if let task { Button("取消刷新") { task.cancel() } }
                        }
                    } header: { Text("作品目录") } footer: {
                        Text("默认手动检查。可按合集开启自动检查，离线时保留上一次成功的索引。更改连接或停用后需重新选择。")
                    }
                    ForEach(scopes) { scope in
                        Section {
                            VStack(alignment:.leading,spacing:5) {
                                Text(scope.root == .root ? source.name : scope.root.string)
                                Text("\(scope.entries.count) 部 · \(scope.partial == true ? "首次快查" : "索引建立或重建于") \(scope.updated.formatted(date:.numeric,time:.shortened))")
                                    .font(.caption).foregroundStyle(AppTheme.secondaryText)
                                let pending = scope.entries.filter { $0.trackCheck == .pending }.count
                                let empty = scope.entries.filter { $0.trackCheck == .empty }.count
                                if pending > 0 || empty > 0 {
                                    Text("待核对音轨 \(pending) 部 · 未找到支持的音轨 \(empty) 部")
                                        .font(.caption).foregroundStyle(AppTheme.secondaryText)
                                        .accessibilityIdentifier("nasPendingCount")
                                }
                                if let date = scope.checkedAt, let count = scope.addedCount {
                                    Text("\(scope.lastPaidOnly == true ? "已购快查" : "检查新增") \(date.formatted(date:.numeric,time:.shortened)) · 新增 \(count) 部")
                                        .font(.caption).foregroundStyle(AppTheme.secondaryText)
                                        .accessibilityIdentifier("nasLastCheck")
                                }
                                if scope.needsVerification == true {
                                    Text("部分旧文件夹未找到，已保留原记录。请完整刷新以核对。").font(.caption).foregroundStyle(.orange)
                                } else if catalog.isStale(scope) {
                                    Text("保留了上次索引，建议完整刷新。").font(.caption).foregroundStyle(.orange)
                                }
                                if scope.unsupported + scope.emptyFiles > 0 {
                                    Text("本次跳过不支持的格式 \(scope.unsupported) 个，空音频 \(scope.emptyFiles) 个。")
                                        .font(.caption).foregroundStyle(AppTheme.secondaryText)
                                }
                            }
                            Toggle("自动关联 DLsite 已购",isOn:Binding(
                                get:{ scope.linked }, set:{ configure(scope,source,linked:$0) }
                            )).disabled(working).accessibilityIdentifier("nasMatchPurchases")
                            if !scope.singleWork {
                                Toggle("打开作品目录时检查新增",isOn:Binding(
                                    get:{ scope.automatic }, set:{ configure(scope,source,automatic:$0) }
                                )).disabled(working || (scope.partial == true && !scope.linked)).accessibilityIdentifier("nasAutoCheck")
                                Button(scope.partial == true ? "检查新增并补齐其他作品" : "检查新增作品",systemImage:"folder.badge.plus") {
                                    refresh(scope,source,.additions)
                                }.disabled(working).accessibilityIdentifier("nasCheckAdditions")
                                if scope.linked && !account.purchases.isEmpty {
                                    Button("只检查已购新作",systemImage:"bag") {
                                        refresh(scope,source,.purchased)
                                    }.disabled(working).accessibilityIdentifier("nasCheckPurchased")
                                }
                            }
                            Button("完整刷新",systemImage:"arrow.clockwise") {
                                refresh(scope,source,.full)
                            }.disabled(working).accessibilityIdentifier("nasRefreshScope")
                            if catalog.canManage(source) && !scope.singleWork {
                                NavigationLink("管理作品文件夹") {
                                    NASFolderManagement(source:source,scopeID:scope.id)
                                }.disabled(working || catalog.isStale(scope))
                            }
                            Button("移除目录索引",role:.destructive) { removal = Removal(source:source,scope:scope) }.disabled(working)
                        } header: { Text(scope.singleWork ? "单部作品" : "作品文件夹合集") } footer: {
                            VStack(alignment:.leading,spacing:5) {
                                Text("按完整作品编号匹配本机已购清单。关闭后，未入库的 NAS 作品独立显示，已入库关联和按编号保存的收藏不变。")
                                if !scope.singleWork {
                                    Text("检查新增会跳过已收录目录，本层新 RJ 作品在打开时核对。完整刷新会逐层检查所有文件，包括旧作品的新音轨、插图和台本。")
                                    if scope.partial == true {
                                        Text("当前仅快查已购。点「检查新增并补齐其他作品」可扩大到整个合集。在此之前，自动检查也只查已购。")
                                    }
                                    if scope.automatic { Text("本次运行中最多每 15 分钟自动检查一次，仅在打开作品目录时读取。") }
                                    if scope.linked {
                                        Text(account.purchases.isEmpty ? "同步或导入 DLsite 已购清单后可快查。" : "已购快查按下一层文件夹名中的唯一 RJ 号匹配，打开作品详情时再核对音轨。")
                                    }
                                }
                            }
                        }
                    }
                    Section {
                        Toggle("允许管理文件",isOn:Binding(
                            get:{ catalog.canManage(source) },
                            set:{ if $0 { grant = source } else { catalog.setManagement(false,for:source) } }
                        )).disabled(working).accessibilityIdentifier("nasAllowManagement")
                    } header: { Text("管理权限") } footer: {
                        Text("默认只读。本次运行中允许对未关联的作品文件夹单独确认改名，保留 RJ 号，不会覆盖同名位置。修改来源或重启后恢复只读。实际权限由服务器决定。")
                    }
                }
            } else {
                Text("来源已停用或需要重新连接。")
            }
        }
        .appPageBackground().appNavigationColors().navigationTitle(source?.name ?? "网络来源")
        .navigationBarTitleDisplayMode(.inline)
        .alert("允许管理此来源的文件夹？",isPresented:Binding(get:{ grant != nil },
            set:{ if !$0 { grant = nil } }),presenting:grant) { selected in
            Button("取消",role:.cancel) {}
            Button("允许管理") { catalog.setManagement(true,for:selected) }
        } message:{ selected in Text("\(selected.name)\n改名会影响其他应用使用的路径。每次改名前仍需核对目录和新名称。") }
        .alert("移除本机目录索引？",isPresented:Binding(get:{ removal != nil },
            set:{ if !$0 { removal = nil } }),presenting:removal) { selected in
            Button("取消",role:.cancel) {}
            Button("移除索引",role:.destructive) {
                do { try catalog.forget(selected.scope,source:selected.source) }
                catch { message = NASCatalog.message(error) }
            }
        } message: { _ in Text("只移除厮磨的索引。NAS 文件和已经加入媒体库的作品都将保留。") }
        .alert("未能更新目录",isPresented:Binding(get:{ message != nil },set:{ if !$0 { message = nil } })) {
            Button("好",role:.cancel) {}
        } message: { Text(message ?? "") }
    }
}

private struct NASFolderPicker: View {
    let source: NetworkLibrarySource
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var catalog = NASCatalog.shared
    @ObservedObject private var account = DLsiteAccount.shared
    @State private var folder = ResourcePath.root
    @State private var children: [ResourcePath] = []
    @State private var preview: NASFolderListing.DirectoryPreview?
    @State private var loading = true
    @State private var failure: String?
    @State private var single = false
    @State private var linked = true
    @State private var paidOnly = false
    @State private var confirmation = false
    @State private var scan: Task<Void,Never>?
    @State private var generation = UUID()

    private var name: String { folder == .root ? source.name : folder.string }
    var body: some View {
        AppList {
            Section {
                if folder != .root {
                    Button("返回上级",systemImage:"arrow.up") {
                        pick((try? ResourcePath(folder.components.dropLast().joined(separator:"/"))) ?? .root)
                    }.disabled(scan != nil)
                }
                Text(name).font(.subheadline).foregroundStyle(AppTheme.secondaryText)
                if loading { ProgressView("正在读取目录…") }
                if let failure {
                    Text(failure).foregroundStyle(.secondary)
                    Button("重新读取") { pick(folder) }
                }
            } footer: {
                Text("浏览时只列出当前层的文件夹。打开作品目录后，仍需手动选择要加入媒体库的作品。")
            }
            if !loading && failure == nil {
                Section {
                    if let scan {
                        ProgressView(catalog.progress[source.id] ?? (paidOnly ? "正在匹配已购作品…" : "正在建立索引…"))
                        Button("取消") { scan.cancel() }
                    } else {
                        Toggle("自动关联 DLsite 已购",isOn:$linked).accessibilityIdentifier("nasInitialMatch")
                        if linked && !account.purchases.isEmpty {
                            Button("快速索引已购作品") { single = false; paidOnly = true; confirmation = true }
                                .accessibilityIdentifier("nasIndexPurchased")
                        }
                        Button("将当前目录作为作品合集") { single = false; paidOnly = false; confirmation = true }
                            .accessibilityIdentifier("nasIndexCollection")
                        Button("将当前目录作为一部作品") { single = true; paidOnly = false; confirmation = true }
                            .accessibilityIdentifier("nasIndexWork")
                    }
                } footer: {
                    VStack(alignment:.leading,spacing:5) {
                        Text("合集会先识别本层的 RJ 文件夹，打开作品再核对内容。单部作品会保留各套音频。插图、台本及其他格式都可在「作品文件」中浏览。")
                        if linked {
                            Text(account.purchases.isEmpty ? "有本机已购清单后，会按完整作品编号自动匹配。" : "快查按本层文件夹名里的唯一 RJ 号匹配已购。打开作品详情时再核对音轨。")
                        }
                    }
                }
                Section {
                    ForEach(children,id:\.self) { path in
                        Button { pick(path) } label: {
                            HStack {
                                Label(path.components.last ?? path.string,systemImage:"folder")
                                Spacer()
                                Image(systemName:"chevron.right").font(.caption).foregroundStyle(AppTheme.secondaryText)
                            }
                        }.disabled(scan != nil)
                    }
                    if children.isEmpty { Text("没有可浏览的子文件夹").foregroundStyle(AppTheme.secondaryText) }
                } header: { Text("子文件夹") }
            }
        }
        .appPageBackground().appNavigationColors().navigationTitle("选择文件夹").navigationBarTitleDisplayMode(.inline)
        .task(id:generation) { await list() }
        .onDisappear { scan?.cancel() }
        .alert("为这个范围建立索引？",isPresented:$confirmation) {
            Button("取消",role:.cancel) {}
            Button("建立索引") {
                scan = Task {
                    defer { scan = nil }
                    do {
                        try await catalog.scan(source:source,root:folder,singleWork:single,mode:paidOnly ? .purchased : (single ? .full : .discover),linkPurchases:linked,preview:paidOnly ? preview : nil)
                        if !Task.isCancelled { dismiss() }
                    } catch { if !Task.isCancelled { failure = NASCatalog.message(error) } }
                }
            }
        } message: {
            Text(paidOnly ? "\(name)\n只按本层文件夹名匹配已购，保留已有记录。打开详情时再读取该作品的音轨列表，不下载音频，不修改文件。" : "\(name)\n读取此目录及子目录的文件名和基本信息，不下载音频，也不修改文件。")
        }
    }
    private func pick(_ path:ResourcePath) {
        loading = true; preview = nil; children = []; failure = nil; folder = path; generation = UUID()
    }
    private func list() async {
        let token = generation
        defer { if token == generation { loading = false } }
        do {
            guard NetworkLibraryService.shared.sources.contains(source) else { throw NetworkLibraryError.changedDuringOperation }
            let adapter = try await NetworkLibraryService.shared.catalogAdapter(for:source)
            let listing = try await NASFolderListing.preview(adapter:adapter,root:folder)
            try Task.checkCancellation()
            guard token == generation, NetworkLibraryService.shared.sources.contains(source) else { throw NetworkLibraryError.changedDuringOperation }
            preview = listing
            children = listing.children
        } catch { if token == generation && !Task.isCancelled { failure = NASCatalog.message(error) } }
    }
}

private struct NASFolderManagement: View {
    let source: NetworkLibrarySource
    let scopeID: String
    @ObservedObject private var catalog = NASCatalog.shared
    @State private var editing: NASIndexedWork?
    @State private var newName = ""
    @State private var confirming: NASIndexedWork?
    @State private var message: String?
    private var scope: NASCatalogScope? { catalog.scopes.first { $0.id == scopeID } }
    var body: some View {
        AppList {
            if let scope, catalog.canManage(source), !catalog.isStale(scope) {
                Section {
                    ForEach(scope.entries.filter { $0.folder != scope.root && $0.hasTracks }) { item in
                        Button {
                            newName = item.folder.components.last ?? ""
                            editing = item
                        } label: {
                            Label(item.folder.string,systemImage:"folder")
                        }.disabled(catalog.busy.contains(source.id))
                    }
                } footer: { Text("只列出已核对音轨的文件夹，仅能改名。存在已导入音轨或关联来源的目录会被保护。") }
            } else { Text("请返回并刷新目录，确认管理权限。") }
        }
        .appPageBackground().appNavigationColors().navigationTitle("作品文件夹").navigationBarTitleDisplayMode(.inline)
        .alert("重命名文件夹",isPresented:Binding(get:{ editing != nil },set:{ if !$0 { editing = nil } }),presenting:editing) { item in
            TextField("新名称",text:$newName)
            Button("取消",role:.cancel) {}
            Button("下一步") { confirming = item }
        } message: { item in Text(item.folder.string) }
        .confirmationDialog("确认更新 NAS 文件夹名称？",isPresented:Binding(get:{ confirming != nil },
            set:{ if !$0 { confirming = nil } }),titleVisibility:.visible,presenting:confirming) { item in
            Button("确认改名") {
                let name = newName
                Task {
                    do { try await catalog.rename(item,to:name) }
                    catch { message = NASCatalog.message(error) }
                }
            }
            Button("取消",role:.cancel) {}
        } message: { item in
            Text("\(source.name) / \(item.folder.string)\n→ \(newName)\n内含 \(item.paths.count) 条可识别音轨。改名会改变整个文件夹的位置。")
        }
        .alert("未能确认改名",isPresented:Binding(get:{ message != nil },set:{ if !$0 { message = nil } })) {
            Button("好",role:.cancel) {}
        } message: { Text(message ?? "") }
    }
}
