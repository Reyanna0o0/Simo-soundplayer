import SwiftUI

enum LibrarySection: String, CaseIterable {
    case works = "作品", circles = "社团", performers = "声优", favorites = "收藏"
}

struct LibraryTag: Hashable, Identifiable {
    let section: LibrarySection
    let name: String?
    var id: Self { self }
    var title: String { name ?? L10n.text("待填写") }
    var orderID: String { Self.orderID(name: name) }
    static func orderID(name: String?) -> String { name.map { "name:" + $0 } ?? "missing" }

    static func names(for work: WorkRecord, section: LibrarySection) -> [String] {
        let values = section == .circles ? [work.circleName ?? ""] : work.seiyuuNames
        return values.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
    }

    func contains(_ work: WorkRecord) -> Bool {
        let names = Self.names(for: work, section: section)
        return name.map(names.contains) ?? names.isEmpty
    }
}

struct LibraryTagSymbol: View {
    let section: LibrarySection

    var body: some View {
        let symbol = Image(systemName: section == .circles ? "person.3" : "mic")
        if AppTheme.isPurple { symbol.foregroundStyle(AppTheme.iconTint) }
        else { symbol }
    }
}

struct LibraryTagView: View {
    @EnvironmentObject private var store: LibraryStore
    enum Filter: Equatable {
        case library(MediaLibraryKind, String, WorkFilter)
        case catalog(CatalogScope?, String, Bool)
    }

    // Keep row offsets tied to the same tags until editing ends. A refresh may
    // add people mid-drag. The store still validates each move against live IDs.
    private typealias Entry = (tag: LibraryTag, count: Int)
    @State private var editingRows: [Entry]?
    private var ordering: Bool { editingRows != nil }
    @State private var message: String?
    let section: LibrarySection
    let works: [WorkRecord]
    // The local media library continues to count its actual records. Only the
    // catalog passes confirmed version links, scoped separately to each tag.
    var editionGroups: [Int64: UUID] = [:]
    let filter: Filter
    let onSelect: (LibraryTag) -> Void
    private var scope: DirectoryOrderScope { section == .circles ? .circles : .performers }

    private var entries: [Entry] {
        var counts = [LibraryTag: Int]()
        var editions = [LibraryTag: Set<UUID>]()
        for work in works {
            let names = Set(LibraryTag.names(for: work, section: section))
            func count(_ name: String?) {
                let tag = LibraryTag(section: section, name: name)
                if let group = editionGroups[work.id], !editions[tag, default: []].insert(group).inserted { return }
                counts[tag, default: 0] += 1
            }
            if names.isEmpty { count(nil) }
            for name in names { count(name) }
        }
        let alphabetical = counts.map { (tag: $0.key, count: $0.value) }.sorted {
            if $0.tag.name == nil { return false }
            if $1.tag.name == nil { return true }
            return NaturalSort.compare($0.tag.title, $1.tag.title)
        }
        let byID = Dictionary(uniqueKeysWithValues: alphabetical.map { ($0.tag.orderID, $0) })
        return store.directoryOrder(alphabetical.map { $0.tag.orderID }, scope: scope).compactMap { byID[$0] }
    }

    var body: some View {
        let displayed = editingRows ?? entries
        return List {
            HStack {
                if !ordering { CatalogTagManagementButton(section: section, works: works) }
                Spacer()
                Button(ordering ? L10n.text("完成") : L10n.text("调整顺序")) {
                    editingRows = ordering ? nil : displayed
                }
                .disabled(displayed.count < 2 && !ordering)
                .accessibilityIdentifier("directoryOrderToggle")
            }.porcelainPlainRow()
            ForEach(displayed, id: \.tag) { entry in
                Button { onSelect(entry.tag) } label: {
                    HStack(spacing: 12) {
                        LibraryTagSymbol(section: section).frame(width: 24)
                        Text(entry.tag.title).foregroundStyle(AppTheme.primaryText)
                        Spacer()
                        Text("\(entry.count) 部").foregroundStyle(AppTheme.secondaryText)
                        Image(systemName: "chevron.right").font(.caption).foregroundStyle(AppTheme.tertiaryText)
                    }
                    .padding(.leading, section == .circles ? 10 : 0)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
                }.buttonStyle(.plain)
                .accessibilityIdentifier("directoryRow-\(entry.tag.orderID)")
                .porcelainPlainRow()
            }
            .onMove { source, destination in
                let original = displayed.map { $0.tag.orderID }
                var moved = displayed
                moved.move(fromOffsets: source, toOffset: destination)
                do {
                    try store.orderDirectory(scope, ids: moved.map { $0.tag.orderID }, visibleIDs: original)
                    if ordering { editingRows = moved }
                } catch {
                    editingRows = nil
                    message = error.localizedDescription
                }
            }
        }.listStyle(.plain)
            .porcelainListBackground(AppTheme.card)
            .environment(\.editMode, .constant(ordering ? .active : .inactive))
            .onChange(of: section) { _, _ in editingRows = nil }
            .onChange(of: filter) { _, _ in editingRows = nil }
            .onDisappear { editingRows = nil }
            .alert("调整顺序", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("好") { message = nil }
            } message: { Text(message ?? "") }
    }
}
