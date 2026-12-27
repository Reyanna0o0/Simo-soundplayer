import Foundation

extension LibraryRepository {
    /// One query for all saved indicators. Join on the opaque work identity so
    /// deleting a work and reusing a numeric ID cannot resurrect a notification.
    func networkUpdateNotices() throws -> [(Int64, Int64, String, String)] {
        try db.query("""
            SELECT w.id,w.source_id,a.value,f.value AS folder FROM app_setting a
            JOIN work w ON a.key='nasNotice.v1.' || w.folder_path
            JOIN app_setting f ON f.key='networkFiles.' || w.folder_path
            WHERE w.folder_path LIKE 'network-work:%' AND a.value <> ''
            """).compactMap { row in
                guard let id = row.int64("id"), let source = row.int64("source_id"),
                      let value = row.string("value"), let ref = row.string("folder") else { return nil }
                return (id, source, value, ref)
            }
    }

    func networkBindings(workID: Int64) throws -> [(Int64, String, String)] {
        try db.query("""
            SELECT t.id,t.file_path,a.value FROM track t
            LEFT JOIN app_setting a ON a.key='networkTrack.' || t.id
            WHERE t.work_id=? AND t.file_path LIKE 'network-track:%'
            """, [.integer(workID)]).map { row in
                guard let id = row.int64("id"), let path = row.string("file_path"),
                      let value = row.string("value") else { throw CatalogError.stale }
                return (id, path, value)
            }
    }

    func networkOwners(sourceID: Int64, root: String = "") throws -> [String:Int64] {
        var result: [String:Int64] = [:]
        var sql = """
            SELECT t.work_id,t.file_rel FROM track t JOIN work w ON w.id=t.work_id
            WHERE w.source_id=? AND t.file_path LIKE 'network-track:%'
            """
        var arguments: [SQLValue] = [.integer(sourceID)]
        if !root.isEmpty {
            // Avoid materializing every track on the server per selected work.
            // Use a literal prefix, including the slash, even with % or _ in names.
            sql += " AND instr(t.file_rel, ?) = 1"
            arguments.append(.text(root + "/"))
        }
        for row in try db.query(sql, arguments) {
            if let path = row.string("file_rel"), let id = row.int64("work_id") { result[path] = id }
        }
        return result
    }

    /// Set only the new rows' group and order. Reuse a main folder or a
    /// renamed directory group only if the old tracks agree on that group.
    public func appendNetworkAudio(workID: Int64, sourceID: Int64, root: String,
                                   tracks: [NetworkImportTrack]) throws {
        guard !tracks.isEmpty else { return }
        try db.transaction {
            guard tracks.count <= 500, let work = try work(id: workID), work.sourceID == sourceID,
                  work.folderPath.hasPrefix("network-work:"), try setting("networkFiles." + work.folderPath) != nil,
                  let source = try sources(includeDisabled: true).first(where: { $0.id == sourceID }),
                  source.enabled, [.smb,.webdav].contains(source.type) else { throw LibraryEditingError.unavailable }
            let prefix = root.isEmpty ? "" : root + "/"
            let existing = try self.tracks(workID: workID)
            let excluded = try excludedFiles(workID: workID, kind: "track")
            var taken = Set(try networkOwners(sourceID: sourceID, root:root).keys)
            var relative: [String] = []
            for item in tracks {
                let path = item.relativePath
                let local = String(path.dropFirst(prefix.count))
                guard path.hasPrefix(prefix), !local.isEmpty, !item.name.isEmpty, !item.resourceJSON.isEmpty,
                      !path.components(separatedBy: "/").contains(where: { $0.isEmpty || $0 == "." || $0 == ".." }),
                      item.name == (path as NSString).lastPathComponent, (item.byteCount ?? 1) > 0,
                      !excluded.contains(local), !excluded.contains(path), taken.insert(path).inserted else {
                    throw CatalogError.conflict
                }
                relative.append(local)
            }
            let valid = Set(try categories(workID: workID).map(\.key))
            var directories: [String:Set<String>] = [:]
            var mainFolders = Set<String>()
            for row in existing where row.filePath.hasPrefix("network-track:") {
                guard let path = row.relativePath, let dir = CatalogGrouping.directory(path) else { continue }
                directories[dir, default: []].insert(row.effectiveCategoryKey)
                if row.categoryOverride == "main" { mainFolders.insert(dir) }
            }
            var groups: [String:String] = [:]
            let names = Set(relative.compactMap(CatalogGrouping.directory))
            for dir in names {
                // A single selected main directory remains main when a listener
                // has moved individual tracks out of it. Never move them back.
                if mainFolders.count == 1, mainFolders.contains(dir) {
                    groups[dir] = "main"
                    continue
                }
                if let choices = directories[dir], choices.count == 1, let key = choices.first,
                   valid.contains(key), key == "main" || key.hasPrefix("custom_folder_") {
                    groups[dir] = key
                }
            }
            groups.merge(try directoryKeys(workID: workID, names: names.subtracting(groups.keys))) { first, _ in first }
            let index = (existing.map(\.trackIndex).max() ?? -1) + 1
            let order = try nextMediaOrder(workID: workID)
            for (i,item) in tracks.enumerated() {
                let local = relative[i]
                let key = CatalogGrouping.directory(local).flatMap { groups[$0] }
                try db.execute("""
                    INSERT INTO track(work_id,file_name,file_path,relative_path,file_rel,file_type,
                        track_index,sort_order,file_size,file_mtime,created_at,category,category_override)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, [.integer(workID),.text(item.name),.text("network-track:" + UUID().uuidString),
                          .text(local),.text(item.relativePath),.text(item.fileType),.integer(index+i),.integer(order+i),
                          item.byteCount.map(SQLValue.integer) ?? .null, item.modifiedAt.map { SQLValue($0) } ?? .null,
                          SQLValue(Date()),.text(CatalogGrouping.category(local).rawValue),.optional(key)])
                try setSetting("networkTrack.\(db.lastInsertRowID)", item.resourceJSON)
            }
        }
    }
}
