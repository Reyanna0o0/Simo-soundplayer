import SwiftUI

/// Keep only the selected identity across navigation. Never show a cached
/// purchase after sign out or reuse the snapshot which caused a push.
struct CatalogDetail: View {
    let key:String
    let start:CatalogScope
    @EnvironmentObject private var store:LibraryStore
    @State private var favorites=false
    @State private var link=false
    @State private var candidate:NASIndexedWork?
    @State private var versions:NASIndexedWork?
    @State private var failure:String?
    @State private var adding:Task<Void,Never>?
    var body:some View {
        Group {
            if let item=store.catalog.byKey[key] {
                if item.members.count == 1, let work=item.members.first {
                    WorkDetailView(work:work,store:store)
                } else {
                    details(item)
                }
            } else {
                ContentUnavailableView("这条目录记录已不可用",systemImage:"books.vertical",description:Text("账号、文件位置或关联已变更，请返回目录。"))
            }
        }
        .toolbar(.visible,for:.navigationBar)
        .onDisappear { adding?.cancel() }
        .alert("无法完成操作",isPresented:Binding(get:{ failure != nil },set:{ if !$0 { failure=nil } })) {
            Button("好") { failure=nil }
        } message: { Text(failure ?? "") }
        .sheet(item:$versions) { folder in
            NASVersionSheet(folder:folder) { choice in
                versions=nil
                join(folder,mainVersion:choice)
            }
        }
        .confirmationDialog("确认导入范围",isPresented:Binding(get:{candidate != nil},set:{if !$0 {candidate=nil}}),titleVisibility:.visible,presenting:candidate) { folder in
            Button(folder.hasTracks ? "加入 \(folder.paths.count) 条音轨" : "加入作品文件") { join(folder) }
            Button("取消",role:.cancel) {}
        } message:{ folder in
            Text("所有文件都能在「作品文件」浏览。其中 \(folder.unsupportedCount) 个音频文件暂不能直接播放。\n\(folder.folder.string)")
        }
    }

    private func details(_ item:CatalogItem) -> some View {
        ScrollView {
            VStack(alignment:.leading,spacing:14) {
                CatalogCover(item:item,showNAS:true).frame(width:220,height:165)
                    .frame(maxWidth:.infinity).padding(.bottom,10)
                Text(item.work.title).font(.title3.bold()).foregroundStyle(AppTheme.primaryText)
                CatalogByline(work:item.work,start:start)
                if let code=item.work.rjCode {Text(code).font(.caption).foregroundStyle(AppTheme.secondaryText)}
                Divider()
                if let purchase = item.purchase {
                    Label("DLsite 已购",systemImage:"checkmark.circle")
                    CatalogDateRows(purchase: purchase).font(.footnote)
                    if let account = DLsiteAccount.shared.accountKey, DLsiteAccount.shared.purchases.count > 1 {
                        NavigationLink("管理作品版本") {
                            DLsiteEditionManager(accountKey: account, selected: purchase.rjCode)
                        }
                    }
                }
                if item.joined {
                    if !item.folders.isEmpty {
                        ForEach(item.folders) { folder in CatalogSourceRow(folder:folder,automatic:item.folders.count == 1) }
                    }
                    Text("同一编号在媒体库中有多条记录。选择要打开的那一份，各自保留原来的进度和播放列表。")
                        .font(.footnote).foregroundStyle(AppTheme.secondaryText)
                    ForEach(item.members) { work in
                        NavigationLink {
                            WorkDetailView(work:work,store:store)
                        } label: {
                            VStack(alignment:.leading,spacing:4) {
                                Text(work.title)
                                Text((store.sources.first{$0.id==work.sourceID}?.name ?? "媒体库") + " · " + work.mediaCountText + " · #\(work.id)")
                                    .foregroundStyle(AppTheme.secondaryText).font(.caption)
                            }.frame(maxWidth:.infinity,alignment:.leading).padding(.vertical,6)
                        }
                    }
                } else {
                    if item.inNAS {
                        if item.folders.count > 1 {Text("找到多个作品文件夹，请选择要核对或引用的位置。").font(.footnote)}
                        ForEach(item.folders) { folder in
                            CatalogSourceRow(folder:folder,automatic:item.folders.count == 1)
                            if !folder.canImport {
                                // The source row handles deferred verification and retries.
                                EmptyView()
                            } else if store.catalog.conflictingFolders.contains(folder.id) {
                                Text("此位置的音轨与另一条媒体库记录关联，请先核对编号。").font(.footnote)
                            } else if folder.paths.count > 500 {
                                Text("此目录有 \(folder.paths.count) 轨，超过单次 500 轨的上限。请在网络来源中分选子目录。").font(.footnote)
                            } else {
                                Button {
                                    if NASVersionSelection(folder.paths,folder:folder).options.count > 0 { versions=folder }
                                    else if folder.unsupportedCount>0 || !folder.hasTracks { candidate=folder }
                                    else { join(folder) }
                                } label: {
                                    Label(store.joiningEdition==key ? "正在核对音轨…" : "加入媒体库",systemImage:"plus")
                                        .frame(maxWidth:.infinity,minHeight:32)
                                }
                                .appProminentButton()
                                .disabled(store.joiningEdition != nil || NASCatalog.shared.source(for:folder)==nil)
                                .accessibilityIdentifier("catalogJoin")
                                if adding != nil { Button("取消入库") { adding?.cancel() } }
                            }
                        }
                        if item.folders.contains(where:\.hasTracks) {
                            Text("可从 NAS 播放音轨，在「作品文件」浏览插图、台本和其他文件。").font(.footnote).foregroundStyle(AppTheme.secondaryText)
                        }
                    } else {
                        Label("未匹配音频",systemImage:"waveform.slash").foregroundStyle(AppTheme.secondaryText)
                        Button {
                            do { try store.markCatalogWanted(key) } catch { failure=error.localizedDescription }
                        } label:{ Label(item.wanted ? "已标记想听" : "标记想听",systemImage:item.wanted ? "bookmark.fill":"bookmark") }
                        .accessibilityIdentifier("catalogWanted")
                    }
                    Button { link=true } label:{ Label("关联媒体库已有作品",systemImage:"link") }
                        .accessibilityIdentifier("catalogLinkExisting")
                }
            }.padding(.horizontal,24).padding(.vertical,12)
        }
        .appPageBackground().appNavigationColors().navigationTitle("作品详情").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if !item.joined {
                ToolbarItem(placement:.topBarTrailing) {
                    Button { favorites=true } label:{ Image(systemName:item.favoriteGroups.isEmpty ? "heart":"heart.fill") }
                        .accessibilityLabel("选择收藏夹").accessibilityIdentifier("catalogFavorite")
                }
            }
        }
        .porcelainSheet(isPresented:$favorites) { CatalogFavoritePicker(key:key,groups:item.favoriteGroups) }
        .porcelainSheet(isPresented:$link) { CatalogLinkSheet(key:key) }
    }

    private func join(_ folder:NASIndexedWork, mainVersion:String? = nil) {
        guard adding==nil else { return }
        adding=Task { @MainActor in
            defer { adding=nil }
            do { try await store.addCatalogEdition(key,folder:folder,mainVersion:mainVersion) }
            catch is CancellationError { }
            catch let error as CatalogError { failure=error.localizedDescription }
            catch { failure=NetworkLibraryService.message(for:error) }
        }
    }
}

private struct CatalogFavoritePicker:View {
    let key:String
    @State var groups:Set<Int64>
    @EnvironmentObject private var store:LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var message:String?
    var body:some View {
        NavigationStack {
            AppList {
                ForEach(store.favoriteGroups) { folder in
                    Button {
                        if groups.contains(folder.id) { groups.remove(folder.id) } else { groups.insert(folder.id) }
                    } label:{
                        HStack { Label(folder.name,systemImage:"folder"); Spacer(); if groups.contains(folder.id) { Image(systemName:"checkmark") } }
                    }.accessibilityIdentifier("catalogFavoriteGroup-\(folder.id)")
                }
                if let message { Text(message).foregroundStyle(.red) }
            }.navigationTitle("选择收藏夹").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction) { Button("取消"){dismiss()} }
                ToolbarItem(placement:.confirmationAction) {
                    Button("完成") {
                        do { try store.setPendingFavorites(key,groups:groups); dismiss() }
                        catch { message=error.localizedDescription }
                    }.accessibilityIdentifier("saveCatalogFavorite")
                }
            }.appPageBackground().appNavigationColors()
        }
    }
}

private struct CatalogLinkSheet: View {
    let key:String
    @EnvironmentObject private var store:LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var search=""
    @State private var proposed:WorkRecord?
    @State private var message:String?
    var body: some View {
        let records=store.collectionSnapshot.filter { work in
            work.rjCode?.isEmpty != false && store.catalog.workKeys[work.id]?.hasPrefix("local:")==true &&
            (search.isEmpty || work.title.localizedCaseInsensitiveContains(search))
        }
        NavigationStack {
            AppList {
                Section {
                    ForEach(records) { work in
                        Button { proposed=work } label: {
                            VStack(alignment:.leading) {
                                Text(work.title)
                                Text((store.sources.first { $0.id==work.sourceID }?.name ?? "")+" · "+work.mediaCountText)
                                    .font(.caption).foregroundStyle(AppTheme.secondaryText)
                            }
                        }.accessibilityIdentifier("catalogCandidate-\(work.id)")
                    }
                    if records.isEmpty { Text("暂无可关联的作品") }
                } footer:{ Text("仅列出尚无编号和关联的社团作品。编号有误时请在作品资料中更正。") }
                if let message { Text(message).foregroundStyle(.red) }
            }.searchable(text:$search,prompt:"搜索媒体库").navigationTitle("关联已有作品")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement:.cancellationAction) { Button("取消"){dismiss()} } }
            .appPageBackground().appNavigationColors()
            .confirmationDialog("确认关联这一部作品？",isPresented:Binding(get:{proposed != nil},set:{if !$0 {proposed=nil}}),titleVisibility:.visible,presenting:proposed) { work in
                Button("确认关联") {
                    do { try store.linkExisting(work.id,to:key); dismiss() }
                    catch { message=error.localizedDescription }
                }
            } message:{ work in Text("「\(work.title)」将关联到「\(store.catalog.byKey[key]?.work.title ?? key)」。只建立对应关系，保留原音轨与收听进度。") }
        }
    }
}

struct CatalogLocations:View {
    let key:String
    let workID:Int64
    @EnvironmentObject private var store:LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var removing=false
    @State private var errorMessage:String?
    var body:some View {
        AppList {
            if let item=store.catalog.byKey[key], item.members.contains(where:{$0.id==workID}) {
                if let purchase=item.purchase {
                    Section("DLsite 已购") {
                        Text(purchase.title)
                        Text(purchase.rjCode)
                        CatalogDateRows(purchase: purchase)
                        if let account = DLsiteAccount.shared.accountKey, DLsiteAccount.shared.purchases.count > 1 {
                            NavigationLink("管理作品版本") {
                                DLsiteEditionManager(accountKey: account, selected: purchase.rjCode)
                            }
                        }
                        if let circle=purchase.circle { Text(circle) }
                        if !purchase.actors.isEmpty { Text(purchase.actors.joined(separator:"、")) }
                    }
                }
                if item.inNAS {
                    Section("NAS 匹配位置") {
                        ForEach(item.folders) { folder in CatalogSourceRow(folder:folder,automatic:item.folders.count == 1) }
                    }
                }
                if store.catalogRelations.explicit[workID] != nil {
                    Button("解除手动关联",role:.destructive){ removing=true }
                }
                if let errorMessage { Text(errorMessage).foregroundStyle(.red) }
            } else { Text("关联已变化，请返回作品详情。") }
        }
        .navigationTitle("作品关联").navigationBarTitleDisplayMode(.inline).appPageBackground().appNavigationColors()
        .alert("解除关联？",isPresented:$removing) {
            Button("取消",role:.cancel) {}
            Button("解除关联",role:.destructive) {
                do {try store.unlinkExisting(workID);dismiss()}catch{errorMessage=error.localizedDescription}
            }
        } message:{Text("只解除手动建立的对应关系。保留作品、收藏、音轨和播放进度。")}
    }
}

private struct CatalogSourceRow:View {
    let folder:NASIndexedWork
    let automatic:Bool
    @EnvironmentObject private var store:LibraryStore
    @ObservedObject private var nas=NASCatalog.shared
    var body:some View {
        if let source=nas.source(for:folder) {
            NavigationLink {
                NASCatalogSettings(sourceID:source.id,store:store)
            } label:{
                VStack(alignment:.leading,spacing:5) {
                    HStack {
                        Label(source.name,systemImage:"externaldrive.connected.to.line.below")
                        Spacer()
                        Text(nas.canManage(source) ? "可管理":"只读").font(.footnote)
                        Image(systemName:"chevron.right").font(.caption)
                    }
                    Text((folder.folder.string.isEmpty ? source.name : folder.folder.string) + " · " + folder.trackSummary)
                        .font(.footnote).foregroundStyle(AppTheme.secondaryText)
                    if nas.isStale(folder) { Text("上次索引 · 建议刷新").font(.caption) }
                }.multilineTextAlignment(.leading)
            }
            NASWorkFilesButton(origin:.indexed(source,folder))
            if !folder.hasTracks {
                CatalogTrackCheck(folder:folder,automatic:automatic)
            }
        } else { Label("来源未连接，请重新授权",systemImage:"externaldrive.badge.exclamationmark") }
    }
}

/// The grid never constructs this view. Leaving a detail cancels the scan.
/// With multiple locations the listener explicitly selects one to check.
private struct CatalogTrackCheck: View {
    let folder: NASIndexedWork
    let automatic: Bool
    @ObservedObject private var nas = NASCatalog.shared
    @State private var request = 0
    @State private var checking = false
    @State private var failure: String?

    var body: some View {
        VStack(alignment:.leading,spacing:8) {
            if checking {
                ProgressView("正在核对这部作品的音轨…")
                    .accessibilityIdentifier("nasVerifyingTracks")
            } else {
                if let failure {
                    Text(failure).font(.footnote).foregroundStyle(.secondary)
                } else if folder.trackCheck == .empty {
                    Text("没有可直接播放的音轨。可打开「作品文件」查看内容，或在文件补齐后重新核对。")
                        .font(.footnote).foregroundStyle(AppTheme.secondaryText)
                        .accessibilityIdentifier("nasNoPlayableTracks")
                }
                Button(failure != nil || folder.trackCheck == .empty ? "重新核对音轨" : "核对音轨",
                       systemImage:"waveform.badge.magnifyingglass") { request += 1 }
                    .buttonStyle(.bordered)
                    .disabled(nas.busy.contains(folder.sourceID))
                    .accessibilityIdentifier("nasCheckTracks")
            }
        }
        .frame(maxWidth:.infinity,alignment:.leading)
        .task(id:request) {
            guard request > 0 || (automatic && folder.trackCheck == .pending) else { return }
            failure = nil
            checking = true
            defer { checking = false }
            do { try await nas.verifyTracks(folder) }
            catch { if !Task.isCancelled { failure = NASCatalog.message(error) } }
        }
    }
}

struct CatalogByline:View {
    let work:WorkRecord
    var start:CatalogScope = .library
    var body:some View {
        VStack(alignment:.leading,spacing:5) {
            if let circle=work.circleName,!circle.isEmpty {
                link(circle,.circles)
            }
            if !work.seiyuuNames.isEmpty {
                ForEach(work.seiyuuNames,id:\.self) { actor in link(actor,.performers) }
            } else if let actor=work.seiyuuName,!actor.isEmpty {
                link(actor,.performers)
            }
        }
    }
    func link(_ name:String,_ role:LibrarySection) -> some View {
        NavigationLink {
            CatalogProfile(tag:LibraryTag(section:role,name:name),start:start)
        } label:{
            HStack(spacing:5){ Text(name).font(.subheadline); Image(systemName:"chevron.right").font(.caption2) }
                .foregroundStyle(AppTheme.secondaryText).frame(minHeight:24)
        }.buttonStyle(.plain)
    }
}


private struct CatalogDateRows: View {
    let purchase: DLsitePurchase
    var body: some View {
        ForEach(CatalogDateField.allCases, id: \.self) { field in
            if let value = field.value(purchase) {
                LabeledContent(field.title, value: field.display(value))
            }
        }
    }
}
