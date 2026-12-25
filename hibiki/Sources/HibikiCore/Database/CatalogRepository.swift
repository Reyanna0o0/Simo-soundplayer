import Foundation

/// A catalog identity represents one edition. It is never a replacement primary
/// key for work, track, subtitle, playback position or listening history.
public enum CatalogIdentity {
    public static func code(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let value = raw.precomposedStringWithCompatibilityMapping
            .trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard value.range(of: #"^[A-Z]{2}[0-9]{6,12}$"#, options: .regularExpression) != nil else { return nil }
        return value
    }
    public static func scannedCode(_ stored:String?, folder:String, edited:Bool = false) -> String? {
        guard let stored = code(stored), !edited else { return code(stored) }
        let name = (folder as NSString).lastPathComponent
        let tokens = FolderNameParser.literalCodes(in:name)
        guard tokens.count <= 1 else { return nil }
        if let token = tokens.first, token != stored, FolderNameParser.rjCode(from:token) == stored {
            return code(token)
        }
        return stored
    }
    public static func key(code: String?, folder: String) -> String {
        self.code(code) ?? "nas:" + folder
    }
}

public struct CatalogPath: Hashable, Sendable {
    public let source: Int64
    public let path: String
    public init(source: Int64, path: String) { self.source = source; self.path = path }
}

/// Snapshot from the same DB connection as LibraryStore. Derived links are never
/// written back as purchases. Existing works remain individually addressable.
public struct CatalogRelations: Sendable {
    public var explicit: [Int64: String] = [:]
    public var paths: [CatalogPath: Set<Int64>] = [:]
    public var editedTitles = Set<Int64>()
    public var importedCovers = Set<Int64>()
    public var editedCircles = Set<Int64>()
    public var editedActors = Set<Int64>()
    public var editedCodes = Set<Int64>()
    public var favorites: [String: Set<Int64>] = [:]
    public var wanted = Set<String>()
    public init() {}
}

public enum CatalogError: Error, LocalizedError {
    case missing, conflict, alreadyAdded, stale
    public var errorDescription: String? {
        switch self {
        case .missing: return "作品或来源已变化，请刷新目录。"
        case .conflict: return "已有不同的作品编号或关联。请先在作品资料中核对，原记录未改动。"
        case .alreadyAdded: return "这部作品已在媒体库，未重复添加。"
        case .stale: return "入库期间来源或账号已变化，请重新确认。"
        }
    }
}

extension LibraryRepository {
    public func catalogRelations() throws -> CatalogRelations {
        var result = CatalogRelations()
        let rows = try db.query("""
            SELECT w.id, w.title_override, w.circle_name_override, w.seiyuu_names_override,
                   w.rj_code_override, w.cover_asset_path, l.edition, c.value AS imported_cover, a.value AS imported_actors
            FROM work w LEFT JOIN catalog_link l ON l.work_id=w.id
            LEFT JOIN app_setting c ON c.key='catalog.importCover.' || w.id
            LEFT JOIN app_setting a ON a.key='catalog.importActors.' || w.id
            WHERE w.library_kind='collection'
            """)
        for row in rows {
            guard let id = row.int64("id") else { continue }
            result.explicit[id] = row.string("edition")
            if row.string("title_override") != nil { result.editedTitles.insert(id) }
            if let path=row.string("cover_asset_path"), path == row.string("imported_cover") { result.importedCovers.insert(id) }
            if row.string("circle_name_override") != nil { result.editedCircles.insert(id) }
            if let names=row.string("seiyuu_names_override"), names != row.string("imported_actors") {
                result.editedActors.insert(id)
            }
            if row.string("rj_code_override") != nil { result.editedCodes.insert(id) }
        }
        for row in try db.query("""
            SELECT t.work_id, w.source_id, t.file_rel FROM track t JOIN work w ON t.work_id=w.id
            WHERE w.library_kind='collection' AND t.file_path LIKE 'network-track:%'
            """) {
            if let source = row.int64("source_id"), let path = row.string("file_rel"), let work = row.int64("work_id") {
                result.paths[CatalogPath(source:source,path:path), default:[]].insert(work)
            }
        }
        for row in try db.query("SELECT edition,group_id FROM catalog_favorite") {
            if let key=row.string("edition"), let group=row.int64("group_id") {
                result.favorites[key,default:[]].insert(group)
            }
        }
        result.wanted = Set(try db.query("SELECT edition FROM catalog_wanted").compactMap { $0.string("edition") })
        return result
    }

    public func setCatalogFavorite(_ key: String, groups: Set<Int64>) throws {
        guard !key.isEmpty else { throw CatalogError.missing }
        try db.transaction {
            try db.execute("DELETE FROM catalog_favorite WHERE edition=?", [.text(key)])
            for group in groups {
                try db.execute("INSERT INTO catalog_favorite(edition,group_id) VALUES(?,?)", [.text(key), .integer(group)])
            }
        }
    }

    public func setCatalogWanted(_ key: String, wanted: Bool) throws {
        guard !key.isEmpty else { throw CatalogError.missing }
        try db.execute(wanted ? "INSERT OR IGNORE INTO catalog_wanted(edition) VALUES(?)" :
                        "DELETE FROM catalog_wanted WHERE edition=?", [.text(key)])
    }

    /// Recheck at commit time, after the asynchronous NAS metadata requests.
    /// The network transaction owns the just-created candidate; any failure
    /// rolls back its work, tracks, locators, and pending favorite transfer.
    public func linkCatalogWork(_ id: Int64, edition: String, imported: Bool = false,
                                circle: String? = nil, actors: [String] = []) throws {
        try db.transaction {
            guard let existing = try work(id:id), existing.libraryKind == .collection,
                  !edition.isEmpty, CatalogIdentity.code(edition) == edition || edition.hasPrefix("nas:") else {
                throw CatalogError.missing
            }
            let current = try db.query("SELECT edition FROM catalog_link WHERE work_id=?", [.integer(id)]).first?.string("edition")
            if let current, current != edition { throw CatalogError.conflict }
            if let rj = existing.rjCode, !rj.isEmpty, CatalogIdentity.code(rj) != edition { throw CatalogError.conflict }
            let code = CatalogIdentity.code(edition)
            let matches = try db.query("""
                SELECT w.id, w.folder_path, w.rj_code_override, COALESCE(w.rj_code_override,w.rj_code) AS code,l.edition FROM work w
                LEFT JOIN catalog_link l ON w.id=l.work_id WHERE w.library_kind='collection' AND w.id<>?
                """, [.integer(id)])
            if matches.contains(where: { row in
                row.string("edition") == edition || (code != nil && CatalogIdentity.scannedCode(row.string("code"), folder:row.string("folder_path") ?? "", edited:row.string("rj_code_override") != nil) == code)
            }) { throw CatalogError.alreadyAdded }
            if imported {
                // Keep automatic imports distinct from the listener's manual edits.
                if let path = existing.coverAssetPath { try setSetting("catalog.importCover.\(id)", path) }
                let actorJSON = actors.isEmpty ? nil : String(decoding:try JSONEncoder().encode(actors),as:UTF8.self)
                if let actorJSON, code != nil { try setSetting("catalog.importActors.\(id)",actorJSON) }
                try db.execute("UPDATE work SET rj_code=?,circle_name=?,seiyuu_name=?,seiyuu_names_override=? WHERE id=?",
                    [.optional(code),.optional(circle),.optional(actors.isEmpty ? nil : actors.joined(separator:"、")),.optional(actorJSON),.integer(id)])
            }
            if !imported || code == nil {
                try db.execute("INSERT OR REPLACE INTO catalog_link(work_id,edition) VALUES(?,?)", [.integer(id),.text(edition)])
            }
            try transferCatalogFavorites(edition, to:id)
        }
    }

    /// Transfers only a unique match. An ambiguous set of legacy copies is
    /// deliberately left untouched for the user to resolve.
    public func transferCatalogFavorites(_ key: String, to work: Int64) throws {
        try db.transaction {
            try db.execute("""
                INSERT OR IGNORE INTO favorite_membership(work_id,group_id)
                SELECT ?,group_id FROM catalog_favorite WHERE edition=?
                """, [.integer(work),.text(key)])
            if (try db.queryInt("SELECT changes()") ?? 0) > 0 {
                try db.execute("UPDATE work SET favorite=1 WHERE id=?", [.integer(work)])
            }
            try db.execute("DELETE FROM catalog_favorite WHERE edition=?", [.text(key)])
            try setCatalogWanted(key,wanted:false)
        }
    }

    public func detachCatalogLink(workID:Int64) throws {
        try db.execute("DELETE FROM catalog_link WHERE work_id=?", [.integer(workID)])
    }
}
