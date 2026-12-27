import Foundation
import HibikiCore

func runArtworkAndFileLinkSuites(_ h: Harness) {
    func test(_ name: String, _ body: () throws -> Void) {
        h.test(name) { do { try body() } catch { h.expect(false, "测试抛出错误：\(error)") } }
    }
    func snapshot(_ db: SQLiteDatabase) throws -> [String: [SQLRow]] {
        var result: [String: [SQLRow]] = [:]
        for row in try db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name") {
            let name = row.string("name")!
            result[name] = try db.query("SELECT * FROM \"\(name)\" ORDER BY rowid")
        }
        return result
    }
    func rejects(_ db: SQLiteDatabase, _ body: () throws -> Void) throws {
        let before = try snapshot(db)
        do { try body(); h.expect(false, "应拒绝无效操作") } catch { h.expect(true, "拒绝无效操作") }
        h.expectEqual(try snapshot(db), before, "失败不修改任何记录")
    }
    func link(_ f: RelinkingFixture, _ id: WorkMediaID, _ path: String) throws {
        try f.library.saveMediaFileLink(MediaFileLink(mediaID: id, workID: f.workID,
            filePath: path, bookmark: Data("bookmark-\(path)".utf8)),
            expected: f.library.mediaFileLinkSnapshot(workID: f.workID, mediaID: id))
    }

    h.suite("全屏字幕封面与图片资料保护") {
        test("从已发布 v26 升级时逐表保留旧资料，新设置默认跟随主封面") {
            let f = try RelinkingFixture(version: 26)
            let before = try snapshot(f.db)
            try f.library.prepare()
            let after = try snapshot(f.db)
            h.expectEqual(after.filter { before[$0.key] != nil }, before, "所有旧字段与记录不变")
            h.expectEqual(Set(after.keys).subtracting(before.keys), Set(["subtitle_cover", "media_file_link", "catalog_tag", "catalog_tag_pending", "catalog_link", "catalog_favorite", "catalog_wanted", "audio_playback_position"]), "仅新增已声明的资料、目录和逐轨进度表")
            h.expectEqual(try f.library.subtitleCover(workID: f.workID), SubtitleCoverProfile(), "旧作品默认跟随")
            h.expectEqual(try f.db.query("SELECT * FROM subtitle_cover").count, 0, "读默认值不写库")
        }
        test("字幕独立裁剪保留主封面及通话资料，切换来源保留两份裁剪") {
            let f = try RelinkingFixture()
            let before = try snapshot(f.db).filter { $0.key != "subtitle_cover" }
            var profile = SubtitleCoverProfile(mode: .custom, assetPath: "Covers/subtitle.jpg",
                inheritedCrop: SubtitleCoverCrop(zoom: 2, panX: -0.4, panY: 0.5), customCrop: SubtitleCoverCrop(zoom: 3))
            try f.library.saveSubtitleCover(profile, workID: f.workID)
            profile.mode = .inherit
            try f.library.saveSubtitleCover(profile, workID: f.workID)
            h.expectEqual(try f.library.subtitleCover(workID: f.workID), profile, "完整保存两份裁剪")
            h.expectEqual(try f.library.allSubtitleCoverAssetPaths(), Set(["Covers/subtitle.jpg"]), "隐藏的自选图仍保留")
            h.expectEqual(try snapshot(f.db).filter { $0.key != "subtitle_cover" }, before, "其他资料逐字段不变")
            try f.library.updateWorkCover(workID: f.workID, assetRelativePath: "Covers/new-main.jpg")
            h.expectEqual(try f.library.subtitleCover(workID: f.workID), profile, "换主封面保留独立裁剪与跟随方式")
        }
        test("异常裁剪、越界路径和未选图不能覆盖已存封面") {
            let f = try RelinkingFixture()
            for crop in [SubtitleCoverCrop(zoom: 0.5), SubtitleCoverCrop(zoom: .nan), SubtitleCoverCrop(panX: 1.1)] {
                try rejects(f.db) { try f.library.saveSubtitleCover(SubtitleCoverProfile(inheritedCrop: crop), workID: f.workID) }
            }
            for path in ["../outside.jpg", "/outside.jpg", "Covers/a\0.jpg"] {
                try rejects(f.db) { try f.library.saveSubtitleCover(SubtitleCoverProfile(assetPath: path), workID: f.workID) }
            }
            try rejects(f.db) { try f.library.saveSubtitleCover(SubtitleCoverProfile(mode: .custom), workID: f.workID) }
        }
        test("整份资料事务失败时连名称一起回滚，损坏设置不隐式覆盖") {
            let f = try RelinkingFixture()
            try rejects(f.db) {
                try f.db.transaction {
                    try f.library.updateWorkMetadata(workID: f.workID, title: "不应保存", circleName: "", seiyuuNames: [])
                    try f.library.saveSubtitleCover(SubtitleCoverProfile(mode: .custom), workID: f.workID)
                }
            }
            try f.db.execute("INSERT INTO subtitle_cover(work_id, profile_json) VALUES (?, '{broken')", [.integer(f.workID)])
            try rejects(f.db) { _ = try f.library.allSubtitleCoverAssetPaths() }
        }
        test("裁剪使用同一个四比三取景框，横竖图片与边缘位置一致") {
            let crop = SubtitleCoverCrop(zoom: 2, panX: 1, panY: -1)
            let rect = crop.rect(width: 1600, height: 1200)
            h.expectEqual(rect, CGRect(x: 0, y: 600, width: 800, height: 600), "左下角半尺寸")
            let portrait = SubtitleCoverCrop().rect(width: 600, height: 1200)
            h.expectEqual(portrait, CGRect(x: 0, y: 375, width: 600, height: 450), "竖图保持比例且居中")
        }
    }
    h.suite("逐文件关联与部分失联保护") {
        test("关联一条音轨只新增该文件书签，完整保留字幕、列表、历史及其余文件") {
            let f = try RelinkingFixture()
            let before = try snapshot(f.db).filter { $0.key != "media_file_link" }
            try link(f, .track(f.tracks[0].id), "/selected/only-a.wav")
            let links = try f.library.mediaFileLinks(workID: f.workID)
            h.expectEqual(links.count, 1, "仅关联一个文件")
            h.expectEqual(links[.track(f.tracks[0].id)]?.filePath, "/selected/only-a.wav", "新位置")
            h.expectEqual(try snapshot(f.db).filter { $0.key != "media_file_link" }, before, "所有原有记录完全不变")
        }
        test("附件和音轨可分别关联，即使编号相同也不会串线") {
            let f = try RelinkingFixture()
            try link(f, .track(f.tracks[0].id), "/selected/audio.wav")
            try link(f, .attachment(f.attachments[0].id), "/selected/document.pdf")
            let links = try f.library.mediaFileLinks(workID: f.workID)
            h.expectEqual(links.count, 2, "两种类型分别保存")
            h.expectEqual(links[.attachment(f.attachments[0].id)]?.filePath, "/selected/document.pdf", "附件位置正确")
        }
        test("取消选择只读快照；类型错误、重复文件与过期选择都保留旧关联") {
            let f = try RelinkingFixture()
            let id = WorkMediaID.track(f.tracks[0].id)
            let before = try snapshot(f.db)
            let expected = try f.library.mediaFileLinkSnapshot(workID: f.workID, mediaID: id)
            h.expectEqual(try snapshot(f.db), before, "准备与取消无写入")
            try rejects(f.db) {
                try f.library.saveMediaFileLink(MediaFileLink(mediaID: id, workID: f.workID,
                    filePath: "/selected/wrong.pdf", bookmark: Data([1])), expected: expected)
            }
            try link(f, id, "/selected/current.wav")
            try rejects(f.db) {
                try f.library.saveMediaFileLink(MediaFileLink(mediaID: id, workID: f.workID,
                    filePath: "/selected/stale.wav", bookmark: Data([1])), expected: expected)
            }
            try rejects(f.db) { try link(f, .track(f.tracks[1].id), "/selected/current.wav") }
        }
        test("旧目录缺少已单独关联的音轨或附件，扫描保留它们的身份和新关联") {
            let f = try RelinkingFixture()
            let track = f.tracks[0], attachment = f.attachments[0]
            try link(f, .track(track.id), "/selected/a.wav")
            try link(f, .attachment(attachment.id), "/selected/a.pdf")
            let beforeTrack = try f.db.query("SELECT * FROM track WHERE id = ?", [.integer(track.id)])
            let beforeFile = try f.db.query("SELECT * FROM work_attachment WHERE id = ?", [.integer(attachment.id)])
            try f.library.replaceTracks(workID: f.workID, tracks: [f.tracks[1]])
            let files = f.attachments.dropFirst().map(\.attachment)
            try f.library.validateAttachmentRescan(workID: f.workID, files: files)
            try f.library.replaceScannedAttachments(workID: f.workID, files: files)
            h.expectEqual(try f.db.query("SELECT * FROM track WHERE id = ?", [.integer(track.id)]), beforeTrack, "音轨未变")
            h.expectEqual(try f.db.query("SELECT * FROM work_attachment WHERE id = ?", [.integer(attachment.id)]), beforeFile, "附件未变")
            h.expectEqual(try f.library.mediaFileLinks().count, 2, "新关联未变")
        }
        test("明确移除一个记录只清除它的书签，其他关联及作品封面继续保留") {
            let f = try RelinkingFixture()
            try link(f, .track(f.tracks[0].id), "/selected/a.wav")
            try link(f, .attachment(f.attachments[0].id), "/selected/a.pdf")
            try f.library.saveSubtitleCover(SubtitleCoverProfile(assetPath: "Covers/keep.jpg"), workID: f.workID)
            try f.db.execute("DELETE FROM track WHERE id = ?", [.integer(f.tracks[0].id)])
            h.expectEqual(try f.library.mediaFileLinks().count, 1, "仅删除音轨书签")
            h.expectEqual(try f.library.allSubtitleCoverAssetPaths(), Set(["Covers/keep.jpg"]), "封面保留")
            try f.library.deleteWork(id: f.workID)
            h.expectEqual(try f.library.mediaFileLinks().count, 0, "删除作品不留孤儿书签")
            h.expectEqual(try f.library.allSubtitleCoverAssetPaths(), [], "删除作品不留封面记录")
        }
    }
}
