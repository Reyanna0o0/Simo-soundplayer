import SwiftUI

private extension EnvironmentValues {
    @Entry var catalogOrder: CatalogOrder = .original
}

struct CatalogView: View {
    @EnvironmentObject private var store: LibraryStore
    @State private var section: LibrarySection = .works
    @State private var search = ""
    @State private var searching = false
    @AppStorage("catalog.sortOrder.v1") private var sort: CatalogOrder = .original
    @State private var scope: CatalogScope?
    @State private var selected: LibraryTag?
    @State private var onlyNew = false
    @AppStorage("catalog.list") private var list = false

    private var entries: [CatalogItem] {
        store.catalog.items.filter { item in
            (scope.map(item.matches) ?? true) && (!onlyNew || !item.joined) &&
            (search.isEmpty || item.matchesSearch(search, tags: store.catalogTags))
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing:0) {
                topBar
                if searching {
                    HStack {
                        Image(systemName:"magnifyingglass")
                        TextField("搜索标题 / 声优 / 社团 / 作品编号",text:$search)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                        if !search.isEmpty { Button { search="" } label: { Image(systemName:"xmark.circle.fill") } }
                    }
                    .padding(10).background(AppTheme.surface,in:RoundedRectangle(cornerRadius:10)).padding(.horizontal,16)
                }
                Picker("作品目录分类",selection:$section) {
                    ForEach(LibrarySection.allCases,id:\.self) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented).padding(.horizontal,16).padding(.vertical,8)
                .accessibilityIdentifier("catalogDirectorySections")
                if scope != nil || onlyNew {
                    HStack {
                        Text([scope?.rawValue,onlyNew ? "仅看未入库" : nil].compactMap{$0}.joined(separator:" · "))
                        Spacer()
                        Button("清除筛选") { scope=nil; onlyNew=false }
                            .accessibilityIdentifier("catalogRangeReset")
                    }.font(.footnote).padding(.horizontal).padding(.vertical,5)
                }
                if section == .works && !onlyNew {
                    NASBatchUpdateButton(store:store).padding(.horizontal,16)
                }
                let items = entries
                switch section {
                case .works:
                    if items.isEmpty && search.isEmpty && !onlyNew {
                        CatalogEmptyView(scope:scope)
                    } else {
                        CatalogGrid(items:items,scope:scope ?? .nas,list:list,plainCatalog:true)
                    }
                case .circles, .performers:
                    LibraryTagView(section:section, works:items.map(\.work),
                                   editionGroups: store.catalog.groupIDs(for: items),
                                   filter: .catalog(scope, search, onlyNew)) { selected=$0 }
                        .id(section).modifier(ScrollContentEdges.library)
                case .favorites:
                    CatalogFavoriteFolders(items:items, scope:scope ?? .nas)
                }
            }
            .appPageBackground(AppTheme.painted(.clear, AppTheme.libraryHeaderSurface))
            .appNavigationColors().navigationTitle("").navigationBarTitleDisplayMode(.inline)
            .toolbar(.hidden,for:.navigationBar)
            .navigationDestination(item:$selected) { tag in
                CatalogProfile(tag:tag,start:scope ?? .nas)
            }

        }
        // Scope the preference to the catalog's navigation tree. The media
        // library keeps its own custom order, including its own profile pages.
        .environment(\.catalogOrder, sort)
        .task { await NASCatalog.shared.checkOnOpen() }
    }

    private var topBar: some View {
        HStack(spacing:12) {
            Text("作品目录")
                .font(.title.bold()).lineLimit(1).minimumScaleFactor(0.6)
                .foregroundStyle(AppTheme.textStyle(.primary,AppTheme.libraryTitleInk))
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength:0)
            Group {
                if #available(iOS 26.0,*), !AppTheme.isPurple {
                    let glass: Glass = AppTheme.usesCustomPalette ? .regular.tint(AppTheme.surface.opacity(0.45)) : .regular
                    actions.glassEffect(glass.interactive(),in:Capsule())
                } else { actions.background(AppTheme.surface,in:Capsule()) }
            }.fixedSize(horizontal:true,vertical:false).layoutPriority(1)
        }
        .frame(height:44).foregroundStyle(AppTheme.iconTint)
        .padding(.leading,24).padding(.trailing,20).padding(.top,8).padding(.bottom,10)
    }

    private var rangeMenu: some View {
        let selectedScope = Binding<CatalogScope?>(
            get: { scope },
            set: { source in
                if source == .library { onlyNew = false }
                scope = source
            }
        )
        return Menu {
            Section("显示范围") {
                Picker("作品来源", selection: selectedScope) {
                    Text("不限来源").tag(CatalogScope?.none)
                    ForEach(CatalogScope.allCases) { source in
                        Text(source.rawValue).tag(Optional(source))
                    }
                }.pickerStyle(.inline)
            }
            Toggle("仅看未入库", isOn: $onlyNew)
                .disabled(scope == .library)
        } label: {
            Image(systemName: "slider.horizontal.3")
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
                .background {
                    if scope != nil || onlyNew {
                        Circle().fill(AppTheme.iconTint.opacity(0.12)).frame(width: 34, height: 34)
                    }
                }
        }
        .accessibilityLabel("调整显示范围")
        .accessibilityValue([scope?.rawValue ?? "不限来源", onlyNew ? "仅看未入库" : nil].compactMap { $0 }.joined(separator: "，"))
        .accessibilityIdentifier("catalogDisplayRange")
    }

    private func sortButton(_ option: CatalogOrder) -> some View {
        Button {
            sort = option
        } label: {
            if sort == option { Label(option.title, systemImage: "checkmark") }
            else { Text(option.title) }
        }
        .accessibilityIdentifier("catalogSort-\(option.rawValue)")
    }

    private var actions: some View {
        HStack(spacing:section == .works ? 4:12) {
            Button { searching.toggle(); if !searching { search="" } } label:{
                Image(systemName:"magnifyingglass").frame(width:44,height:44)
            }.accessibilityLabel("搜索作品")
            Menu {
                sortButton(.original)
                Section {
                    sortButton(.purchaseNewest)
                    sortButton(.purchaseOldest)
                }
                Section {
                    sortButton(.updateNewest)
                    sortButton(.updateOldest)
                    sortButton(.releaseNewest)
                    sortButton(.releaseOldest)
                }
                Section {
                    sortButton(.titleAscending)
                    sortButton(.titleDescending)
                }
                Section {
                    sortButton(.code)
                    sortButton(.unadded)
                }
            } label: {
                Image(systemName: "line.3.horizontal.decrease.circle").frame(width:44,height:44)
            }
            .accessibilityLabel("排序")
            .accessibilityValue(sort.title)
            .accessibilityIdentifier("catalogSort")
            if section == .works {
                Button {list.toggle()} label:{
                    Image(systemName:list ? "square.grid.2x2":"list.bullet").frame(width:44,height:44)
                }.accessibilityLabel(list ? "切换为封面卡片":"切换为横向列表")
            }
            rangeMenu
        }.font(.system(size:17)).imageScale(.large).buttonStyle(.plain).foregroundStyle(AppTheme.iconTint)
    }
}

struct CatalogProfile: View {
    let tag: LibraryTag
    var start: CatalogScope
    var partner: LibraryTag? = nil
    @EnvironmentObject private var store: LibraryStore
    @State private var chosen: CatalogScope?
    @State private var onlyNew = false
    @AppStorage(CollectionWorkDisplay.preferenceKey) private var display = CollectionWorkDisplay.covers.rawValue
    private var all:[CatalogItem] { store.catalog.items.filter { tag.contains($0.work) && (partner?.contains($0.work) ?? true) } }
    private var relatedKind: LibrarySection { tag.section == .circles ? .performers:.circles }
    private func related(_ entries:[CatalogItem]) -> [String] {
        let names = entries.flatMap { LibraryTag.names(for:$0.work,section:relatedKind) }
        let grouped=Dictionary(grouping:names,by:{$0})
        return grouped.keys.sorted { a,b in
            let left=grouped[a]!.count, right=grouped[b]!.count
            return left == right ? a.localizedStandardCompare(b) == .orderedAscending : left > right
        }
    }
    var body: some View {
        let works=all
        let preferred:[CatalogScope] = start == .library ? [.library,.nas,.purchased] :
            (start == .nas ? [.nas,.purchased,.library]:[.purchased,.nas,.library])
        let first=preferred.first(where:{ s in works.contains { $0.matches(s) } }) ?? start
        let current=chosen ?? first
        let list=works.filter { $0.matches(current) && (!onlyNew || !$0.joined) }
        VStack(spacing:0) {
            Picker("作品来源",selection:Binding(get:{current},set:{ chosen=$0; onlyNew=false })) {
                ForEach(CatalogScope.allCases) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented).padding(.horizontal,16).padding(.vertical,8)
            .accessibilityIdentifier("catalogProfileScopes")
            if current != .library {
                HStack {
                    if current == .nas && list.contains(where: { $0.folders.contains { NASCatalog.shared.isStale($0) } }) { Text("上次索引 · 待刷新").font(.caption).foregroundStyle(AppTheme.secondaryText) }
                    Spacer()
                    Button("仅看未入库") { onlyNew.toggle() }
                        .font(.footnote).buttonStyle(.plain).accessibilityHidden(true)
                    Toggle("仅看未入库",isOn:$onlyNew).labelsHidden().fixedSize()
                        .controlSize(.small).tint(AppTheme.iconTint).accessibilityIdentifier("catalogUnadded")
                }.padding(.horizontal,18).padding(.bottom,6)
            }
            CatalogGrid(items:list,scope:current,list:display == CollectionWorkDisplay.list.rawValue,plainCatalog:false,
                     empty:onlyNew ? "没有尚未入库的作品" : current == .purchased && DLsiteAccount.shared.accountKey == nil ? "请先在设置中连接 DLsite 账号" : "此处暂无匹配作品")
            if let partner {
                NavigationLink {
                    CatalogProfile(tag:partner,start:current)
                } label: {
                    HStack { Text("查看「\(partner.title)」的\(relatedKind == .circles ? "社团":"声优")详情"); Image(systemName:"chevron.right") }
                        .font(.subheadline).frame(minHeight:44)
                }
            } else {
                let peers=related(works)
                if !peers.isEmpty {
                    Divider()
                    HStack(spacing:14){
                        Text(relatedKind == .circles ? "合作社团":"合作声优").font(.caption).foregroundStyle(AppTheme.secondaryText)
                        ScrollView(.horizontal,showsIndicators:false) {
                            HStack(spacing:18) {
                                ForEach(peers,id:\.self) { name in
                                    let other=LibraryTag(section:relatedKind,name:name)
                                    NavigationLink {
                                        CatalogProfile(tag:tag,start:current,partner:other)
                                    } label:{
                                        HStack(spacing:4) { Text(name); Image(systemName:"chevron.right").font(.caption2) }
                                        .font(.subheadline).frame(minHeight:44)
                                    }
                                }
                            }
                        }
                    }.padding(.horizontal,18)
                }
            }
        }
        .appPageBackground().appNavigationColors(contentTitle:true)
        .navigationTitle(partner.map { tag.title+" × "+$0.title } ?? tag.title)
        .navigationBarTitleDisplayMode(.inline).toolbar(.visible,for:.navigationBar)
        .toolbar {
            ToolbarItem(placement:.topBarTrailing) {
                Button {display=CollectionWorkDisplay.resolved(display).toggled.rawValue} label:{
                    Image(systemName:display == CollectionWorkDisplay.covers.rawValue ? "list.bullet":"square.grid.2x2")
                }.accessibilityLabel("切换排列方式")
            }
        }
        .onAppear { if chosen == nil && !works.isEmpty {chosen=first} }
    }
}

struct CatalogGrid: View {
    let items:[CatalogItem]
    let scope:CatalogScope
    let list:Bool
    let plainCatalog:Bool
    var empty="暂无符合条件的作品"
    @State private var presented: String?
    @Environment(\.catalogOrder) private var order
    @EnvironmentObject private var store: LibraryStore
    @Environment(\.dynamicTypeSize) private var type
    var body: some View {
        ScrollView {
            if let field = order.field, !items.isEmpty,
               !items.contains(where: { field.value($0.purchase) != nil }) {
                Text("当前范围暂无\(field.title)，保留原顺序。")
                    .font(.footnote).foregroundStyle(AppTheme.secondaryText)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16).padding(.vertical, 4)
                    .accessibilityIdentifier("catalogNoDates")
            }
            if items.isEmpty { Text(empty).font(.subheadline).foregroundStyle(AppTheme.secondaryText).padding(.top,70) }
            LazyVGrid(columns:Array(repeating:GridItem(.flexible(minimum:0),spacing:16,alignment:.top),count:list || type.isAccessibilitySize ? 1:2),
                      alignment:.leading,spacing:list ? 0:18) {
                ForEach(store.catalog.displaying(order.ordered(items))) { item in
                    let versions = store.catalog.editions(of: item)
                    Button { presented=item.id } label: {
                        if versions.isEmpty && !plainCatalog && scope == .library && item.joined && order.field == nil {
                            if list { CollectionWorkListRow(work:item.work,store:store) }
                            else { WorkCardView(work:item.work) }
                        } else { CatalogWorkCard(item:item,list:list,versionCount:versions.count) }
                    }
                    .buttonStyle(.plain).accessibilityIdentifier("catalogWork-\(item.id)")
                }
            }.padding(.horizontal,16).padding(.vertical,8)
        }.frame(maxWidth:.infinity,maxHeight:.infinity)
        .modifier(ScrollContentEdges.library)
        // Keep the detail alive if joining removes a row from the filtered list.
        .navigationDestination(item:$presented) { item in
            if let entry = store.catalog.byKey[item], !store.catalog.editions(of: entry).isEmpty {
                CatalogEditionChooser(key: item, scope: scope)
            } else {
                CatalogDetail(key:item,start:scope)
            }
        }
    }
}

private struct CatalogEditionChooser: View {
    let key: String
    let scope: CatalogScope
    @EnvironmentObject private var store: LibraryStore
    var body: some View {
        AppList {
            if let item = store.catalog.byKey[key] {
                ForEach(store.catalog.editions(of: item)) { edition in
                    NavigationLink {
                        CatalogDetail(key: edition.id, start: scope)
                    } label: {
                        CatalogWorkCard(item: edition, list: true, showChevron: false)
                    }.accessibilityIdentifier("catalogEdition-" + edition.id)
                }
                if let account = DLsiteAccount.shared.accountKey {
                    NavigationLink("管理作品版本") {
                        DLsiteEditionManager(accountKey: account, selected: key)
                    }
                }
            }
        }
        .appPageBackground().appNavigationColors()
        .navigationTitle("选择作品版本").navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
    }
}

struct CatalogWorkCard:View {
    @EnvironmentObject private var store: LibraryStore
    @Environment(\.catalogOrder) private var order
    let item:CatalogItem
    var list:Bool
    var versionCount = 0
    var showChevron = true
    var body:some View {
        let layout = list ? AnyLayout(HStackLayout(spacing:12)) : AnyLayout(VStackLayout(alignment:.leading,spacing:5))
        layout {
            if list { cover.frame(width:80,height:60) }
            else {
                GeometryReader { slot in
                    cover.frame(width:slot.size.width*0.97,height:slot.size.height*0.97)
                        .position(x:slot.size.width/2,y:slot.size.height/2)
                }.aspectRatio(4/3,contentMode:.fit)
            }
            VStack(alignment:.leading,spacing:list ? 3:0) {
                Text(item.work.title).font(list ? .body:.footnote.weight(.medium)).foregroundStyle(AppTheme.primaryText).lineLimit(2)
                if let code = item.purchase?.rjCode ?? item.work.rjCode {
                    Text(code).font(.caption2.monospacedDigit()).foregroundStyle(AppTheme.secondaryText).lineLimit(1)
                }
                Text(item.work.subtitle.replacingOccurrences(of:"、",with:"/")).font(.caption2)
                    .foregroundStyle(AppTheme.secondaryText).lineLimit(1)
                if let field = order.field, let stamp = field.value(item.purchase) {
                    Text("\(field.title) \(field.display(stamp))")
                        .font(.caption2.monospacedDigit()).lineLimit(1)
                        .foregroundStyle(AppTheme.secondaryText)
                }
                Text(versionCount > 1 ? "\(versionCount) 个版本 · 点按选择" : item.status)
                    .font(.caption2).foregroundStyle(item.joined ? AppTheme.tertiaryText:AnyShapeStyle(AppTheme.emphasisInk))
                    .lineLimit(2).minimumScaleFactor(0.85)
            }.multilineTextAlignment(.leading)
            if list {
                Spacer(minLength:0)
                if showChevron { Image(systemName:"chevron.right").font(.footnote).foregroundStyle(AppTheme.tertiaryText) }
            }
        }.contentShape(Rectangle()).padding(.vertical,list ? 8:0)
    }
    var cover:some View {
        CatalogCover(item:item)
            .overlay(alignment:.topLeading) {
                let ids = (versionCount > 1 ? store.catalog.editions(of:item) : [item]).flatMap(\.members).map(\.id)
                NASUpdateBadge(notices:ids.compactMap { store.nasUpdates[$0] })
            }
            .overlay(alignment:.bottomTrailing) {
                if item.work.favorite {Image(systemName:"heart.fill").font(.caption).foregroundStyle(.white).padding(7)}
            }
    }
}

struct CatalogFavoriteFolders: View {
    let items: [CatalogItem]
    let scope: CatalogScope
    @EnvironmentObject private var store: LibraryStore
    @Environment(\.catalogOrder) private var order
    @AppStorage(DLsiteCoverMode.key) private var coverMode: DLsiteCoverMode = .visible
    @AppStorage(CoverPrivacy.settingKey) private var privacyEnabled = false

    var body: some View {
        let allowed = Set(items.map(\.id))
        let previews = store.catalog.favoritePreviews(
            in: items, order: order,
            allowOfficial: !privacyEnabled && coverMode != .never && CatalogCoverLoader.activeAccount() != nil,
            allowNAS: !privacyEnabled)
        List {
            ForEach(store.favoriteGroups) { group in
                let preview = previews[group.id]
                NavigationLink {
                    CatalogFavoriteContents(groupID: group.id, allowed: allowed, scope: scope)
                        .appPageBackground().appNavigationColors().navigationTitle(group.name)
                        .toolbar(.visible, for: .navigationBar)
                } label: {
                    FavoriteFolderRow(group: group, count: preview?.count ?? 0,
                                      cover: preview?.cover, nasFallback: preview?.nasFallback)
                }
                .accessibilityIdentifier("catalogFavoriteCollection-\(group.id)")
                .porcelainPlainRow()
            }
        }
        .listStyle(.plain)
        .porcelainListBackground(AppTheme.card)
        .accessibilityIdentifier("catalogFavoriteCollectionsList")
        .modifier(ScrollContentEdges.library)
    }
}

private struct CatalogFavoriteContents:View {
    let groupID:Int64
    let allowed:Set<String>
    let scope:CatalogScope
    @EnvironmentObject private var store:LibraryStore
    var body:some View {
        CatalogGrid(items:store.catalog.items.filter { allowed.contains($0.id) && $0.favoriteGroups.contains(groupID) },
                    scope:scope,list:false,plainCatalog:true)
    }
}

private struct CatalogEmptyView: View {
    let scope: CatalogScope?
    @EnvironmentObject private var store:LibraryStore
    var body: some View {
        ContentUnavailableView {
            Label("暂无匹配的作品",systemImage:"books.vertical")
        } description: {
            Text("已加入的社团作品会出现在这里。也可以选择 NAS 文件夹或同步 DLsite 已购作品。")
        } actions: {
            if scope == nil || scope == .nas {
                NavigationLink("NAS 与网络来源") { NetworkSourcesView(store:store).toolbar(.visible, for:.navigationBar) }
            }
            if scope == nil || scope == .purchased {
                NavigationLink("DLsite 账号") { DLsiteAccountView().toolbar(.visible, for:.navigationBar) }
            }
        }
    }
}

extension CatalogItem {
    func matchesSearch(_ query:String,tags:CatalogTagIndex) -> Bool {
        let words=[work.title,work.rjCode ?? "",purchase?.title ?? "",id] + tags.searchTerms(for:work)
        return words.contains { $0.localizedCaseInsensitiveContains(query) } ||
            folders.contains { $0.title.localizedCaseInsensitiveContains(query) }
    }
}
