import XCTest
import HibikiCore

final class NetworkLibraryTests: XCTestCase {
    private func fixture() throws -> (SQLiteDatabase, LibraryRepository, Int64) {
        let db = try SQLiteDatabase(path: ":memory:")
        let repo = LibraryRepository(database: db)
        try repo.prepare()
        let source = try repo.saveSource(LibrarySource(name: "Synthetic NAS", type: .smb))
        return (db, repo, source)
    }

    private func audio(_ path: String) -> NetworkImportTrack {
        NetworkImportTrack(name: (path as NSString).lastPathComponent, relativePath: path, fileType: "mp3",
            byteCount: 1234, modifiedAt: Date(timeIntervalSince1970: 1234), resourceJSON: "{\"path\":\"\(path)\"}")
    }

    func testManualSelectionIsOneWorkWithSeparateStableLocators() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        let work = try repo.importNetworkWork(sourceID: source, title: "Selected", library: .collection,
            tracks: [audio("A/one.mp3"), audio("B/two.mp3")])
        let tracks = try repo.tracks(workID: work)
        XCTAssertEqual(tracks.count, 2)
        XCTAssertEqual(try repo.works().count, 1)
        XCTAssertEqual(tracks.map(\.relativePath), ["A/one.mp3", "B/two.mp3"])
        XCTAssertTrue(tracks.allSatisfy { $0.filePath.hasPrefix("network-track:") && !$0.filePath.contains("/") })
        XCTAssertEqual(Set(tracks.map(\.filePath)).count, 2)
        XCTAssertEqual(try repo.setting("networkTrack.\(tracks[0].id)"), "{\"path\":\"A/one.mp3\"}")
        XCTAssertNil(try repo.sources().first?.rootPath)
    }

    func testBothExistingLibrariesRemainIndependent() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        let creator = try repo.saveCreator(CreatorRecord(name: "Synthetic Creator"))
        _ = try repo.importNetworkWork(sourceID: source, title: "Personal", library: .personal,
            creatorID: creator, tracks: [audio("personal.mp3")])
        _ = try repo.importNetworkWork(sourceID: source, title: "Collection", library: .collection,
            tracks: [audio("collection.mp3")])
        XCTAssertEqual(try repo.works(libraryKind: .personal).first?.creatorID, creator)
        XCTAssertEqual(try repo.works(libraryKind: .collection).map(\.title), ["Collection"])
    }

    func testDisabledConnectionKeepsCatalogueAndRejectsNewImports() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        let work = try repo.importNetworkWork(sourceID: source, title: "Kept", library: .collection,
            tracks: [audio("one.mp3")])
        let originalTracks = try repo.tracks(workID: work)
        _ = try repo.saveSource(LibrarySource(id: source, name: "Offline", type: .smb, enabled: false))
        XCTAssertEqual(try repo.work(id: work)?.title, "Kept")
        XCTAssertEqual(try repo.tracks(workID: work), originalTracks)
        XCTAssertThrowsError(try repo.importNetworkWork(sourceID: source, title: "New", library: .collection,
            tracks: [audio("two.mp3")]))
        XCTAssertEqual(try repo.counts().works, 1)
    }

    func testBindingUpdatePreservesWorkTrackAndCatalogueMetadata() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        let workID = try repo.importNetworkWork(sourceID: source, title: "User Title", library: .collection,
            tracks: [audio("one.mp3")])
        let before = try repo.tracks(workID: workID)
        try repo.setFavorite(true, workID: workID)
        try repo.setRating(4, workID: workID)
        try repo.savePlaybackPosition(workID: workID, trackID: before[0].id, positionMS: 42_000)
        try repo.networkTransaction {
            _ = try repo.saveSource(LibrarySource(id: source, name: "Replacement connection", type: .webdav))
            try repo.setSetting("networkTrack.\(before[0].id)", "{\"path\":\"new/one.mp3\"}")
        }
        XCTAssertEqual(try repo.tracks(workID: workID), before)
        XCTAssertEqual(try repo.work(id: workID)?.title, "User Title")
        XCTAssertEqual(try repo.work(id: workID)?.favorite, true)
        XCTAssertEqual(try repo.work(id: workID)?.rating, 4)
        XCTAssertEqual(try repo.work(id: workID)?.lastPlayedTrackID, before[0].id)
        XCTAssertEqual(try repo.work(id: workID)?.lastPlayedPositionMS, 42_000)
        XCTAssertEqual(try repo.sources().first?.id, source)
        XCTAssertEqual(try repo.setting("networkTrack.\(before[0].id)"), "{\"path\":\"new/one.mp3\"}")
    }

    func testFailureRollsBackWorkTracksAndLocatorSettings() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        XCTAssertThrowsError(try repo.importNetworkWork(sourceID: source, title: "Rejected", library: .collection,
            coverAssetPath: "../outside.jpg", tracks: [audio("one.mp3"), audio("two.mp3")]))
        XCTAssertEqual(try repo.counts().works, 0)
        XCTAssertEqual(try repo.counts().tracks, 0)
        XCTAssertNil(try repo.setting("networkTrack.1"))
        XCTAssertNil(try repo.setting("networkTrack.2"))
    }

    func testDuplicateAndEmptySelectionsMakeNoCatalogueChanges() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        XCTAssertThrowsError(try repo.importNetworkWork(sourceID: source, title: "Duplicate", library: .collection,
            tracks: [audio("same.mp3"), audio("same.mp3")]))
        XCTAssertThrowsError(try repo.importNetworkWork(sourceID: source, title: "Empty", library: .collection, tracks: []))
        XCTAssertEqual(try repo.counts().works, 0)
        XCTAssertEqual(try repo.counts().tracks, 0)
    }

    func testSourceAndConfigurationRollbackTogether() throws {
        let (db, repo, _) = try fixture(); defer { db.close() }
        enum Abort: Error { case expected }
        XCTAssertThrowsError(try repo.networkTransaction {
            _ = try repo.saveSource(LibrarySource(name: "Uncommitted", type: .http))
            try repo.setSetting("networkLibrary.sources.v1", "pending")
            throw Abort.expected
        })
        XCTAssertEqual(try repo.sources().count, 1)
        XCTAssertNil(try repo.setting("networkLibrary.sources.v1"))
    }
}

extension NetworkLibraryTests {
    func testAppendToMainAndNewFolderPreservingEditedRowsAndRollback() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        let id = try repo.importNetworkWork(sourceID: source, title: "Kept", library: .collection,
            tracks: [audio("RJ/Main/02.mp3"),audio("RJ/Main/01.mp3"),audio("RJ/Bonus/a.mp3")], folderReferenceJSON: "{}")
        try repo.prepareCatalogTracks(workID: id, folder: "RJ")
        try repo.groupByDirectories(workID: id, main: "Main")
        let edited = try XCTUnwrap(repo.tracks(workID:id).first { $0.fileName == "01.mp3" })
        let group = try repo.addCustomCategory(workID:id,title:"Edited")
        try repo.setCategoryOverride(workID:id,trackIDs:[edited.id],key:group.key)
        try db.execute("UPDATE track SET sort_order = 47 - sort_order WHERE work_id = ?", [.integer(id)])
        let old = try repo.tracks(workID:id)
        let first = try XCTUnwrap(old.first)
        try repo.savePlaybackPosition(workID:id, trackID:first.id, positionMS:15_000)
        try repo.setFavorite(true,workID:id)
        let add = { (paths:[String]) in
            try repo.appendNetworkAudio(workID:id,sourceID:source,root:"RJ",tracks:paths.map(self.audio))
        }
        try add(["RJ/Main/03.mp3","RJ/Bonus/b.mp3","RJ/SEなし/01.mp3"])
        let all = try repo.tracks(workID:id)
        XCTAssertEqual(all.count,6)
        XCTAssertEqual(all.first { $0.id == edited.id }?.categoryOverride, group.key)
        XCTAssertTrue(all.filter { x in !old.contains(where: { $0.id == x.id }) }.allSatisfy { $0.sortOrder > 47 })
        XCTAssertEqual(all.filter { x in old.contains(where: { $0.id == x.id }) },old)
        XCTAssertEqual(all.first { $0.fileName=="03.mp3" }?.categoryOverride,"main")
        XCTAssertEqual(all.first { $0.fileName=="b.mp3" }?.categoryOverride,old.first { $0.fileName=="a.mp3" }?.categoryOverride)
        XCTAssertEqual(try repo.work(id:id)?.lastPlayedPositionMS,15_000)
        XCTAssertEqual(try repo.work(id:id)?.favorite,true)
        XCTAssertThrowsError(try add(["RJ/extra.mp3","RJ/Main/01.mp3"]))
        XCTAssertThrowsError(try add(["RJ2/Main/01.mp3"]))
        XCTAssertThrowsError(try add(["RJ/../01.mp3"]))
        XCTAssertThrowsError(try repo.networkTransaction {
            try add(["RJ/extra.mp3"])
            throw LibraryEditingError.unavailable
        } as Void)
        XCTAssertEqual(try repo.tracks(workID:id),all)
        let last = try XCTUnwrap(all.first { $0.fileName=="03.mp3" })
        _ = try repo.removeMedia(workID:id, id:.track(last.id))
        XCTAssertThrowsError(try add(["RJ/Main/03.mp3"]))
    }

    func testRemovingWorkClearsOnlyItsUpdateState() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        var roots = [String]()
        let keys = ["networkFiles.", "networkSidecars.v1.", "nasNotice.v1.", "nasAccepted.v1."]
        for path in ["one", "two"] {
            let id = try repo.importNetworkWork(sourceID:source,title:path,library:.collection,
                tracks:[audio(path+"/a.mp3")],folderReferenceJSON:"{}")
            let key = try XCTUnwrap(repo.work(id:id)).folderPath
            roots.append(key)
            for prefix in keys { try repo.setSetting(prefix + key,"{}") }
        }
        let removed = try XCTUnwrap(repo.works().first(where: { $0.title == "one" }))
        _ = try repo.removeWorkFromLibrary(workID:removed.id)
        for prefix in keys {
            XCTAssertNil(try repo.setting(prefix + roots[0]))
            XCTAssertEqual(try repo.setting(prefix + roots[1]),"{}")
        }
    }

    func testPinnedScriptIsNotReplacedByFirstSidecar() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        let id = try repo.importNetworkWork(sourceID:source,title:"T",library:.collection,tracks:[audio("a.mp3")])
        let t = try XCTUnwrap(repo.tracks(workID:id).first).id
        let sr = SubtitleRepository(database:db)
        let pinned = try sr.createTrack(trackID:t,kind:.script,language:nil,label:"Script",
            cues:[SubtitleCue(startMS:0,endMS:220,text:"Keep")],prefersTimedSidecar:true)
        XCTAssertTrue(try sr.setVersionPinned(pinned.version,isPinned:true))
        try sr.saveNetworkSubtitle(trackID:t,previousID:nil,label:"a.vtt",language:nil,
            cues:[SubtitleCue(startMS:0,endMS:220,text:"Sidecar")])
        XCTAssertEqual(try sr.activeCues(trackID:t).first?.text,"Keep")
        XCTAssertEqual(try sr.tracks(forTrackID:t).count,2)
    }

    func testSidecarHistoryAndManualSelectionAreIndependent() throws {
        let (db, repo, source) = try fixture(); defer { db.close() }
        let id = try repo.importNetworkWork(sourceID:source,title:"T",library:.collection,tracks:[audio("A/a.mp3")])
        let t = try XCTUnwrap(repo.tracks(workID:id).first).id
        let sr = SubtitleRepository(database:db)
        func cues(_ s:String) -> [SubtitleCue] { [SubtitleCue(startMS:100,endMS:910,text:s)] }
        func incoming(_ s:String,_ prior:Int64?) throws -> Int64 {
            try sr.saveNetworkSubtitle(trackID:t,previousID:prior,label:"a.vtt",language:nil,cues:cues(s))
        }
        let a = try incoming("A",nil)
        XCTAssertEqual(try incoming("B",a),a)
        XCTAssertEqual(try incoming("B",a),a)
        XCTAssertEqual(try sr.versions(subtitleTrackID:a).count,2)
        XCTAssertEqual(try sr.activeCues(trackID:t).first?.text,"B")
        _ = try sr.insertVersion(subtitleTrackID:a,note:"Edited",isBaseline:false,cues:cues("Manual"))
        let second = try incoming("C",a)
        XCTAssertNotEqual(second,a)
        XCTAssertEqual(try sr.activeCues(trackID:t).first?.text,"Manual")
        XCTAssertEqual(try incoming("D",second),second)
        XCTAssertEqual(try sr.activeCues(trackID:t).first?.text,"Manual")
        try sr.deactivateAll(trackID:t)
        _ = try incoming("E",second)
        XCTAssertTrue(try sr.activeCues(trackID:t).isEmpty)
    }
}
