import Foundation

/// 每个音频版本有独立的预览行。手改目标后行号仍稳定。
public struct ScriptImportAssignment: Identifiable, Equatable, Sendable {
    public let id: Int
    public var section: ScriptSection
    public var trackID: Int64?
    public var explanation: String
}

public enum ScriptImportPlan {
    public static func make(sections: [ScriptSection], tracks: [TrackRecord]) -> [ScriptImportAssignment] {
        let numberedTracks = Dictionary(grouping: tracks) { ScriptSectioner.trackNumber(fromFileName: $0.fileName) }
        let numberedSections = Dictionary(grouping: sections.compactMap(\.trackNumber), by: { $0 })
        var rows: [ScriptImportAssignment] = []

        for section in sections {
            let matches: [TrackRecord]
            let reason: String
            if let number = section.trackNumber {
                var candidates = numberedTracks[number] ?? []
                // 盘内重号时可用章节标题进一步确认，不能只凭相邻位置猜测。
                if candidates.count > 1, !section.title.isEmpty {
                    let title = ScriptRecording.titleKey(section.title)
                    let exact = candidates.filter { ScriptRecording.audioTitle($0.fileName) == title }
                    if !title.isEmpty, !exact.isEmpty { candidates = exact }
                }
                if numberedSections[number]?.count == 1, sameRecording(candidates) {
                    matches = candidates
                    reason = InterfaceLocalization.text("已按轨道号 \(number) 匹配")
                } else {
                    matches = []
                    reason = candidates.isEmpty ? InterfaceLocalization.text("没有找到同轨道号的音频，请选择曲目") : InterfaceLocalization.text("存在重复轨道号，请选择对应曲目")
                }
            } else if sections.count == 1, sameRecording(tracks) {
                matches = tracks
                reason = InterfaceLocalization.text("整份台本对应唯一录音")
            } else {
                matches = []
                reason = InterfaceLocalization.text("没有轨道标记，请选择曲目")
            }

            if matches.isEmpty {
                rows.append(ScriptImportAssignment(id: rows.count, section: section, trackID: nil, explanation: reason))
            } else {
                for track in matches {
                    rows.append(ScriptImportAssignment(id: rows.count, section: section, trackID: track.id,
                        explanation: matches.count == 1 ? reason : "\(reason) · \(track.fileType.uppercased())"))
                }
            }
        }
        return rows
    }

    /// 只自动共用可确认为同一目录、同一版的不同编码。未知时长不触发网络读取。
    static func sameRecording(_ tracks: [TrackRecord]) -> Bool {
        guard tracks.count > 1 else { return tracks.count == 1 }
        let variants = tracks.map(ScriptRecording.init)
        guard let first = variants.first, first.usable,
              Set(variants.map(\.format)).count == variants.count,
              variants.allSatisfy({ $0.sameSource(as: first) }) else { return false }
        let known = tracks.compactMap(\.durationMS).filter { $0 > 0 }
        return (known.max() ?? 0) - (known.min() ?? 0) <= 1000
    }

    /// 台本只有起点，显示区间是供人校正的初稿。超出录音或逆序的印刷时间仍供手动查阅。
    public static func cues(for section: ScriptSection, durationMS: Int? = nil) -> [SubtitleCue] {
        let duration = durationMS.flatMap { $0 > 0 ? $0 : nil } ?? Int.max
        let frequencies = Dictionary(grouping: section.lines.compactMap(\.printedStartMS), by: { $0 })
        var latest = -1
        let starts = section.lines.map { line -> Int? in
            guard let stamp = line.printedStartMS, frequencies[stamp]?.count == 1,
                  stamp > latest, stamp < duration else { return nil }
            if let end = line.printedEndMS, end <= stamp || end > duration { return nil }
            latest = stamp
            return stamp
        }
        var next = duration
        var cues = untimedCues(for: section)
        for index in cues.indices.reversed() {
            if let start = starts[index], let end = section.lines[index].printedEndMS {
                cues[index].startMS = start
                cues[index].endMS = end
                cues[index].status = .ok
                next = start
            } else if let start = starts[index],
               let end = CueEditor.automaticEndMS(startMS: start, nextStartMS: next, durationMS: durationMS) {
                cues[index].startMS = start
                cues[index].endMS = end
                cues[index].status = .provisional
                next = start
            } else if let printed = section.lines[index].printedStartMS {
                let reference = section.lines[index].printedEndMS.map {
                    "\(SubtitleTime.clockWithMilliseconds(printed)) --> \(SubtitleTime.clockWithMilliseconds($0))"
                } ?? SubtitleTime.clock(printed)
                cues[index].text = "[\(reference)] " + cues[index].text
            }
        }
        return cues
    }

    public static func untimedCues(for section: ScriptSection) -> [SubtitleCue] {
        section.lines.enumerated().map { index, line in
            SubtitleCue(index: index, startMS: 0, endMS: 0, text: line.text,
                        translatedText: line.translatedText, speaker: line.speaker, status: .untimed)
        }
    }
}
