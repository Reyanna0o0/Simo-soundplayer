import SwiftUI

private struct CatalogTagChoice: Identifiable {
    let name: String
    let aliases: [String]
    var id: String { name }

    func matches(_ text: String) -> Bool {
        text.isEmpty || name.localizedCaseInsensitiveContains(text)
            || aliases.contains { $0.localizedCaseInsensitiveContains(text) }
    }

    /// Read-only suggestions from the active catalog. Unselected names in a
    /// purchase list are never implicitly saved to the user's personal registry.
    static func choices(role: CatalogTagRole, registry: CatalogTagIndex,
                        works: [WorkRecord]) -> [CatalogTagChoice] {
        var names = Set(registry.records.filter { $0.role == role && !$0.hidden }.map(\.name))
        for work in works where work.libraryKind == .collection {
            if role == .circle {
                if let name = registry.name(work.circleName, role: .circle) { names.insert(name) }
            } else {
                names.formUnion(registry.names(work.seiyuuNames, role: .actor))
            }
        }
        return names.sorted { NaturalSort.compare($0, $1) }.map {
            CatalogTagChoice(name: $0, aliases: registry.record($0, role: role)?.aliases ?? [])
        }
    }

    var label: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(name).foregroundStyle(AppTheme.primaryText)
            if !aliases.isEmpty {
                Text(aliases.joined(separator: "、")).font(.caption)
                    .foregroundStyle(AppTheme.secondaryText).lineLimit(2)
            }
        }
    }
}

struct CatalogTagChoiceButton: View {
    let role: CatalogTagRole
    @Binding var name: String
    @ObservedObject var store: LibraryStore
    var excluded: [String] = []
    @State private var choosing = false

    var body: some View {
        Button { choosing = true } label: {
            Image(systemName: "tag").frame(minWidth: 40, minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .accessibilityLabel(role == .circle ? "选择社团标签" : "选择声优标签")
        .accessibilityIdentifier("chooseTag-\(role.rawValue)")
        .porcelainSheet(isPresented: $choosing) {
            let registry = store.catalogTags
            let otherNames = Set(registry.names(excluded, role: role))
            CatalogTagPicker(
                title: role == .circle ? "选择社团" : "选择声优",
                choices: CatalogTagChoice.choices(role: role, registry: registry, works: store.catalogTagCandidates)
                    .filter { !otherNames.contains($0.name) },
                selected: registry.name(name, role: role)
            ) { value in
                name = value
                choosing = false
            }
        }
    }
}

private struct CatalogTagPicker: View {
    let title: String
    let choices: [CatalogTagChoice]
    var selected: String?
    let onChoose: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var search = ""

    var body: some View {
        NavigationStack {
            let visible = choices.filter { $0.matches(search) }
            AppList {
                ForEach(visible) { tag in
                    Button {
                        onChoose(tag.name)
                    } label: {
                        HStack {
                            tag.label
                            Spacer()
                            if selected == tag.name { Image(systemName: "checkmark") }
                        }.contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("pickCatalogTag-\(tag.name)")
                }
            }
            .overlay {
                if visible.isEmpty {
                    if search.isEmpty {
                        ContentUnavailableView("没有可选的标签", systemImage: "tag",
                            description: Text("可以在作品资料中输入新名称，保存时自动创建标签。"))
                    } else { ContentUnavailableView.search(text: search) }
                }
            }
            .searchable(text: $search, prompt: "搜索标签或旧名")
            .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
            .appPageBackground().appNavigationColors()
        }
    }
}

struct CatalogTagManagementButton: View {
    let section: LibrarySection
    let works: [WorkRecord]
    @EnvironmentObject private var store: LibraryStore
    @State private var managing = false

    var body: some View {
        Button("管理标签") { managing = true }
            .buttonStyle(.borderless)
            .accessibilityIdentifier("manageCatalogTags")
            .porcelainSheet(isPresented: $managing) {
                CatalogTagManager(role: section == .circles ? .circle : .actor,
                                  works: works, store: store)
            }
    }
}

private struct CatalogTagManager: View {
    let role: CatalogTagRole
    let works: [WorkRecord]
    @ObservedObject var store: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @State private var search = ""
    @State private var merging: CatalogTagChoice?
    @State private var action: Change?
    @State private var deferredMerge: Change?
    @State private var error: String?

    private enum Change: Identifiable {
        case merge(String, String), delete(String), restore(String)
        var id: String { title + message }
        var title: String {
            switch self {
            case .merge: return "合并标签？"
            case .delete: return "删除标签？"
            case .restore: return "恢复标签？"
            }
        }
        var message: String {
            switch self {
            case .merge(let from, let into):
                return "将「\(from)」合并到「\(into)」。媒体库和目录中的关联会一起更新，原名称保留为可搜索的别名。此操作无法撤销。"
            case .delete(let name):
                return "从所有相关作品中隐藏「\(name)」和它的别名，重新扫描或同步时也不会添回。可在「已删除」中恢复。作品和原文件会保留。"
            case .restore(let name):
                return "重新显示「\(name)」和它仍有关联的作品。"
            }
        }
    }

    private var choices: [CatalogTagChoice] {
        CatalogTagChoice.choices(role: role, registry: store.catalogTags,
                                 works: works + store.catalogTagCandidates)
    }

    var body: some View {
        NavigationStack {
            let all = choices
            let visible = all.filter { $0.matches(search) }
            let hidden = store.catalogTags.records
                .filter { $0.hidden && $0.role == role }
                .map { CatalogTagChoice(name: $0.name, aliases: $0.aliases) }
                .filter { $0.matches(search) }
            AppList {
                Section {
                    ForEach(visible) { row in
                        HStack {
                            row.label
                            Spacer()
                            Menu {
                                Button("合并到其他标签", systemImage: "arrow.triangle.merge") { merging = row }
                                    .disabled(all.count < 2)
                                Button("删除标签", systemImage: "trash", role: .destructive) {
                                    action = .delete(row.name)
                                }
                            } label: {
                                Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44)
                            }
                            .accessibilityLabel("\(row.name)的标签操作")
                            .accessibilityIdentifier("manageTag-\(row.name)")
                        }
                    }
                } footer: {
                    Text("这里的调整会同时应用到媒体库和作品目录。仅要移除某一部作品的标签，请编辑该作品的资料。")
                }
                if !hidden.isEmpty {
                    Section("已删除") {
                        ForEach(hidden) { row in
                            HStack {
                                row.label
                                Spacer()
                                Button("恢复") { action = .restore(row.name) }
                                    .buttonStyle(.borderless)
                            }
                        }
                    }
                }
            }
            .overlay {
                if visible.isEmpty && hidden.isEmpty {
                    if search.isEmpty { ContentUnavailableView("暂无标签", systemImage: "tag") }
                    else { ContentUnavailableView.search(text: search) }
                }
            }
            .searchable(text: $search, prompt: "搜索标签或旧名")
            .navigationTitle(role == .circle ? "管理社团标签" : "管理声优标签")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
            .appPageBackground().appNavigationColors()
            .sheet(item: $merging, onDismiss: {
                action = deferredMerge
                deferredMerge = nil
            }) { source in
                CatalogTagPicker(title: "选择保留的标签", choices: all.filter { $0.name != source.name }) { target in
                    deferredMerge = .merge(source.name, target)
                    merging = nil
                }
            }
            .alert(action?.title ?? "", isPresented: Binding(
                get: { action != nil }, set: { if !$0 { action = nil } }
            ), presenting: action) { operation in
                switch operation {
                case .merge: Button("确认合并", role: .destructive) { commit(operation) }
                case .delete: Button("删除", role: .destructive) { commit(operation) }
                case .restore: Button("恢复") { commit(operation) }
                }
                Button("取消", role: .cancel) {}
            } message: { operation in Text(operation.message) }
            .alert("标签未更新", isPresented: Binding(
                get: { error != nil }, set: { if !$0 { error = nil } }
            )) { Button("好") { error = nil } } message: { Text(error ?? "") }
        }
    }

    private func commit(_ operation: Change) {
        do {
            guard let repository = store.repository else { throw LibraryEditingError.unavailable }
            switch operation {
            case .merge(let from, let into): try repository.mergeCatalogTags(role: role, from: from, into: into)
            case .delete(let name): try repository.setCatalogTagHidden(true, name: name, role: role)
            case .restore(let name): try repository.setCatalogTagHidden(false, name: name, role: role)
            }
            store.reload()
        } catch { self.error = error.localizedDescription }
    }
}
