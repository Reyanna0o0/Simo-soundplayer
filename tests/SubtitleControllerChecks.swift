import Foundation
import Combine
import HibikiCore

// Only library routing is stubbed. Subtitle persistence, parsing and the
// production controller are exercised together against an in-memory database.
@MainActor final class LibraryStore {
    let repository: LibraryRepository
    init(_ repository: LibraryRepository) { self.repository = repository }
    func work(id: Int64) throws -> WorkRecord { try repository.work(id: id)! }
    func loadNASSubtitles(for work: WorkRecord, trackID: Int64, refresh: Bool) async throws { }
    func savedClipSubtitles(entryID: Int64) throws -> [SubtitleCue] { [] }
}

@main struct SubtitleControllerChecks {
    @MainActor static func main() throws {
        var checks = 0
        func expect<T: Equatable>(_ actual: T, _ expected: T, _ label: String) {
            precondition(actual == expected, "\(label): \(actual) != \(expected)")
            checks += 1
        }
        let db = try SQLiteDatabase.inMemory()
        let library = LibraryRepository(database: db)
        try library.prepare()
        let source = try library.saveSource(LibrarySource(name: "test", rootPath: "/fixture"))
        let workID = try library.upsertWork(WorkRecord(title: "test", folderPath: "/fixture/work", folderRelativePath: "work", sourceID: source))
        try library.replaceTracks(workID: workID, tracks: [TrackRecord(workID: workID, fileName: "audio.wav", filePath: "/fixture/work/audio.wav", relativePath: "audio.wav", fileType: "wav")])
        let trackID = try library.tracks(workID: workID)[0].id
        let work = try library.work(id: workID)!
        let repository = SubtitleRepository(database: db)
        let lines = [SubtitleCue(index: 0, startMS: 2000, endMS: 4000, text: "first", translatedText: "第一句"),
                     SubtitleCue(index: 1, startMS: 8000, endMS: 11000, text: "second", translatedText: "第二句")]
        let saved = try repository.createTrack(trackID: trackID, kind: .manual, language: nil, label: "test", cues: lines)
        let defaultsName = "SubtitleControllerChecks." + UUID().uuidString
        let defaults = UserDefaults(suiteName: defaultsName)!
        defer { defaults.removePersistentDomain(forName: defaultsName) }
        let controller = SubtitleController(defaults: defaults)
        controller.load(trackID: trackID, work: work, audioPath: nil)
        expect(controller.loadedTrackID, nil, "an early request remains retryable")
        controller.attach(repository: repository)
        controller.load(trackID: trackID, work: work, audioPath: nil)
        expect(controller.cues.count, 2, "same track loads after database attachment")
        expect(controller.loadedSubtitleTrackID, saved.track, "active source retained")
        expect(controller.canFindNASSubtitles, false, "an active manual source is protected")
        controller.update(positionMS: 9500)
        expect(controller.currentCue?.text, "second", "resume inside a later cue")
        expect(controller.compactCue?.translatedText, "第二句", "translation available on resume")
        controller.update(positionMS: 6500)
        expect(controller.currentCue, nil, "a gap is not falsely highlighted")
        expect(controller.compactCue?.text, "first", "compact subtitle remains readable in a gap")
        controller.update(positionMS: 500)
        expect(controller.compactCue?.text, "first", "preview before the first cue")
        controller.update(positionMS: 12000)
        expect(controller.compactCue?.text, "second", "last line remains readable at the tail")
        controller.forceReload()
        expect(controller.positionMS, 12000, "reload preserves resume position")
        expect(controller.compactCue?.text, "second", "reload immediately restores compact subtitle")
        var upcomingUpdates = 0
        let observation = controller.$upcomingCue.dropFirst().sink { _ in upcomingUpdates += 1 }
        for position in 12001...12010 { controller.update(positionMS: position) }
        expect(upcomingUpdates, 0, "unchanged next cue does not rebuild menus on every tick")
        observation.cancel()
        try repository.deactivateAll(trackID: trackID)
        controller.forceReload()
        expect(controller.cues.isEmpty, true, "explicitly disabled subtitles stay disabled")
        expect(controller.compactCue, nil, "disabled source does not leak old line")
        controller.loadSavedClip(entryID: 4, cues: lines)
        controller.update(positionMS: 9000)
        expect(controller.compactCue?.text, "second", "independent clip subtitles still follow playback")
        controller.clear()
        expect(controller.compactCue, nil, "track clearing drops compact line")
        controller.load(trackID: trackID, work: work, audioPath: nil)
        expect(controller.canFindNASSubtitles, false, "disabled source stays disabled")
        _ = try repository.clearSubtitles(trackID: trackID)
        controller.forceReload()
        expect(controller.canFindNASSubtitles, true, "track with no sources can discover subtitles")
        print("Subtitle controller: \(checks) checks passed")
    }
}
