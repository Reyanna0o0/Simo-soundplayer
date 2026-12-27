import Foundation
import HibikiCore

func runCatalogSuites(_ h: Harness) {
    h.suite("统一作品目录 · 编号、引用与入库") {
        h.test("目录原名、补齐附件与同曲编码") {
            do {
                let db = try SQLiteDatabase.inMemory()
                try db.migrate(Schema.migrations)
                let repo = LibraryRepository(database: db)
                let source = try repo.saveSource(LibrarySource(name: "synthetic", type: .webdav))
                let names = ["SEあり/WAV/01.wav","SEあり/MP3/01.mp3","SEなし/WAV/01.wav","SE/02.wav","SE/03.mp3","特典/おまけ.wav","04.wav"]
                let rows = names.map { name in NetworkImportTrack(name: (name as NSString).lastPathComponent,
                    relativePath: "RJ89000005/" + name, fileType: (name as NSString).pathExtension,
                    byteCount: 50, modifiedAt: nil, resourceJSON: "test") }
                let id = try repo.importNetworkWork(sourceID: source, title: "mock", library: .collection,
                    tracks: rows, folderReferenceJSON: "root")
                try repo.prepareCatalogTracks(workID: id, folder: "RJ89000005")
                let original = try repo.tracks(workID: id)
                try repo.groupByDirectories(workID: id)
                let byTitle = Dictionary(uniqueKeysWithValues: try repo.organizedSections(workID: id).map { ($0.category.title,$0.items.count) })
                h.expectEqual(byTitle["SEあり/WAV"], 1, "同名 WAV 上级不丢")
                h.expectEqual(byTitle["SEなし/WAV"], 1, "目录独立")
                h.expectEqual(byTitle["SE"], 2, "同目录混合格式")
                h.expectEqual(CatalogGrouping.folderOptions(names).count, 5, "选择与入库一致")
                let custom = try repo.addCustomCategory(workID: id, title: "私藏")
                try repo.setCategoryOverride(workID: id, trackIDs: [original[1].id], key: custom.key)
                try repo.groupByDirectories(workID: id, main: "SEなし/WAV", expected: original.map(\.id))
                let grouped = try repo.tracks(workID: id)
                h.expectEqual(grouped.first { $0.id == original[1].id }?.effectiveCategoryKey, custom.key, "保留手调分组")
                h.expectEqual(grouped.first { $0.relativePath == names[2] }?.effectiveCategoryKey, "main", "可选本篇")
                let files = ["台本/01.txt","翻译/01.txt","画集/1.jpg","附録/1.pdf","其他.zip"].map {
                    WorkAttachment(relativePath: $0, kind: WorkAttachmentFinder.kind(forExtension: ($0 as NSString).pathExtension) ?? .document, byteCount: 0)
                }
                try repo.addNetworkAttachments(workID: id, files: files + files)
                let attached = try repo.attachmentRecords(workID: id)
                h.expectEqual(attached.count, 5, "多目录同名不丢，重复不写")
                try repo.addNetworkAttachments(workID: id, files: Array(files.prefix(1)))
                let retained = try repo.attachmentRecords(workID: id)
                h.expectEqual(attached, retained, "部分清单不删附件或重建 ID")
                let again = try repo.tracks(workID: id)
                h.expectEqual(Set(again.map(\.id)), Set(original.map(\.id)), "不改音轨身份")
                let scripts = WorkScriptMatching(text: "台词", fileName: "01.txt", candidates: again)
                h.expect(scripts.suggestedAssignments.allSatisfy { $0.trackID == nil }, "有无音效不混配")
                let scoped = WorkScriptMatching(text: "台词", fileName: "01.txt", candidates: again.filter { $0.relativePath?.hasPrefix("SEあり/") == true })
                h.expectEqual(scoped.suggestedAssignments.compactMap(\.trackID).count, 2, "同目录 WAV MP3 可共享台本")
            } catch { h.expect(false, "目录和附件 \(error)") }
        }
        h.test("导入分组和重新关联") {
            let paths=["WAV/Disc 1/01.wav","WAV/Disc 2/02.wav","MP3/01.mp3","MP3/02.mp3",
                       "特典/03.wav","ボイスメッセージ/04.wav","SE/foot.wav","フリートーク/05.wav"]
            h.expectEqual(CatalogGrouping.category("本編 効果音なし/01.wav").rawValue,"main","有无效果音版本")
            h.expectEqual(CatalogGrouping.category("Voice Message/01.wav").rawValue,"bonus","英文消息")
            let sets=CatalogGrouping.options(paths)
            h.expectEqual(sets.count,2,"跨碟合并，排除附加音频")
            h.expectEqual(sets.first?.files.count,2,"同版本多碟")
            h.expectEqual(CatalogGrouping.category("SE/01.wav").rawValue,"bonus","独立效果音归入特典")
            h.expectEqual(CatalogGrouping.category("ボイスメッセージ/01.wav").rawValue,"bonus","语音消息归入特典")
            h.expectEqual(CatalogGrouping.category("本編SEあり/01.mp3").rawValue,"main","有 SE 仍可选为本篇")
            h.expectEqual(CatalogGrouping.options(["01 SEなし.wav","02 SE無し.wav","01 SEあり.wav","02 SE有り.wav"]).count,2,"文件名分辨 SE")
            h.expectEqual(CatalogGrouping.category("フリートーク/05.wav").rawValue,"talk","闲聊单独识别")
            func file(_ name:String,_ size:Int64=10)->ScannedFile {
                ScannedFile(relativePath:name,absolutePath:"/test/"+name,size:size,modified:Date())
            }
            h.expectEqual(MediaRelinkHints.suggestion(original:"WAV/Ａ 1.wav",size:10,files:[file("new/wav/a1.WAV"),file("b/a1.wav")]),"new/wav/a1.WAV","同名按父目录区分")
            h.expectNil(MediaRelinkHints.suggestion(original:"a.wav",size:10,files:[file("x/a.wav"),file("y/a.wav")]),"同分不猜")
            h.expectNil(MediaRelinkHints.suggestion(original:"a.wav",size:10,files:[file("a.wav",12)]),"大小不同不预选")
            do {
                let db=try SQLiteDatabase.inMemory()
                try db.migrate(Schema.migrations)
                let repo=LibraryRepository(database:db)
                let remote=try repo.saveSource(LibrarySource(name:"test",type:.smb))
                let rows=paths.map { p in NetworkImportTrack(name:(p as NSString).lastPathComponent,relativePath:"RJ12345678/"+p,
                    fileType:(p as NSString).pathExtension,byteCount:10,modifiedAt:nil,resourceJSON:"old") }
                let work=try repo.importNetworkWork(sourceID:remote,title:"mock",library:.collection,tracks:rows,folderReferenceJSON:"root")
                try repo.prepareCatalogTracks(workID:work,folder:"RJ12345678")
                let groupKeys=try repo.categories(workID:work).map(\.key)
                h.expect(!groupKeys.contains("voiceMessage") && !groupKeys.contains("soundEffect"),"不显示消息和效果音空组")
                let originals=try repo.tracks(workID:work)
                try repo.chooseMainVersion("MP3 · MP3",workID:work,expected:originals.map(\.id))
                let tracks=try repo.tracks(workID:work)
                h.expectEqual(tracks.filter { $0.effectiveCategoryKey=="main" }.count,2,"选中版本才在本篇")
                h.expectEqual(tracks.filter { $0.effectiveCategoryKey=="bonus" }.count,3,"特典包含独立效果与消息")
                h.expectEqual(tracks.map(\.id).sorted(),originals.map(\.id).sorted(),"版本全部入库")
                let t=tracks[0]
                try db.execute("UPDATE work SET last_played_position=9000,last_played_track_id=? WHERE id=?", [.integer(t.id),.integer(work)])
                func move(_ path:String,old:String="old",ok:Bool=true) throws {
                    try repo.moveNetworkLocator(workID:work,trackID:t.id,sourceID:remote,trackPath:t.filePath,previousJSON:old,
                        replacementJSON:"new",relative:path,locator:"RJ12345678/"+path,bytes:10,modifiedAt:nil,previousFolder:"root",replacementFolder:nil,verified:ok)
                }
                let duplicate=tracks.first { $0.id != t.id && $0.fileType == t.fileType }!
                do { try move(duplicate.relativePath!); h.expect(false,"不能抢占另一条音轨") } catch { h.expect(true,"保护已占用文件") }
                try move("new."+t.fileType)
                let changed=try repo.track(id:t.id), kept=try repo.work(id:work)
                h.expect(changed?.relativePath == "new."+t.fileType && changed?.filePath == t.filePath && changed?.effectiveCategoryKey==t.effectiveCategoryKey,"重关联保留音轨标识和分组")
                h.expect(kept?.lastPlayedPositionMS==9000,"自动恢复保留进度")
                do { try move("later."+t.fileType); h.expect(false,"拒绝过期候选") } catch { h.expect(true,"拒绝旧快照") }
                try move("manual."+t.fileType,old:"new",ok:false)
                let reset=try repo.work(id:work)
                h.expect(reset?.lastPlayedPositionMS==0,"手动替换重置进度")
            } catch { h.expect(false,"重新关联测试失败 \(error)") }
        }

        h.test("只按完整编号或可逆的旧扫描记录匹配") {
            h.expectEqual(CatalogIdentity.code(" ｒｊ８９０００１ "), "RJ890001", "全角")
            h.expectNil(CatalogIdentity.code("雨 RJ890001"), "标题不能代替编号")
            h.expectNil(FolderNameParser.rjCode(from:"RJ890001 RJ890002"), "多个不同编号不猜")
            h.expectEqual(FolderNameParser.rjCode(from:"[RJ890001] RJ890001"), "RJ00890001", "旧扫描器仍补零")
            h.expectEqual(CatalogIdentity.scannedCode("RJ00890001",folder:"/x/RJ890001 雨"), "RJ890001", "还原六位")
            h.expectEqual(CatalogIdentity.scannedCode("RJ01234567",folder:"[RJ1234567]"), "RJ1234567", "还原七位")
            h.expectEqual(CatalogIdentity.scannedCode("RJ00890001",folder:"RJ890001",edited:true), "RJ00890001", "手填优先")
            h.expectEqual(CatalogIdentity.scannedCode("RJ00890001",folder:"雨"), "RJ00890001", "无原始证据不去零")
            h.expectNil(CatalogIdentity.scannedCode("RJ00890001",folder:"RJ890001 RJ890002"), "旧的多编号目录不能推定已购")
        }
        h.test("从 v28 升级、同一编号多份旧档、手动关联与失败回滚") {
            do {
                let db = try SQLiteDatabase.inMemory()
                try db.migrate(Schema.migrations.filter { $0.version <= 28 })
                let repo=LibraryRepository(database:db), lists=PlaylistRepository(database:db)
                let source=try repo.saveSource(LibrarySource(name:"旧库"))
                let remote=try repo.saveSource(LibrarySource(name:"测试",type:.webdav))
                func make(_ folder:String, _ code:String?=nil, _ kind:MediaLibraryKind = .collection) throws -> Int64 {
                    try repo.upsertWork(WorkRecord(title:"同名作品",rjCode:code,circleName:"青 井",seiyuuName:"青井、青 井",folderPath:folder,sourceID:source,libraryKind:kind))
                }
                let old=try make("aa","RJ89000001")
                _=try make("bb","RJ89000001")
                let blank=try make("cc")
                let personal=try make("dd","RJ89000002",.personal)
                try db.execute("UPDATE work SET last_played_position=123 WHERE id=?",[.integer(old)])
                let before=try db.query("SELECT * FROM work ORDER BY id")
                try repo.prepare()
                let upgraded=try db.query("SELECT * FROM work ORDER BY id")
                h.expect(before==upgraded, "保留所有旧档、位置和主键")
                let tags=try repo.catalogTagIndex()
                h.expect(tags.record("青 井",role:.circle) != nil, "升级后发现社团")
                try repo.mergeCatalogTags(role:.actor,from:"青 井",into:"青井")
                let newTags=try repo.catalogTagIndex()
                h.expectEqual(newTags.name("青 井",role:.actor),"青井","别名")
                h.expectEqual(newTags.name("青 井",role:.circle),"青 井","同名社团独立")
                do { try repo.linkCatalogWork(blank,edition:"RJ89000001"); h.expect(false,"不得再加同号") }
                catch CatalogError.alreadyAdded { h.expect(true,"同号拦截") }
                do { try repo.linkCatalogWork(personal,edition:"RJ89000002"); h.expect(false,"不能关联个人库") }
                catch CatalogError.missing { h.expect(true,"个人库隔离") }
                try repo.linkCatalogWork(blank,edition:"RJ89000003")
                var relations=try repo.catalogRelations()
                h.expectEqual(relations.explicit[blank],"RJ89000003","手工关联")
                try repo.detachCatalogLink(workID:blank)
                let after=try db.query("SELECT * FROM work ORDER BY id")
                h.expect(before==after,"解除手动关联无损")
                let code="RJ89000002"
                let group=try lists.createCollection(.favorites,name:"下次听")
                try repo.setCatalogFavorite(code,groups:[group])
                try lists.deleteCollection(.favorites,id:group)
                try repo.setCatalogWanted(code,wanted:true)
                let folder="RJ89000002 特典付き"
                let tracks=["WAV/01.wav","SEなし/01.wav","特典/02.wav"].map { path in
                    NetworkImportTrack(name:(path as NSString).lastPathComponent,relativePath:folder+"/"+path,
                        fileType:"wav",byteCount:512,modifiedAt:nil,resourceJSON:"{}")
                }
                func add() throws -> Int64 {
                    let id=try repo.importNetworkWork(sourceID:remote,title:"同名作品",library:.collection,tracks:tracks)
                    try repo.linkCatalogWork(id,edition:code,imported:true,circle:"青 井",actors:["A/B","C"])
                    try repo.prepareCatalogTracks(workID:id,folder:folder)
                    try repo.addCatalogPresets(id)
                    return id
                }
                do { try repo.networkTransaction { _=try add(); throw CatalogError.stale }; h.expect(false,"应拒绝已变化的索引") }
                catch CatalogError.stale { h.expect(true,"回滚") }
                relations=try repo.catalogRelations()
                h.expect(relations.wanted.contains(code) && relations.favorites[code]==[1],"撤销后保留想听和待转入的默认收藏")
                let count=try db.queryInt("SELECT count(*) FROM work")
                let trackCount=try db.queryInt("SELECT count(*) FROM track")
                h.expect(count==4 && trackCount==0 && relations.paths.isEmpty,"未写入空壳作品和音轨")
                let id=try repo.networkTransaction { try add() }
                let imported=try repo.work(id:id)
                h.expectEqual(imported?.seiyuuNames ?? [],["A/B","C"],"已购的复合姓名不拆分")
                let membership=try lists.favoriteMemberships()
                relations=try repo.catalogRelations()
                h.expect(membership[id]==[1] && !relations.wanted.contains(code) && relations.favorites[code]==nil,"一次性转移收藏")
                h.expect(relations.paths[CatalogPath(source:remote,path:tracks[0].relativePath)]==[id],"保留完整来源路径")
                let rows=try repo.tracks(workID:id)
                let ids=rows.map(\.id)
                h.expectEqual(rows.map(\.category.rawValue).sorted(),["bonus","main","main"],"目录名中的特典不影响本篇")
                h.expectEqual(CatalogGrouping.versions(rows).count,2,"音频版本不丢失")
                try repo.chooseMainVersion("WAV · WAV",workID:id,expected:ids)
                try repo.chooseMainVersion("SEなし · WAV",workID:id,expected:ids)
                let reference = #"{"sourceID":"00000000-0000-0000-0000-000000000001","root":"RJ89000007/差分"}"#
                let fileID = try repo.importNetworkWork(sourceID:remote,title:"特典台本",library:.collection,tracks:[],folderReferenceJSON:reference)
                if let fileWork = try repo.work(id:fileID) {
                    let key = "networkFiles." + fileWork.folderPath
                    let saved = try repo.setting(key)
                    h.expect(saved == reference && fileWork.trackCount == 0,"无音轨的作品保存文件夹引用")
                    _ = try repo.removeWorkFromLibrary(workID:fileID)
                    let absent = try repo.setting(key)
                    h.expect(absent == nil,"移出媒体库时一同清理本机文件夹引用")
                } else { h.expect(false,"纯附件作品不可见") }
                do {
                    _ = try repo.importNetworkWork(sourceID:remote,title:"空目录",library:.collection,tracks:[])
                    h.expect(false,"不得导入没有音轨也没有文件夹的位置")
                } catch LibraryEditingError.invalidAssetPath { h.expect(true,"拒绝空导入") }
                let updated=try repo.tracks(workID:id)
                h.expectEqual(updated.map(\.id).sorted(),ids.sorted(),"切换本篇不删除或替换音轨")
                h.expectEqual(updated.filter { $0.effectiveCategoryKey=="main" }.first?.relativePath,"SEなし/01.wav","选择本篇")
                h.expectEqual(updated.filter { $0.effectiveCategoryKey=="bonus" }.count,1,"保留特典")
                try repo.savePlaybackPosition(workID:id,trackID:ids[1],positionMS:16000,countAsPlay:false)
                try repo.savePlaybackPosition(workID:id,trackID:ids[0],positionMS:12450,countAsPlay:false)
                try repo.updateTrackDurations([(trackID:ids[0],durationMS:36000)])
                func confirm(_ trackID: Int64, old: String = "{}") throws {
                    try repo.confirmNetworkTrackRevision(workID:id,trackID:trackID,sourceID:remote,
                        previousJSON:old,replacementJSON:"{\"revision\":2}",byteCount:1024,modifiedAt:Date())
                }
                do { try confirm(ids[0],old:"stale"); h.expect(false,"不接受过时的网络文件确认") }
                catch LibraryEditingError.unavailable { h.expect(true,"过期确认已阻止") }
                let rejected = try repo.track(id:ids[0])
                h.expect(rejected?.fileSize==512 && rejected?.durationMS==36000,"拒绝后不改原音轨")
                try confirm(ids[1])
                let cleared = try repo.audioPlaybackPosition(workID:id,trackID:ids[1])
                h.expectEqual(cleared,0,"替换非最近播放的音轨只清除该轨进度")
                let other = try repo.work(id:id)
                h.expect(other?.lastPlayedPositionMS==12450,"不重置其他轨道的进度")
                guard let original = try repo.track(id:ids[0]) else { throw LibraryEditingError.unavailable }
                func refresh(_ old: String, bytes: Int64 = 512, path: String? = nil) throws {
                    try repo.refreshUnchangedNetworkTrack(workID:id,trackID:ids[0],sourceID:remote,
                        trackPath:path ?? original.filePath,previousJSON:old,replacementJSON:"{\"revision\":1}",
                        byteCount:bytes,modifiedAt:Date())
                }
                do { try refresh("{}",bytes:513); h.expect(false,"大小不同不可自动更新") }
                catch LibraryEditingError.unavailable { h.expect(true,"大小不同被阻止") }
                do { try refresh("{}",path:"network-track:other"); h.expect(false,"音轨身份不同不可自动更新") }
                catch LibraryEditingError.unavailable { h.expect(true,"身份冲突被阻止") }
                try refresh("{}")
                let kept = try repo.work(id:id)
                let keptTrack = try repo.track(id:ids[0])
                h.expect(kept?.lastPlayedPositionMS==12450 && kept?.lastPlayedTrackID==ids[0],"核对一致后保留续播")
                h.expect(keptTrack?.durationMS==36000 && keptTrack?.fileSize==512,"核对一致后保留时长")
                do { try refresh("{}"); h.expect(false,"旧核对不可覆盖新记录") }
                catch LibraryEditingError.unavailable { h.expect(true,"旧核对被阻止") }
                try confirm(ids[0],old:"{\"revision\":1}")
                let changed = try repo.track(id:ids[0])
                let revised = try repo.work(id:id)
                h.expect(changed?.fileSize==1024 && changed?.durationMS==nil,"已确认的文件重新检测时长")
                h.expect(revised?.lastPlayedTrackID==ids[0] && revised?.lastPlayedPositionMS==0,"同一轨道从头开始")
                let broken=try db.query("PRAGMA foreign_key_check")
                h.expect(broken.isEmpty,"外键完整")
            } catch { h.expect(false,"作品目录回归失败 \(error)") }
        }
    }
}
