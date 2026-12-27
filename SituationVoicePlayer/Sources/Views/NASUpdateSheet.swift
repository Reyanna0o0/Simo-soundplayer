import SwiftUI
import ResourceAccessCore

struct NASUpdateBadge: View {
    let notices: [NASUpdateNotice]
    init(notices: [NASUpdateNotice]) { self.notices = notices }
    init(notice: NASUpdateNotice?) { notices = [notice].compactMap { $0 } }
    var body: some View {
        if !notices.isEmpty {
            Text(notices.contains(where:\.canApply) ? L10n.text("有更新") : L10n.text("待核对"))
                .font(.caption2.bold()).foregroundStyle(.white)
                .padding(.horizontal,6).padding(.vertical,3)
                .background(.black.opacity(0.76),in:Capsule()).padding(4)
                .accessibilityIdentifier("nasUpdateBadge")
        }
    }
}

struct NASUpdateBanner: View {
    let title: String
    let detail: String
    var body: some View {
        HStack(spacing:10) {
            Image(systemName:"arrow.triangle.2.circlepath").foregroundStyle(AppTheme.iconTint)
            Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(AppTheme.primaryText)
            Spacer(minLength:2)
            Text(detail).font(.caption).foregroundStyle(AppTheme.secondaryText)
            Image(systemName:"chevron.right").font(.caption).foregroundStyle(AppTheme.secondaryText)
        }
        .padding(.horizontal,12).frame(minHeight:44)
        .background(AppTheme.surface,in:RoundedRectangle(cornerRadius:13))
        .contentShape(Rectangle())
    }
}

struct NASBatchUpdateButton: View {
    @ObservedObject var store: LibraryStore
    var sourceID: UUID?
    @State private var presented: [Int64] = []
    var body: some View {
        let updates = store.nasUpdates.values.filter { sourceID == nil || $0.sourceID == sourceID }
        if !updates.isEmpty || !presented.isEmpty {
            Button {
                presented = updates.map(\.id).sorted()
            } label: {
                NASUpdateBanner(title:L10n.text("更新作品内容"),
                                detail:L10n.text("待查看") + " · \(updates.count)")
            }
            .buttonStyle(.plain).padding(.bottom,5).accessibilityIdentifier("nasBatchUpdate")
            .porcelainSheet(isPresented: Binding(get:{ !presented.isEmpty }, set:{ if !$0 { presented=[] } })) {
                NASUpdateSheet(store:store,workIDs:presented,single:false)
            }
        }
    }
}

struct NASUpdateSheet: View {
    @ObservedObject var store: LibraryStore
    let workIDs: [Int64]
    let single: Bool
    var initial: NASWorkCheck? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var titles = [Int64:String]()
    @State private var summaries = [Int64:NASUpdateNotice]()
    @State private var checks = [Int64:NASWorkCheck]()
    @State private var selected = Set<Int64>()
    @State private var errors = [Int64:String]()
    @State private var finished = [Int64:Int]()
    @State private var progress: String?
    @State private var job: Task<Void,Never>?
    @State private var recheck = false
    @State private var reviewing = false
    @State private var started = false
    @State private var cancelled = false

    private func canSelect(_ id: Int64) -> Bool {
        guard finished[id] == nil else { return false }
        if !reviewing { return summaries[id] != nil }
        guard let check = checks[id], errors[id] == nil else { return false }
        return check.delta.applicable > 0 || (single && recheck && !check.readableText.isEmpty)
    }
    private var eligible: Set<Int64> { Set(workIDs.filter(canSelect)) }
    private var targets: [Int64] { workIDs.filter { selected.contains($0) && canSelect($0) } }

    var body: some View {
        NavigationStack {
            AppList {
                Section {
                    if let progress {
                        ProgressView(progress).accessibilityIdentifier("nasUpdateProgress")
                    } else if !finished.isEmpty {
                        Label(L10n.text("更新完成") + " · \(finished.count)",systemImage:"checkmark.circle")
                            .accessibilityIdentifier("nasUpdateDone")
                    }
                    if cancelled { Text("已停止，已完成的作品保留更新。") }
                    if !single, !eligible.isEmpty {
                        Button(selected.isSuperset(of:eligible) ? L10n.text("取消全选") : L10n.text("全选")) {
                            selected = selected.isSuperset(of:eligible) ? [] : eligible
                        }.disabled(job != nil)
                    }
                } footer: {
                    Text("只读取 NAS，保留原分组、顺序和手动字幕。缺失或存疑的文件不会自动移除。")
                }
                ForEach(workIDs,id:\.self) { id in
                    if !reviewing || checks[id] != nil || errors[id] != nil {
                        Section {
                            workRow(id)
                            if let issue = errors[id] {
                                Text(issue).foregroundStyle(AppTheme.secondaryText)
                            }
                            if let count = finished[id] {
                                Label("已更新",systemImage:"checkmark.circle")
                                if count > 0 {
                                    Text(L10n.text("未自动配对的文档") + " · \(count)").font(.footnote)
                                }
                            } else if let check = checks[id] {
                                if single {
                                    changeList(check)
                                } else {
                                    DisclosureGroup(check.notice?.summary ?? L10n.text("没有发现变化")) {
                                        changeList(check)
                                    }
                                }
                            }
                        }
                    }
                }
                if reviewing, job == nil, !single || !errors.isEmpty || finished.isEmpty {
                    Button(single ? L10n.text("重新检查") : L10n.text("返回选择作品")) {
                        if single { run(apply:false) }
                        else {
                            reviewing = false
                            checks.removeAll()
                            errors.removeAll()
                            selected = Set(eligible.filter { summaries[$0]?.canApply == true })
                        }
                    }
                }
            }
            .appPageBackground().appNavigationColors()
            .navigationTitle(single ? "更新作品内容" : "批量更新")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction) {
                    Button("完成") { dismiss() }.disabled(job != nil)
                }
            }
            .safeAreaInset(edge:.bottom) { actions }
        }
        .interactiveDismissDisabled(job != nil)
        .onAppear {
            guard !started else { return }
            started = true
            summaries = store.nasUpdates
            for id in workIDs { titles[id] = (try? store.work(id:id))?.title ?? L10n.text("未找到作品") }
            selected = single ? Set(workIDs) : Set(workIDs.filter { summaries[$0]?.canApply == true })
            if single, let initial, workIDs == [initial.work.id] {
                checks[initial.work.id] = initial
                reviewing = true
            } else if single { run(apply:false) }
        }
        .onDisappear { job?.cancel() }
    }

    private func workRow(_ id:Int64) -> some View {
        let label = VStack(alignment:.leading,spacing:4) {
            Text(titles[id] ?? "").foregroundStyle(AppTheme.primaryText).multilineTextAlignment(.leading)
            if let notice = summaries[id], !reviewing {
                Text(notice.summary).font(.footnote).foregroundStyle(AppTheme.secondaryText)
            }
        }
        return Group {
            if !single && canSelect(id) {
                Button {
                    if !selected.insert(id).inserted { selected.remove(id) }
                } label: {
                    HStack {
                        Image(systemName:selected.contains(id) ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(AppTheme.iconTint)
                        label
                        Spacer()
                    }.contentShape(Rectangle())
                }.disabled(job != nil).accessibilityIdentifier("nasUpdateSelect-\(id)")
            } else { label }
        }
    }

    @ViewBuilder private func changeList(_ check:NASWorkCheck) -> some View {
        let diff = check.delta
        if diff.applicable + diff.review == 0 {
            Label("没有发现变化",systemImage:"checkmark.circle").accessibilityIdentifier("nasNoChanges")
        }
        rows("新增音轨",diff.newAudio)
        rows("新增附件",diff.newAttachments)
        rows("附件内容有变化",diff.changedAttachments)
        rows("确认移动",diff.moves.keys.sorted().map { $0 + " → " + (diff.moves[$0] ?? "") })
        rows("音频有变化 · 播放时核对",diff.changedAudio)
        rows("原位置未找到",diff.missing)
        rows("可能已移动或有冲突",diff.uncertain)
        if diff.review > 0 {
            Text("保留旧关联。请先核对原文件，音轨可在播放时尝试找回。")
                .font(.footnote).foregroundStyle(AppTheme.secondaryText)
        }
        if single && !check.readableText.isEmpty {
            Toggle("同时核对同名字幕和台本",isOn:$recheck)
                .accessibilityIdentifier("nasUpdateText").disabled(job != nil)
            Text("即使时间和大小未变，也会读取这部作品的字幕和台本。适合旧版已入库的作品。")
                .font(.footnote).foregroundStyle(AppTheme.secondaryText)
        }
    }

    @ViewBuilder private func rows(_ name: LocalizedStringKey,_ paths:[String]) -> some View {
        if !paths.isEmpty {
            DisclosureGroup {
                ForEach(paths,id:\.self) { path in
                    Text(verbatim:path).font(.footnote).foregroundStyle(AppTheme.secondaryText)
                }
            } label: {
                HStack { Text(name); Spacer(); Text("\(paths.count)").monospacedDigit() }
            }
        }
    }

    @ViewBuilder private var actions: some View {
        if job != nil {
            Button("停止更新") { job?.cancel() }.frame(maxWidth:.infinity,minHeight:44)
                .accessibilityIdentifier("nasUpdateStop")
        } else if !targets.isEmpty {
            Button { run(apply:reviewing) } label: {
                Text((reviewing ? L10n.text("应用更新") : L10n.text("核对所选作品")) +
                     (single ? "" : " · \(targets.count)"))
                    .frame(maxWidth:.infinity,minHeight:30)
            }.appProminentButton().disabled(store.updatingNASWorks)
             .accessibilityIdentifier(reviewing ? "nasUpdateApply" : "nasUpdateInspect")
             .padding(.horizontal).padding(.vertical,8)
        }
    }


    @MainActor private func run(apply:Bool) {
        guard job == nil, !store.updatingNASWorks else { return }
        let ids = single ? workIDs : targets
        guard !ids.isEmpty else { return }
        reviewing = true
        cancelled = false
        if !apply { checks.removeAll(); errors.removeAll() }
        store.updatingNASWorks = true
        job = Task { @MainActor in
            var changed = false
            defer {
                if changed { store.reload() }
                cancelled = Task.isCancelled
                store.updatingNASWorks = false
                job = nil
                progress = nil
            }
            for (i,id) in ids.enumerated() {
                if Task.isCancelled { break }
                progress = (apply ? L10n.text("正在更新") : L10n.text("正在检查")) + " \(i+1)/\(ids.count)"
                do {
                    if apply {
                        guard let check = checks[id] else { continue }
                        let review = try await store.applyNASUpdate(check,textRecheck:single && recheck)
                        changed = true
                        finished[id] = review
                        selected.remove(id)
                    } else {
                        let preview = try await store.checkNASContents(workID:id)
                        checks[id] = preview
                        summaries[id] = preview.notice
                        if single || preview.delta.applicable > 0 { selected.insert(id) }
                    }
                } catch is CancellationError { break }
                catch {
                    if Task.isCancelled { break }
                    if let reason = error as? NASUpdateError { errors[id] = reason.localizedDescription }
                    else { errors[id] = NASCatalog.message(error) }
                }
                await Task.yield()
            }
        }
    }
}
