import Foundation
import ResourceAccessCore

/// Gather and parse outside the write transaction. Failed downloads leave
/// the old versions and the outstanding update intact for a later retry.
struct NASUpdateDocuments: Sendable {
    struct Timed: Sendable {
        let audio: String
        let primary: SidecarSubtitleMatch
        let files: [String]
        let cues: [SubtitleCue]
    }

    var timed = [Timed]()
    var scripts = AutomaticPDFScripts.Result()
    var review = Set<String>()

    static func prepare(check: NASWorkCheck, tracks: [TrackRecord], textRecheck: Bool,
                        adapter: any ResourceAdapter) async throws -> Self {
        var result = Self()
        let delta = check.delta
        let audio = Set(check.bindings.keys).intersection(check.audio).union(delta.newAudio)
            .union(delta.moves.values).subtracting(delta.changedAudio)
        let attachments = check.attachments.union(delta.newAttachments).intersection(check.files.keys)
            .subtracting(check.audio).subtracting(check.excluded)
        var changed = Set(delta.newAttachments + delta.changedAttachments)
        if textRecheck { changed.formUnion(check.readableText) }
        let extra = Set(delta.newAudio).union(delta.moves.values)
        let subtitles = attachments.filter { SubtitleFormat.from(fileExtension: ($0 as NSString).pathExtension) != nil }.sorted()
        let audioPaths = audio.sorted()
        let matches = SubtitleSidecarFinder.importMatches(audioPaths: audioPaths, subtitlePaths: subtitles,
                                                          selectedAudioPaths: audio)
        var remaining: Int64 = 128 * 1024 * 1024
        let lease = try WorkAttachmentDirectoryLease.temporary()
        defer { withExtendedLifetime(lease) {} }
        let sourceID = check.source.id
        var urls = [String:URL]()
        func read(_ path: String, limit: Int64) async throws -> URL {
            if let url = urls[path] { return url }
            try Task.checkCancellation()
            guard attachments.contains(path), let revision = check.files[path] else { throw NASUpdateError.changed }
            let target = lease.directory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at:target,withIntermediateDirectories:false)
            let url = target.appendingPathComponent((path as NSString).lastPathComponent)
            try await NASReadBudget.shared.yieldToPlayback(on: sourceID)
            try await TemporaryResourceCopy.write(from: adapter, path:check.path(path), to:url,
                expectedRevision:revision, byteLimit:min(limit,remaining)) { _, _ in
                    try await NASReadBudget.shared.yieldToPlayback(on:sourceID)
                }
            remaining -= Int64(try url.resourceValues(forKeys:[.fileSizeKey]).fileSize ?? 0)
            urls[path] = url
            return url
        }
        var parsed = [String:[SubtitleCue]]()
        func cues(_ match: SidecarSubtitleMatch) async throws -> [SubtitleCue] {
            if let rows = parsed[match.path] { return rows }
            let url = try await read(match.path,limit:32*1024*1024)
            guard let text = SubtitleTextDecoder.decode(data: try Data(contentsOf:url)) else { throw NASUpdateError.invalidSubtitle }
            let rows = SubtitleParser.parse(text,formatHint:match.format).cues
            guard rows.contains(where: { $0.hasTiming && !$0.text.isEmpty }) else { throw NASUpdateError.invalidSubtitle }
            parsed[match.path] = rows
            return rows
        }
        for path in audioPaths {
            try Task.checkCancellation()
            guard let match = matches[path], match.confidence > 0.5 else { continue }
            let pair = SubtitleSidecarFinder.importPair(for:match,subtitlePaths:subtitles)
            guard extra.contains(path) || changed.contains(pair.primary.path) ||
                pair.secondary.map({ changed.contains($0.path) }) == true else { continue }
            var rows = try await cues(pair.primary)
            var names = [pair.primary.path]
            if let second = pair.secondary {
                let merged = SubtitleTranslationMerger.merge(primary:rows,secondary:try await cues(second))
                if merged.contains(where: { $0.translatedText?.isEmpty == false }) {
                    rows = merged
                    names.append(second.path)
                }
            }
            result.timed.append(Timed(audio:path,primary:pair.primary,files:names,cues:rows))
        }
        result.review = Set(subtitles).intersection(changed).subtracting(result.timed.flatMap(\.files))
        var inputs = [AutomaticPDFScripts.Input]()
        for name in attachments.sorted() where changed.contains(name) || !extra.isEmpty {
            guard AutomaticPDFScripts.supports((name as NSString).pathExtension),
                  !AutomaticPDFScripts.isNotice(name) else { continue }
            let url = try await read(name,limit:64*1024*1024)
            inputs.append(.init(url:url,relativePath:name,workRoot:nil,isNetwork:true))
        }
        if !inputs.isEmpty {
            let projected = tracks.filter { $0.relativePath.map(audio.contains) == true }
            result.scripts = AutomaticPDFScripts.read(inputs:inputs,tracks:projected)
            // An old script can also cover a newly added format of the same
            // recording. Do not remap existing tracks when only audio was added.
            let addedIDs = Set(projected.filter { track in
                track.relativePath.map(extra.contains) == true
            }.map(\.id))
            result.scripts.documents = result.scripts.documents.compactMap { document in
                guard !changed.contains(document.relativePath) else { return document }
                let fresh = document.assignments.filter { $0.trackID.map(addedIDs.contains) == true }
                guard !fresh.isEmpty else { return nil }
                return .init(relativePath:document.relativePath,assignments:fresh,edition:document.edition)
            }
            result.review.formUnion(result.scripts.forReview.intersection(changed))
        }
        try Task.checkCancellation()
        return result
    }
}
