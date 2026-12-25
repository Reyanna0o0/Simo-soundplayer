import Foundation

/// Names are scoped by role. Width, punctuation, case and inner spaces may distinguish
/// different artists. Only a user-confirmed merge makes one spelling an alias of another.
public enum CatalogTagRole: String, Sendable, Hashable { case circle, actor }

public enum CatalogTagRegistry {
    public static let schemaSQL = """
    CREATE TABLE catalog_tag (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        role TEXT NOT NULL CHECK (role IN ('circle','actor')),
        name TEXT NOT NULL CHECK (name <> ''),
        hidden INTEGER NOT NULL DEFAULT 0 CHECK (hidden IN (0,1)),
        merged_into INTEGER,
        UNIQUE(role, name), UNIQUE(id, role),
        CHECK (merged_into IS NULL OR merged_into <> id),
        FOREIGN KEY(merged_into, role) REFERENCES catalog_tag(id, role)
    );
    CREATE INDEX catalog_tag_target ON catalog_tag(merged_into);
    CREATE TABLE catalog_tag_pending (
        work_id INTEGER PRIMARY KEY REFERENCES work(id) ON DELETE CASCADE
    );
    INSERT INTO catalog_tag_pending SELECT id FROM work WHERE library_kind = 'collection';
    CREATE TRIGGER catalog_tag_insert AFTER INSERT ON work WHEN NEW.library_kind = 'collection'
    BEGIN
        INSERT INTO catalog_tag_pending VALUES(NEW.id) ON CONFLICT(work_id) DO NOTHING;
    END;
    CREATE TRIGGER catalog_tag_update AFTER UPDATE OF library_kind, circle_name, circle_name_override,
        seiyuu_name, seiyuu_names_override ON work WHEN NEW.library_kind = 'collection'
    BEGIN
        INSERT INTO catalog_tag_pending VALUES(NEW.id) ON CONFLICT(work_id) DO NOTHING;
    END;
    """

    public static func spelling(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping
    }
}

public struct CatalogTagRecord: Identifiable, Hashable, Sendable {
    public let id: Int64
    public let role: CatalogTagRole
    public let name: String
    public let aliases: [String]
    public let hidden: Bool
}

/// One snapshot for an entire presentation pass. Never query SQLite per card.
public struct CatalogTagIndex: Sendable {
    public private(set) var records: [CatalogTagRecord] = []
    private var byName: [CatalogTagRole: [String: Int]] = [:]
    fileprivate var needsMappedSearch = false
    public init() {}

    fileprivate init(rows: [SQLRow]) {
        let aliases = Dictionary(grouping: rows.filter { $0.int64("merged_into") != nil },
                                 by: { $0.int64("merged_into")! })
        for row in rows where row.int64("merged_into") == nil {
            guard let id = row.int64("id"), let role = row.string("role").flatMap(CatalogTagRole.init),
                  let name = row.string("name") else { continue }
            let record = CatalogTagRecord(id: id, role: role, name: name,
                aliases: (aliases[id] ?? []).compactMap { $0.string("name") }, hidden: row.int("hidden") == 1)
            let position = records.count
            records.append(record)
            byName[role, default: [:]][name] = position
            for alias in record.aliases { byName[role, default: [:]][alias] = position }
            if !record.aliases.isEmpty || record.hidden { needsMappedSearch = true }
        }
    }

    public func record(_ value: String, role: CatalogTagRole) -> CatalogTagRecord? {
        byName[role]?[CatalogTagRegistry.spelling(value)].map { records[$0] }
    }

    /// Unknown catalog-only names remain visible without copying a user's whole
    /// purchase history into the local tag table. Deleted names stay suppressed.
    public func name(_ value: String?, role: CatalogTagRole) -> String? {
        guard let value else { return nil }
        let key = CatalogTagRegistry.spelling(value)
        guard !key.isEmpty else { return nil }
        guard let position = byName[role]?[key] else { return key }
        return records[position].hidden ? nil : records[position].name
    }

    public func names(_ values: [String], role: CatalogTagRole) -> [String] {
        var seen: Set<String> = []
        return values.compactMap { name($0, role: role) }.filter { seen.insert($0).inserted }
    }

    public func applying(to original: WorkRecord) -> WorkRecord {
        guard original.libraryKind == .collection else { return original }
        var work = original
        work.circleName = name(original.circleName, role: .circle)
        work.seiyuuNames = names(original.seiyuuNames, role: .actor)
        work.seiyuuName = work.seiyuuNames.isEmpty ? nil : work.seiyuuNames.joined(separator: "、")
        return work
    }

    /// Apply aliases before ranking to avoid attributing the same play twice.
    public func applying(to original: PlayStatRow) -> PlayStatRow {
        guard original.libraryKind == .collection else { return original }
        var row = original
        row.circleName = name(original.circleName, role: .circle)
        row.seiyuuNames = names(original.seiyuuNames, role: .actor)
        return row
    }

    public func searchTerms(for work: WorkRecord) -> [String] {
        var terms: [String] = []
        func include(_ spelling: String?, _ role: CatalogTagRole) {
            guard let value = name(spelling, role: role) else { return }
            terms.append(value)
            if let tag = record(value, role: role) { terms += tag.aliases }
        }
        include(work.circleName, .circle)
        for actor in work.seiyuuNames { include(actor, .actor) }
        return terms
    }
}

public enum CatalogTagError: LocalizedError {
    case empty, stale, sameName, deleted(String)
    public var errorDescription: String? {
        switch self {
        case .empty: return "请输入标签名称。"
        case .stale: return "标签已变更，请重新选择。"
        case .sameName: return "两个名称已经属于同一个标签。"
        case .deleted(let name): return "「\(name)」已删除。请先在「管理标签」的「已删除」中恢复。"
        }
    }
}

public extension LibraryRepository {
    /// Consume only new/edited works. This respects explicit empty overrides and the
    /// existing distinction between legacy compound names and a JSON actor array.
    func catalogTagIndex() throws -> CatalogTagIndex {
        if try db.queryInt("SELECT 1 FROM catalog_tag_pending LIMIT 1") != nil {
            try db.transaction {
                let rows = try db.query("""
                    SELECT COALESCE(w.circle_name_override, w.circle_name) AS circle,
                           w.seiyuu_names_override AS actors, w.seiyuu_name AS original
                    FROM catalog_tag_pending p JOIN work w ON p.work_id = w.id
                    WHERE w.library_kind = 'collection'
                    """)
                var unique: [CatalogTagRole: Set<String>] = [:]
                let decoder = JSONDecoder()
                for row in rows {
                    if let circle = row.string("circle") { unique[.circle, default: []].insert(circle) }
                    let names = row.string("actors").flatMap { try? decoder.decode([String].self, from: Data($0.utf8)) }
                        ?? row.string("original").map(FolderClassifier.performerNames) ?? []
                    unique[.actor, default: []].formUnion(names)
                }
                for (role, names) in unique {
                    for name in names { try insertTagIfMissing(name, role: role) }
                }
                try db.execute("DELETE FROM catalog_tag_pending")
            }
        }
        return try readTagIndex()
    }

    /// Call inside the same transaction as updateWorkMetadata. Do not recreate
    /// hidden spellings from a rescan, remote metadata or a stale edit sheet.
    func registerEditedTags(circle: String, actors: [String]) throws {
        try db.transaction {
            for (role, names) in [(CatalogTagRole.circle,[circle]), (.actor,actors)] {
                for name in names {
                    let spelling = CatalogTagRegistry.spelling(name)
                    guard !spelling.isEmpty else { continue }
                    try insertTagIfMissing(spelling, role: role)
                    if let row = try tagTarget(spelling, role: role), row.int("hidden") == 1 {
                        throw CatalogTagError.deleted(row.string("name") ?? spelling)
                    }
                }
            }
        }
    }

    /// Redirect every earlier alias in the same transaction. The target's ID,
    /// source spelling, work IDs, metadata overrides and media files stay intact.
    func mergeCatalogTags(role: CatalogTagRole, from old: String, into new: String) throws {
        try db.transaction {
            let source = try requireTag(old, role: role)
            let destination = try requireTag(new, role: role)
            guard source != destination else { throw CatalogTagError.sameName }
            try db.execute("UPDATE catalog_tag SET merged_into = ? WHERE role = ? AND (id = ? OR merged_into = ?)",
                           [.integer(destination), .text(role.rawValue), .integer(source), .integer(source)])
        }
    }

    /// Deletion is reversible. Keep a tombstone so re-syncing the same spelling
    /// cannot silently tag all of the user's works again.
    func setCatalogTagHidden(_ hidden: Bool, name: String, role: CatalogTagRole) throws {
        try db.transaction {
            let id = try requireTag(name, role: role, expectingHidden: !hidden)
            try db.execute("UPDATE catalog_tag SET hidden = ? WHERE id = ?", [.integer(hidden), .integer(id)])
        }
    }

    /// Preserve the old SQL path until a merge/deletion makes stored and displayed
    /// names differ. Search both canonical and historical names in that case.
    func catalogWorks(filter: WorkFilter = .all, sort: WorkSortOrder = .addedRecently,
                      searchText: String? = nil, libraryKind: MediaLibraryKind,
                      tags: CatalogTagIndex) throws -> [WorkRecord] {
        let text = (searchText ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard libraryKind == .collection, !text.isEmpty, tags.needsMappedSearch else {
            return try works(filter: filter, sort: sort, searchText: searchText, libraryKind: libraryKind)
        }
        return try works(filter: filter, sort: sort, libraryKind: libraryKind).filter { work in
            ([work.title, work.rjCode ?? ""] + tags.searchTerms(for: work))
                .contains { $0.localizedCaseInsensitiveContains(text) }
        }
    }

    private func readTagIndex() throws -> CatalogTagIndex {
        try CatalogTagIndex(rows: db.query("SELECT id, role, name, merged_into, hidden FROM catalog_tag ORDER BY name"))
    }

    private func insertTagIfMissing(_ value: String, role: CatalogTagRole) throws {
        let key = CatalogTagRegistry.spelling(value)
        guard !key.isEmpty else { return }
        try db.execute("INSERT INTO catalog_tag(role,name) VALUES(?,?) ON CONFLICT(role,name) DO NOTHING",
                       [.text(role.rawValue), .text(key)])
    }

    private func tagTarget(_ name: String, role: CatalogTagRole) throws -> SQLRow? {
        try db.query("""
            SELECT t.id, t.name, t.hidden FROM catalog_tag n
            JOIN catalog_tag t ON t.id = COALESCE(n.merged_into, n.id)
            WHERE n.role = ? AND n.name = ?
            """, [.text(role.rawValue), .text(name)]).first
    }

    private func requireTag(_ name: String, role: CatalogTagRole, expectingHidden: Bool = false) throws -> Int64 {
        let key = CatalogTagRegistry.spelling(name)
        guard !key.isEmpty else { throw CatalogTagError.empty }
        // A catalog-only tag becomes persistent at the user's first explicit action.
        if !expectingHidden { try insertTagIfMissing(key, role: role) }
        guard let row = try tagTarget(key, role: role), let id = row.int64("id"),
              row.string("name") == key, (row.int("hidden") == 1) == expectingHidden else {
            throw CatalogTagError.stale
        }
        return id
    }
}
