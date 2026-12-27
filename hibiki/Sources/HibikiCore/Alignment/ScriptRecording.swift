import Foundation

/// 音轨按作品内路径比较。格式目录可以在盘号外面，不能抹掉盘号、语言、特典或音效版本。
public struct ScriptRecording {
    struct Key: Hashable {
        let work: Int64
        let path: [String]
    }
    let strict: Key
    let format: String
    let usable: Bool

    init(_ track: TrackRecord) {
        let ext = track.fileType.lowercased()
        format = ext
        let path = track.relativePath ?? track.filePath
        let parts = path.split(separator: "/").map { Self.normalized(String($0)) }
        let stem = Self.normalized((track.fileName as NSString).deletingPathExtension)
        let dirs = parts.dropLast().compactMap { folder -> String? in
            let plain = folder.trimmingCharacters(in: Self.wrappers)
            if plain == ext { return nil }
            // “WAV 有SE” and “MP3 有SE” differ only in encoding. Keep
            // the effect tag and every disc, language and edition component.
            guard Self.encodings.contains(ext), plain.hasPrefix(ext) || plain.hasSuffix(ext) else { return folder }
            let remainder = plain.hasPrefix(ext) ? plain.dropFirst(ext.count) : plain.dropLast(ext.count)
            let marker = String(remainder).trimmingCharacters(in: Self.wrappers)
            guard !marker.isEmpty, Self.removingEffect(marker).isEmpty else { return folder }
            return marker
        }
        let components = dirs + [stem]
        let valid = !track.isVideo && !stem.isEmpty && !ext.isEmpty &&
            !path.hasPrefix("network-track:") && !parts.contains("..") &&
            (track.fileName as NSString).pathExtension.lowercased() == ext
        usable = valid
        strict = Key(work: track.workID, path: components)
    }

    // 只在手动核对时计算宽松匹配，不能用它自动保存台本或复用时间轴。
    var possible: Key? {
        guard usable else { return nil }
        let reduced = strict.path.map(Self.removingEffect)
        guard reduced.last?.isEmpty == false else { return nil }
        return Key(work: strict.work, path: reduced.filter { !$0.isEmpty })
    }

    func sameSource(as other: Self) -> Bool { usable && other.usable && strict == other.strict }

    private static func normalized(_ value: String) -> String {
        value.folding(options: [.caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .precomposedStringWithCanonicalMapping.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func removingEffect(_ part: String) -> String {
        guard CatalogGrouping.effect(part) != nil else { return part }
        let pattern = #"(?<![a-z])(?:(?:se|効果音|效果音)[\s_\-]*(?:なし|無し|無|ナシ|off|无|あり|有り|有|アリ|入り|on)|(?:无|無|no|without|有|with)[\s_\-]*(?:se|効果音|效果音))(?![a-z])"#
        return part.replacingOccurrences(of: pattern, with: "", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "【】[]() -_."))
    }

    static func titleKey(_ value: String) -> String {
        normalized(value).trimmingCharacters(in: CharacterSet(charactersIn: " ._-:"))
    }
    static func audioTitle(_ name: String) -> String {
        let stem = normalized((name as NSString).deletingPathExtension)
        if let marker = ScriptSectioner.parseMarker(stem) { return titleKey(marker.title) }
        return titleKey(stem.replacingOccurrences(of: #"^[0-9]{1,3}[\s._\-]+"#, with: "", options: .regularExpression))
    }

    /// 台本在 台本/CD 2，录音在 WAV/Disc02。只认可独立的盘号目录，不从作品名或曲号推测。
    private static func discNumbers(in path: String) -> Set<Int> {
        let tags = ["disc", "disk", "cd"]
        return Set(path.split(separator: "/").dropLast().compactMap { component in
            let name = normalized(String(component)).trimmingCharacters(in: CharacterSet(charactersIn: "【】[]() "))
            guard let tag = tags.first(where: { name.hasPrefix($0) }) else { return nil }
            let text = name.dropFirst(tag.count).drop(while: { " -_.".contains($0) })
            guard (1...3).contains(text.count), text.allSatisfy(\.isNumber) else { return nil }
            return Int(text)
        })
    }

    // Only use edition labels from the original work path. A UI group called
    // 本篇, a song title containing "wav", or the script's own extension is not a format.
    private static let encodings: Set<String> = ["wav", "mp3", "flac", "aac", "m4a", "ogg", "opus", "aif", "aiff", "alac"]
    private static let wrappers = CharacterSet(charactersIn: "【】[]() -_.")
    static func scriptFormat(_ path: String) -> String? {
        let found = Set(path.split(separator: "/").dropLast().compactMap { component -> String? in
            let part = normalized(String(component)).trimmingCharacters(in: wrappers)
            let format = removingEffect(part).trimmingCharacters(in: wrappers)
            return encodings.contains(format) ? format : nil
        })
        return found.count == 1 ? found.first : nil
    }

    public static func hasVersionMarker(_ path: String) -> Bool {
        scriptFormat(path) != nil || CatalogGrouping.effect(path) != nil || !discNumbers(in: path).isEmpty
    }

    /// 先按台本所在目录、内容类型和明确版本缩小范围。只有无版本标记的公共台本
    /// 才参考用户选择的本篇，并带回本篇同录音的编码副本。
    public static func scope(_ tracks: [TrackRecord], scriptPath: String, preferMain: Bool) -> [TrackRecord] {
        let effect = CatalogGrouping.effect(scriptPath)
        let category = CatalogGrouping.category(scriptPath)
        let discs = discNumbers(in: scriptPath)
        let encoding = scriptFormat(scriptPath)
        let eligible = tracks.filter { track in
            let path = track.relativePath ?? track.fileName
            if let encoding, normalized(track.fileType) != encoding { return false }
            if !discs.isEmpty, discNumbers(in: track.relativePath ?? track.filePath) != discs { return false }
            if let effect, CatalogGrouping.effect(path) != effect { return false }
            if category == .bonus || category == .talk { return CatalogGrouping.category(path) == category }
            return true
        }
        guard preferMain, category == .main, effect == nil, discs.isEmpty else { return eligible }
        let main = eligible.filter { $0.categoryOverride == "main" && CatalogGrouping.category($0.relativePath ?? $0.fileName) == .main }
        guard !main.isEmpty else { return eligible }
        let keys = Set(main.map { ScriptRecording($0).strict })
        return eligible.filter { $0.categoryOverride == "main" || keys.contains(ScriptRecording($0).strict) }
    }
}

/// 只为同作品、同盘、同名音轨提供手动复用选项。遇到冲突的段落时不预选任何一段。
public struct ScriptVersionIndex {
    private let candidates: [ScriptRecording.Key: [TrackRecord]]
    private let keys: [Int64: ScriptRecording.Key]
    public init(tracks: [TrackRecord]) {
        var index: [Int64: ScriptRecording.Key] = [:]
        var grouped: [ScriptRecording.Key: [TrackRecord]] = [:]
        for track in tracks where index[track.id] == nil {
            guard let key = ScriptRecording(track).possible else { continue }
            index[track.id] = key
            grouped[key, default: []].append(track)
        }
        keys = index
        candidates = grouped
    }

    public func suggestions(for rows: [ScriptImportAssignment]) -> [ScriptImportAssignment] {
        let used = Set(rows.compactMap(\.trackID))
        var sources: [ScriptRecording.Key: ScriptSection] = [:]
        var conflicts = Set<ScriptRecording.Key>()
        var order: [ScriptRecording.Key] = []
        for row in rows {
            guard let track = row.trackID, let key = keys[track], (candidates[key]?.count ?? 0) > 1 else { continue }
            // 先去掉印刷时间再比较，以便同一台本分两次添加其他版本。
            var text = row.section
            if text.lines.contains(where: { $0.printedStartMS != nil || $0.printedEndMS != nil }) {
                for index in text.lines.indices {
                    text.lines[index].printedStartMS = nil
                    text.lines[index].printedEndMS = nil
                }
            }
            if let previous = sources[key] {
                if previous != text { conflicts.insert(key) }
            } else {
                order.append(key)
                sources[key] = text
            }
        }
        var result: [ScriptImportAssignment] = []
        let startID = (rows.map(\.id).max() ?? -1) + 1
        for key in order where !conflicts.contains(key) {
            guard let section = sources[key] else { continue }
            for other in candidates[key] ?? [] where !used.contains(other.id) {
                result.append(ScriptImportAssignment(id: startID + result.count, section: section, trackID: other.id,
                    explanation: InterfaceLocalization.text("共用台本文字")))
            }
        }
        return result
    }
}
