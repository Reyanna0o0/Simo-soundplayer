import Foundation

/// Import keeps all audio. A version choice only changes section membership.
public enum CatalogGrouping {
    public static let presets = ["MP3", "WAV", "有 SE", "无 SE"]
    public static func initial(_ path: String) -> TrackCategory {
        let folded = path.precomposedStringWithCompatibilityMapping.lowercased()
        if ["特典","おまけ","オマケ","bonus","extra track","附赠","附贈"].contains(where:folded.contains) { return .bonus }
        return TrackCategorizer.classify(relativePath:path) == .bonus ? .bonus : .main
    }
    public static func category(_ path: String) -> TrackCategory {
        let folded = path.precomposedStringWithCompatibilityMapping
        let kind = TrackCategorizer.classify(relativePath: folded)
        if kind == .voiceMessage || folded.lowercased().contains("voice message") { return .bonus }
        // A variant such as 効果音なし is still a main edition. A folder
        // containing standalone effect assets belongs to the extras.
        if kind == .soundEffect && folded.lowercased().split(separator:"/").contains(where:{
            TrackCategorizer.isPureSoundEffectFolder(String($0)) && effect(String($0)) == nil
        }) { return .bonus }
        if ["se","sfx","bgm","効果音","效果音"].contains(((folded as NSString).lastPathComponent as NSString).deletingPathExtension.lowercased()) { return .bonus }
        if kind == .talk { return .talk }
        if initial(folded) == .bonus { return .bonus }
        let stem = (folded as NSString).deletingPathExtension.lowercased()
        if stem.range(of: #"(^|[ /_【\[\-])(extras?|omake|特別音声|附录|番外篇)([ /_\]】\-\d]|$)"#, options: .regularExpression) != nil { return .bonus }
        return .main
    }

    /// Recognize explicit variant markers only. Never split a title just for
    /// containing the letters "se" or treat one track number as a new edition.
    public static func effect(_ path: String) -> String? {
        let value = path.precomposedStringWithCompatibilityMapping.lowercased()
        for (label, pattern) in [
            ("无 SE", #"(?<![a-z])(?:se|効果音|效果音)[\s_\-]*(?:なし|無し|無|ナシ|off\b|无)|(?:无|無|no|without)[\s_\-]*(?:se|効果音|效果音)(?![a-z])"#),
            ("有 SE", #"(?<![a-z])(?:se|効果音|效果音)[\s_\-]*(?:あり|有り|有|アリ|入り|on\b)|(?:有|with)[\s_\-]*(?:se|効果音|效果音)(?![a-z])"#)
        ] where value.range(of:pattern,options:.regularExpression) != nil { return label }
        return nil
    }

    public static func label(_ path: String) -> String {
        let ext = (path as NSString).pathExtension.uppercased()
        let parts = path.split(separator:"/").dropLast().map(String.init).filter {
            $0.precomposedStringWithCompatibilityMapping.range(of: #"(?i)^(?:(?:disc|disk|cd|part|vol|track|tr)[\s._\-]*\d+|第\d+[巻话話章部]|\d{1,3})$"#, options:.regularExpression) == nil
        }
        var components = parts
        if let tag = effect((path as NSString).lastPathComponent), effect(parts.joined(separator:"/")) != tag {
            components.append(tag)
        }
        let stem = components.joined(separator:"/")
        return stem.isEmpty ? ext : stem + " · " + ext
    }

    public static func title(_ label:String) -> String {
        let parts = label.components(separatedBy:" · ")
        guard let ext=parts.last, parts.count == 2 else { return label }
        let path = parts[0].split(separator:"/").map(String.init)
        let names = path.filter { $0.uppercased() != ext && !["本編","本篇","本编","main"].contains($0.lowercased()) }
        if names.isEmpty { return ext }
        let simple = names.count == 1 && names[0].range(of: #"(?i)^(?:本編|本篇|本编)?\s*(?:(?:SE|効果音|效果音)[\s_\-]*(?:なし|無し|無|ナシ|off|无|あり|有り|有|アリ|入り|on)|(?:有|无|無|no|without|with)\s*SE)$"#,options:.regularExpression) != nil
        let name = simple ? (effect(names[0]) ?? names[0]) : names.joined(separator:"/")
        return name+" · "+ext
    }

    public struct Option: Identifiable, Sendable {
        public let id: String
        public let title: String
        public let files: [String]
    }

    public static func options(_ paths: [String]) -> [Option] {
        let sets = Dictionary(grouping: paths.filter { category($0) == .main }, by:label)
        let names = Dictionary(grouping: sets.keys, by:title)
        return sets.map { key, files in
            let name = title(key)
            return Option(id:key,title:names[name]?.count == 1 ? name : key,files:files)
        }.sorted { a,b in
            if a.files.count != b.files.count { return a.files.count > b.files.count }
            let l = (a.files[0] as NSString).pathExtension.lowercased() == "wav"
            let r = (b.files[0] as NSString).pathExtension.lowercased() == "wav"
            if l != r { return l }
            return a.id.localizedStandardCompare(b.id) == .orderedAscending
        }
    }

    public static func version(_ track: TrackRecord) -> String { label(track.relativePath ?? track.fileName) }
    public static func versions(_ tracks:[TrackRecord]) -> [String:[TrackRecord]] {
        Dictionary(grouping: tracks.filter { !$0.isVideo && $0.category == .main && category($0.relativePath ?? $0.fileName) == .main }, by:version)
    }

}

extension LibraryRepository {
    /// The remote locator stays relative to the source root in file_rel.
    /// Classification and version labels must be relative to the work itself.
    public func prepareCatalogTracks(workID:Int64, folder:String) throws {
        try db.transaction {
            let prefix = folder.isEmpty ? "" : folder + "/"
            let tracks = try db.query("SELECT id,file_rel,file_path FROM track WHERE work_id=?", [.integer(workID)])
            guard !tracks.isEmpty else { throw CatalogError.missing }
            for row in tracks {
                guard let id=row.int64("id"), let path=row.string("file_rel"), path.hasPrefix(prefix),
                      path.count > prefix.count, row.string("file_path")?.hasPrefix("network-track:") == true
                else { throw CatalogError.conflict }
                let relative = String(path.dropFirst(prefix.count))
                try db.execute("UPDATE track SET relative_path=?,category=? WHERE id=?",
                    [.text(relative),.text(CatalogGrouping.category(relative).rawValue),.integer(id)])
            }
        }
    }

    public func addCatalogPresets(_ id:Int64) throws {
        try db.transaction {
            let titles = Set(try categories(workID:id).map(\.title))
            for title in CatalogGrouping.presets where !titles.contains(title) {
                _ = try addCustomCategory(workID:id,title:title)
            }
        }
    }

    /// Apply only after an explicit choice. An unrelated hand-edited group,
    /// bonus tracks and the original sort indices must not be rewritten.
    public func chooseMainVersion(_ selected:String, workID:Int64, expected:[Int64]) throws {
        try db.transaction {
            let rows=try tracks(workID:workID)
            guard rows.map(\.id).sorted()==expected.sorted() else { throw LibraryEditingError.staleTrackOrder }
            let groups=CatalogGrouping.versions(rows)
            guard groups.count>1, groups[selected] != nil else { throw LibraryEditingError.missingCategory }
            let known=try categories(workID:workID)
            let movable=Set(known.filter { CatalogGrouping.presets.contains($0.title) || $0.title.hasPrefix("版本 · ") }.map(\.key)+["main"])
            for (label, tracks) in groups.sorted(by:{ $0.key < $1.key }) {
                let eligible = tracks.filter { movable.contains($0.effectiveCategoryKey) }
                guard !eligible.isEmpty else { continue }
                let key: String
                if label==selected { key = "main" }
                else {
                    let short = CatalogGrouping.title(label)
                    let unique = groups.keys.filter { CatalogGrouping.title($0) == short }.count == 1
                    let title = unique && CatalogGrouping.presets.contains(short) ? short : "版本 · " + (unique ? short : label)
                    key = try addCustomCategory(workID:workID,title:title).key
                }
                for track in eligible {
                    try db.execute("UPDATE track SET category_override=? WHERE work_id=? AND id=?",
                                   [.text(key),.integer(workID),.integer(track.id)])
                }
            }
        }
    }
}


extension CatalogGrouping {
    /// The complete directory below the work distinguishes SEあり/WAV from SEなし/WAV.
    /// File names, codecs and disc numbers never change this identity.
    public static func directory(_ path: String) -> String? {
        guard let end = path.lastIndex(of: "/"), end != path.startIndex else { return nil }
        let name = String(path[..<end])
        return name.isEmpty || name == "." ? nil : name
    }

    public static func folderOptions(_ paths: [String]) -> [Option] {
        let rows = Dictionary(grouping: paths, by: directory)
        return rows.compactMap { name, files in
            guard let name else { return nil }
            return Option(id: name, title: name, files: files.sorted(by: NaturalSort.compare))
        }.sorted { NaturalSort.compare($0.title, $1.title) }
    }
}

extension LibraryRepository {
    /// Match literal names. Reuse an existing group without renaming it or
    /// touching the saved order. Add new groups in a single database write.
    func directoryKeys(workID: Int64, names: Set<String>) throws -> [String: String] {
        guard !names.isEmpty else { return [:] }
        let groups = try categories(workID: workID)
        var keys = Dictionary(groups.map { ($0.title, $0.key) }, uniquingKeysWith: { first, _ in first })
        var custom = groups.filter { !$0.isBuiltin }
        var order = (custom.map(\.sortOrder).max() ?? WorkCategory.builtins.count) + 1
        let missing = names.filter { keys[$0] == nil }.sorted(by: NaturalSort.compare)
        for name in missing {
            let key = "custom_folder_" + UUID().uuidString
            keys[name] = key
            custom.append(WorkCategory(key: key, title: name, sortOrder: order, isBuiltin: false))
            order += 1
        }
        if !missing.isEmpty { try saveCustomCategories(workID: workID, custom) }
        return keys
    }

    /// New imports or explicit regrouping only. Leave individual edits,
    /// independently added files and unrelated groups alone.
    public func groupByDirectories(workID: Int64, main: String? = nil, expected: [Int64]? = nil,
                                   includeAttachments: Bool = true) throws {
        try db.transaction {
            let rows = try tracks(workID: workID)
            if let expected, Set(rows.map(\.id)) != Set(expected) { throw LibraryEditingError.staleTrackOrder }
            let groups = try categories(workID: workID)
            let titles = Dictionary(uniqueKeysWithValues: groups.map { ($0.key, $0.title) })
            let audio: [(Int64, String)] = rows.compactMap { row in
                guard !row.isVideo, row.assetRelativePath == nil, let path = row.relativePath,
                      let folder = CatalogGrouping.directory(path) else { return nil }
                if let key = row.categoryOverride, key != "main" {
                    let title = titles[key] ?? ""
                    guard title == folder || title.hasPrefix("版本 · ") ||
                          (CatalogGrouping.presets.contains(title) && !key.hasPrefix("custom_folder_")) else { return nil }
                }
                return (row.id, folder)
            }
            if let main, !audio.contains(where: { $0.1 == main }) { throw LibraryEditingError.missingCategory }
            let files: [(Int64, String)] = try includeAttachments ? attachmentRecords(workID: workID).compactMap { row in
                guard row.assetRelativePath == nil, row.categoryKey == WorkCategory.attachments.key,
                      let folder = CatalogGrouping.directory(row.attachment.relativePath) else { return nil }
                return (row.id, folder)
            } : []
            let names = Set(audio.map(\.1).filter { $0 != main } + files.map(\.1))
            let keys = try directoryKeys(workID: workID, names: names)
            for (id, folder) in audio {
                guard let key = folder == main ? "main" : keys[folder] else { continue }
                try setCategoryOverride(workID: workID, trackIDs: [id], key: key)
            }
            for (id, folder) in files {
                if let key = keys[folder] {
                    try db.execute("UPDATE work_attachment SET category_key=? WHERE work_id=? AND id=?",
                                   [.text(key), .integer(workID), .integer(id)])
                }
            }
        }
    }
}
