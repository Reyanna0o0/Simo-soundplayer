import SwiftUI
import WebKit
import UniformTypeIdentifiers

struct DLsiteAccountView: View {
    @ObservedObject private var account = DLsiteAccount.shared
    private struct Login: Identifiable { let id: UUID }
    @State private var login: Login?
    @State private var pendingLogin: UUID?
    @State private var clearing = false
    @State private var confirmLookup = false
    @State private var choosing = false
    @State private var selection: URL?
    @State private var imported: [DLsitePurchase]?
    @State private var fileError: String?

    var body: some View {
        AppList {
            Section {
                LabeledContent("状态", value: stateText)
                if let saved = account.snapshot {
                    LabeledContent("已购作品", value: "\(account.workCount) 部")
                        .accessibilityIdentifier("dlsiteWorkCount")
                    if account.purchases.count >= 2 {
                        NavigationLink {
                            DLsiteEditionManager(accountKey: saved.key)
                        } label: {
                            LabeledContent("管理作品版本", value: "\(account.purchases.count) 个版本")
                        }
                        .accessibilityIdentifier("dlsiteManageEditions")
                    }
                    if !account.pending.isEmpty {
                        NavigationLink {
                            DLsitePendingNumbers(accountKey: saved.key)
                        } label: {
                            LabeledContent("待核实编号", value: "\(account.pending.count) 个")
                        }
                        .accessibilityIdentifier("dlsitePendingNumbers")
                    }
                    LabeledContent(account.hasOfflineList ? "导入时间" : "上次同步") {
                        Text(saved.updated, format: .dateTime.year().month().day().hour().minute())
                    }
                    if !account.purchases.isEmpty && account.purchases.allSatisfy({
                        $0.purchasedAt == nil && $0.releasedAt == nil && $0.updatedAt == nil
                    }) {
                        Text(account.hasOfflineList
                             ? "这份清单未提供日期。导入带日期的清单后可按日期排序。"
                             : "这份清单还没有日期。重新同步购买记录可补充可用的购买、发售和更新日期。")
                            .font(.footnote).foregroundStyle(AppTheme.secondaryText)
                    }
                    if !account.pending.isEmpty {
                        Text("仅有编号的记录不计入已购作品和未下载数量，也不会参与已购快查或批量补全。")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                if account.busy {
                    if let progress = account.progress, progress.total > 0 {
                        ProgressView(value: Double(progress.done), total: Double(progress.total)) {
                            Text("\(account.enriching ? "正在补全资料" : "正在同步作品资料") \(progress.done) / \(progress.total)")
                        }
                    } else {
                        HStack { ProgressView(); Text("正在核对购买记录…") }
                    }
                    Button(account.paused ? "继续同步" : "暂停同步") { account.togglePause() }
                        .accessibilityIdentifier("dlsitePause")
                    if account.paused { Text("已暂停后续请求。正在进行的请求会先完成。").font(.footnote).foregroundStyle(.secondary) }
                    Button("取消同步") { account.cancel() }.accessibilityIdentifier("dlsiteCancelSync")
                } else if !account.hasOfflineList {
                    if account.isConnected {
                        if account.purchases.contains(where: \.needsDetails) {
                            Button("补全缺失资料") { confirmLookup=true }
                                .accessibilityIdentifier("dlsiteFillDetails")
                                .alert("从 DLsite 官网补充资料？",isPresented:$confirmLookup) {
                                    Button("取消",role:.cancel) {}
                                    Button("开始补全") { account.fillMissingDetails() }
                                } message: {
                                    Text("只查询已有作品名称、缺少封面地址的已购版本。不会批量查询待核实编号。查询不携带登录信息，也不会覆盖手动编辑。")
                                }
                        }
                        Button("同步购买记录") { account.sync() }.accessibilityIdentifier("dlsiteSync")
                    }
                    Button(account.snapshot == nil ? "登录 DLsite" : "重新登录") {
                        let id = account.startLogin()
                        pendingLogin = id
                        login = Login(id: id)
                    }
                    .disabled(selection != nil)
                    .accessibilityIdentifier("dlsiteSignIn")
                }
            } footer: {
                Text("仅在你发起同步时读取已购作品，不会自动下载音频或加入媒体库。登录通过 DLsite 官方网页完成，厮磨不读取你的密码。")
            }
            DLsiteArtworkSettings()
            if let message = account.message {
                Section { Text(message).font(.footnote) }
            }
            if account.snapshot == nil {
                offlineSection
            } else if !account.busy {
                Section {
                    Button(account.hasOfflineList ? "清除本机清单" : "退出登录并清除本机清单", role: .destructive) {
                        clearing = true
                    }.accessibilityIdentifier("dlsiteDisconnect")
                } footer: {
                    Text("要切换账号或更换清单，请先清除当前来源。媒体库中的作品、收听记录和 NAS 文件会保留。")
                }
            }
        }
        .appPageBackground().appNavigationColors()
        .navigationTitle("DLsite 账号").navigationBarTitleDisplayMode(.inline)
        .sheet(item: $login, onDismiss: {
            if let pendingLogin { account.abandonLogin(pendingLogin) }
            pendingLogin = nil
        }) { profile in
            DLsiteLoginView(id: profile.id) {
                pendingLogin = nil
                login = nil
                account.sync(loginID: profile.id)
            }
        }
        .confirmationDialog("清除这台设备上的购买清单？", isPresented: $clearing, titleVisibility: .visible) {
            Button(account.hasOfflineList ? "清除清单" : "退出并清除", role: .destructive) { account.disconnect() }
            Button("取消", role: .cancel) {}
        } message: { Text("此操作不会取消购买或删除已入库的作品。") }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.json]) { result in
            switch result {
            case .success(let url): fileError = nil; selection = url
            case .failure(let error):
                if (error as NSError).code != NSUserCancelledError { fileError = "无法打开所选文件。" }
            }
        }
        .task(id: selection) {
            guard let url = selection else { return }
            defer { selection = nil }
            do {
                let items = try await Self.readList(url)
                try Task.checkCancellation()
                imported = items
            } catch is CancellationError { }
            catch { fileError = (error as? DLsiteFailure ?? .invalidFile).localizedDescription }
        }
        .alert("将清单作为已购记录导入？", isPresented: Binding(
            get: { imported != nil }, set: { if !$0 { imported = nil } }
        ), presenting: imported) { rows in
            Button("导入 \(rows.count) 条记录") { account.importList(rows) }
            Button("取消", role: .cancel) {}
        } message: { rows in
            Text("这 \(rows.count) 条记录由你提供，未经过 DLsite 在线验证。仅有编号的记录会列入待核实。不会建立登录会话，也不会下载文件。")
        }
    }

    private var stateText: String {
        if account.paused { return "已暂停" }
        if account.busy { return "同步中" }
        if account.hasOfflineList { return "本机清单 · 未在线验证" }
        if account.mustLogin { return "需要重新登录" }
        return account.isConnected ? "已关联" : "未登录"
    }

    private var offlineSection: some View {
        Section {
            Button("从 JSON 导入购买清单") { choosing = true }
                .disabled(selection != nil || account.busy)
                .accessibilityIdentifier("dlsiteImport")
            if selection != nil { ProgressView("正在读取…") }
            if let fileError { Text(fileError).font(.footnote).foregroundStyle(.secondary) }
            DisclosureGroup("清单格式") {
                Text(#"{"purchases":[{"rjCode":"RJ80000001","title":"夜汽車の窓辺","circle":"空色録音室","actors":["朝凪 律"],"purchasedAt":"2026-04-01","releasedAt":"2025-11-01","updatedAt":"2026-03-12"}]}"#)
                    .font(.system(.footnote, design: .monospaced)).textSelection(.enabled)
                Text("每部作品的编号和标题必填，社团、声优、购买日期、发售日和更新日可选。编号不能重复。请勿加入密码或登录信息。")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        } header: { Text("离线清单") }
    }

    nonisolated private static func readList(_ url: URL) async throws -> [DLsitePurchase] {
        guard url.isFileURL else { throw DLsiteFailure.invalidFile }
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let metadata = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey])
        guard metadata.isRegularFile == true, metadata.isSymbolicLink != true else { throw DLsiteFailure.invalidFile }
        guard (metadata.fileSize ?? 0) <= DLsiteFeed.byteLimit else { throw DLsiteFailure.tooLarge }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let data = try file.read(upToCount: DLsiteFeed.byteLimit + 1) ?? Data()
        try Task.checkCancellation()
        return try DLsiteFeed.offline(data)
    }
}

private struct DLsitePendingNumbers: View {
    let accountKey: String
    @ObservedObject private var account = DLsiteAccount.shared
    @State private var query = ""
    @State private var proposed: String?

    var body: some View {
        AppList {
            if accountKey == account.accountKey {
                Section {
                    if account.pending.isEmpty {
                        Text("暂无待核实编号")
                    }
                    ForEach(account.pending.filter { query.isEmpty || $0.rjCode.localizedCaseInsensitiveContains(query) }) { row in
                        HStack {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(row.rjCode).monospacedDigit().textSelection(.enabled)
                                if let date = row.purchasedAt {
                                    Text(date, format: .dateTime.year().month().day())
                                        .font(.caption).foregroundStyle(AppTheme.secondaryText)
                                }
                            }
                            Spacer()
                            if account.isConnected {
                                Button("单独核实") { proposed = row.rjCode }
                                    .buttonStyle(.borderless).disabled(account.busy)
                                    .accessibilityIdentifier("verifyPending-" + row.rjCode)
                            }
                        }
                    }
                } header: {
                    Text("同步或核实获得有效作品标题后，编号会移入已购作品。原有的本机文件和 NAS 作品仍可单独浏览。")
                        .textCase(nil)
                }
                if account.enriching {
                    ProgressView("正在查询官网…")
                    Button("取消查询") { account.cancel() }
                } else if let message = account.message {
                    Text(message).font(.footnote)
                }
            }
        }
        .searchable(text: $query, prompt: "搜索编号")
        .navigationTitle("待核实编号").navigationBarTitleDisplayMode(.inline)
        .appPageBackground().appNavigationColors()
        .alert("向 DLsite 官网核实编号？", isPresented: Binding(
            get: { proposed != nil }, set: { if !$0 { proposed = nil } }
        ), presenting: proposed) { code in
            Button("查询") {
                if account.accountKey == accountKey { account.fillMissingDetails(only: code) }
            }
            Button("取消", role: .cancel) {}
        } message: { code in
            Text("只提交 \(code) 查询公开资料，不携带登录信息。没有有效结果时保留原记录。")
        }
    }
}

/// Private display relationship. Never infer an edition from a shared image,
/// similar name, artist, sale time or a different account's selection.
struct DLsiteEditionManager: View {
    let accountKey: String
    @ObservedObject private var account = DLsiteAccount.shared
    @State private var selected: String?
    @State private var query = ""
    @State private var proposed: String?
    @State private var separating = false
    @State private var failure: String?

    init(accountKey: String, selected: String? = nil) {
        self.accountKey = accountKey
        _selected = State(initialValue: selected)
    }

    private var current: DLsitePurchase? {
        guard account.accountKey == accountKey, let selected else { return nil }
        return account.purchases.first { $0.rjCode == selected }
    }

    private func matches(_ sale: DLsitePurchase) -> Bool {
        query.isEmpty || sale.title.localizedCaseInsensitiveContains(query) ||
            sale.rjCode.localizedCaseInsensitiveContains(query) ||
            sale.circle?.localizedCaseInsensitiveContains(query) == true
    }

    private func change(_ code: String, linking other: String?) {
        do {
            try account.changeEdition(code, linking: other, in: accountKey)
            query = ""
        } catch { failure = error.localizedDescription }
    }

    private func label(_ sale: DLsitePurchase) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(sale.title).lineLimit(3).foregroundStyle(AppTheme.primaryText)
            Text([sale.rjCode, sale.circle].compactMap { $0 }.joined(separator: " · "))
                .font(.caption).foregroundStyle(AppTheme.secondaryText)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private func candidates(_ sale: DLsitePurchase) -> some View {
        Section {
            label(sale)
            Button("重新选择作品") { selected = nil; query = "" }
            if let group = sale.confirmedEditionGroup {
                ForEach(account.purchases.filter { $0.confirmedEditionGroup == group && $0.id != sale.id }) { other in
                    label(other)
                }
                Button("将所选版本单独显示") { separating = true }
                    .accessibilityIdentifier("dlsiteUngroupEdition")
            }
        } header: {
            Text("所选作品")
        } footer: {
            Text("同一作品的版本在目录中共用一张卡片，点开可切换。各自的编号、文件、入库状态和收听记录保持独立。")
        }
    }

    var body: some View {
        let source = current
        AppList {
            if accountKey == account.accountKey {
                if let source { candidates(source) }
                Section {
                    ForEach(account.purchases.filter { sale in
                        matches(sale) && (source == nil || (sale.id != source?.id && sale.confirmedEditionGroup == nil))
                    }) { sale in
                        Button {
                            if source == nil {
                                selected = sale.id
                                query = ""
                            } else { proposed = sale.id }
                        } label: {
                            HStack {
                                label(sale)
                                if sale.confirmedEditionGroup != nil {
                                    Image(systemName: "square.stack").accessibilityLabel("已关联版本")
                                }
                            }
                        }
                        .accessibilityIdentifier("dlsiteEdition-" + sale.id)
                    }
                } header: {
                    Text(source == nil ? "先选一部作品" : "选择要合并显示的另一版本")
                } footer: {
                    Text(source == nil ? "只合并你确认属于同一作品的不同版本。可随时取消，退出并清除本机清单时也会清除版本关联。" : "只列出尚未关联的版本。要移动其他组中的版本，请先将它单独显示。")
                }
            }
        }
        .disabled(account.busy)
        .searchable(text: $query, prompt: "作品名、社团或编号")
        .navigationTitle("管理作品版本").navigationBarTitleDisplayMode(.inline)
        .appPageBackground().appNavigationColors()
        .alert("将两个版本合并显示？", isPresented: Binding(
            get: { proposed != nil }, set: { if !$0 { proposed = nil } }
        ), presenting: proposed) { code in
            Button("合并显示") {
                if let source { change(source.id, linking: code) }
            }
            Button("取消", role: .cancel) {}
        } message: { code in
            let other = account.purchases.first { $0.id == code }
            Text("\(source?.title ?? "")（\(source?.id ?? "")）\n\(other?.title ?? "")（\(code)）\n\n仅更改目录显示，不移动或删除文件。")
        }
        .alert("将所选版本单独显示？", isPresented: $separating) {
            Button("单独显示") { if let source { change(source.id, linking: nil) } }
            Button("取消", role: .cancel) {}
        } message: { Text("所选编号会恢复为独立的作品卡片。") }
        .alert("未能更改版本关联", isPresented: Binding(
            get: { failure != nil }, set: { if !$0 { failure = nil } }
        )) { Button("好") {} } message: { Text(failure ?? "") }
    }
}

private struct DLsiteLoginView: View {
    @Environment(\.dismiss) private var dismiss
    let id: UUID
    let onFinish: () -> Void
    @State private var error: String?
    @State private var retry = 0

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Text("请在官方网页完成登录和验证，再点右上角的「同步」。")
                    .font(.footnote).foregroundStyle(.secondary).padding()
                if let error {
                    HStack {
                        Text(error).font(.footnote)
                        Spacer()
                        Button("重试") { self.error = nil; retry += 1 }
                    }.padding(.horizontal)
                }
                DLsiteWebLogin(id: id, error: $error).id(retry)
            }
            .navigationTitle("DLsite 登录").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("同步", action: onFinish) }
            }
        }
    }
}

/// The login form belongs to DLsite. There is no script bridge, DOM reading or password field in the app.
private struct DLsiteWebLogin: UIViewRepresentable {
    let id: UUID
    @Binding var error: String?

    func makeCoordinator() -> Coordinator { Coordinator(error: $error) }
    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = WKWebsiteDataStore(forIdentifier: id)
        let web = WKWebView(frame: .zero, configuration: configuration)
        web.navigationDelegate = context.coordinator
        web.load(URLRequest(url: URL(string: "https://www.dlsite.com/home/login/=/skip_register/1")!,
                            timeoutInterval: 60))
        return web
    }
    func updateUIView(_ web: WKWebView, context: Context) {}
    static func dismantleUIView(_ web: WKWebView, coordinator: Coordinator) {
        web.navigationDelegate = nil
        web.stopLoading()
    }

    @MainActor final class Coordinator: NSObject, WKNavigationDelegate {
        @Binding var error: String?
        init(error: Binding<String?>) { _error = error }
        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let frame = action.targetFrame, !action.shouldPerformDownload,
                  DLsiteFeed.allowedLogin(action.request.url, mainFrame: frame.isMainFrame) else {
                if action.targetFrame?.isMainFrame != false { error = "请在此窗口内使用 DLsite 的登录方式。" }
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }
        func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse,
                     decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
            let valid = response.canShowMIMEType
                && DLsiteFeed.allowedLogin(response.response.url, mainFrame: response.isForMainFrame)
            decisionHandler(valid ? .allow : .cancel)
        }
        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError reason: Error) {
            if (reason as NSError).code != NSURLErrorCancelled { error = "登录页加载失败，请检查网络。" }
        }
        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError reason: Error) {
            if (reason as NSError).code != NSURLErrorCancelled { error = "登录页加载未完成。" }
        }
        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { error = "网页已关闭，请重试。" }
    }
}


private struct DLsiteArtworkSettings:View {
    @AppStorage(DLsiteCoverMode.key) private var mode:DLsiteCoverMode = .visible
    @AppStorage(DLsiteCoverMode.limitKey) private var limit=100
    @AppStorage(CoverPrivacy.settingKey) private var privacy=false
    @ObservedObject private var images=CatalogCoverLoader.shared
    @ObservedObject private var account=DLsiteAccount.shared
    @State private var clearing=false
    var body:some View {
        Section {
            Picker("加载方式",selection:$mode) {
                ForEach(DLsiteCoverMode.allCases,id:\.self) { mode in Text(mode.title).tag(mode) }
            }.accessibilityIdentifier("dlsiteCoverMode")
            if mode == .cached {
                Picker("缓存上限",selection:$limit) {
                    ForEach(DLsiteCoverMode.limitsMB, id: \.self) { n in
                        Text(DLsiteCoverMode.label(forMB: n)).tag(n)
                    }
                }.accessibilityIdentifier("dlsiteCoverLimit")
                if let progress=images.progress {
                    Text(progress).font(.footnote)
                    Button("停止缓存") { images.stop() }
                } else if account.isConnected {
                    Button("缓存已购封面") { images.prefetch(account.purchases) }
                        .disabled(privacy || account.busy || !account.purchases.contains { $0.coverURL != nil })
                        .accessibilityIdentifier("dlsiteCoverBatch")
                }
            }
            LabeledContent("已缓存",value:ByteCountFormatter.string(fromByteCount:Int64(images.usage),countStyle:.binary))
                .accessibilityIdentifier("dlsiteCoverUsage")
            Button("清除封面缓存") { clearing=true }
                .accessibilityIdentifier("dlsiteCoverClear")
                .confirmationDialog("仅清除 DLsite 封面缓存？",isPresented:$clearing,titleVisibility:.visible) {
                    Button("清除缓存",role:.destructive) { images.clear() }
                } message: { Text("保留手动选择的封面、作品资料、音轨和 NAS 文件。") }
            if let note=images.note { Text(note).font(.footnote).foregroundStyle(.secondary) }
        } header: { Text("DLsite 封面") } footer: {
            if privacy { Text("已开启封面隐私保护，暂不获取官网图片。") }
            else {
                Text(mode == .never ? "只显示本机或作品文件夹的封面。已缓存的官网图片可单独清除。" :
                     mode == .visible ? "浏览时按需读取官网图片，仅暂存在内存中。同步购买记录不会批量下载图片。" :
                     "浏览时保存缩略图，可离线查看。达到上限时优先清理最久未使用的图片。批量缓存需手动开始。")
            }
        }
        .task { await images.refreshUsage() }
        .onChange(of:mode) { _,_ in images.stop(); Task {await images.refreshUsage()} }
        .onChange(of:limit) { _,_ in Task {await images.refreshUsage()} }
        .onChange(of:privacy) { _,hidden in if hidden {images.stop()} }
    }
}
