import XCTest
import Foundation
import ResourceAccessCore
import ResourceAccessSMB
import ResourceAccessHTTP

final class NASFolderListingTests: XCTestCase {
    private struct Tree: ResourceAdapter {
        let connection: SourceConnection
        let files: [String:[String]]
        init(_ files: [String:[String]]) throws {
            connection = try SourceConnection(kind:.smb,endpoint:URL(string:"smb://nas.invalid/selected")!)
            self.files = files
        }
        func metadata(at path:ResourcePath) async throws -> ResourceMetadata { XCTFail("no metadata reads expected"); throw ResourceAccessError.notFound }
        func probe(at path:ResourcePath) async throws -> ResourceProbe { XCTFail("no probes expected"); throw ResourceAccessError.notFound }
        func read(at path:ResourcePath,range:ByteRange,expectedRevision:ResourceRevision?) async throws -> ResourceChunk { XCTFail("no downloads"); throw ResourceAccessError.notFound }
        func listChildren(at path:ResourcePath) async throws -> [ResourceEntry] {
            guard let children = files[path.string] else { throw ResourceAccessError.temporarilyUnavailable }
            return try children.map { name in
                let p = name.first == "!" ? try ResourcePath(String(name.dropFirst())) : try path.appending(name)
                return ResourceEntry(path:p,metadata:.init(size:name == "empty.wav" ? 0 : 100,
                    isDirectory: name.first == "#" || name == "staging" || files[p.string] != nil || name == "offline"))
            }
        }
    }

    func testChosenScopeDeduplicatesVersionsByFolderNotBasename() async throws {
        let root = try ResourcePath("测试音声库")
        let tree = try Tree([
            "测试音声库":["#recycle","staging","月灯舎","RJ12345678","empty.wav","archive.zip"],
            "测试音声库/月灯舎":["RJ1234567_作品一","RJ00000009_作品二"],
            "测试音声库/月灯舎/RJ1234567_作品一":["本篇","特典","cover.jpg","sample.flac"],
            "测试音声库/月灯舎/RJ1234567_作品一/本篇":["01.wav","01.mp3","10.mp3","2.mp3"],
            "测试音声库/月灯舎/RJ1234567_作品一/特典":["01.wav"],
            "测试音声库/月灯舎/RJ00000009_作品二":["a.MP3"],
            "测试音声库/RJ12345678":["a.m4a"]
        ])
        let r = try await NASFolderListing.scan(adapter:tree,root:root,singleWork:false,supported:["mp3","m4a","wav"])
        XCTAssertEqual(r.folders.count,3); XCTAssertEqual(r.unsupportedCount,1); XCTAssertEqual(r.skippedEmpty,1)
        let one = try XCTUnwrap(r.folders.first { $0.folder.string.hasSuffix("作品一") })
        XCTAssertEqual(one.audio.count,5); XCTAssertEqual(one.cover?.components.last,"cover.jpg")
        let names = one.audio.compactMap { $0.components.last }
        XCTAssertLessThan(try XCTUnwrap(names.firstIndex(of:"2.mp3")),try XCTUnwrap(names.firstIndex(of:"10.mp3")))
        let single = try await NASFolderListing.scan(adapter:tree,root:one.folder,singleWork:true,supported:["mp3","wav"])
        XCTAssertEqual(single.folders.count,1); XCTAssertEqual(single.folders.first?.audio,one.audio)
    }

    func testIncrementalSkipsKnownWorkTreesAndFindsNestedAdditions() async throws {
        let r = try ResourcePath("books")
        let tree = try Tree(["books":["RJ100001", "series", "staging", "RJ300003", "RJ400004"],
                             "books/RJ100001":["offline"], "books/series":["RJ100002","RJ100003"],
                             "books/series/RJ100002":["offline"], "books/series/RJ100003":["2.wav"],
                             "books/RJ300003":["WAV"],"books/RJ300003/WAV":["1.wav"],
                             "books/RJ400004":["empty.wav"]])
        let known = Set(try ["RJ100001","series/RJ100002","missing"].map { try ResourcePath("books/"+$0) })
        let result = try await NASFolderListing.scan(adapter:tree, root:r, singleWork:false,
            supported:["wav"], indexedFolders:known)
        XCTAssertEqual(Set(result.folders.map(\.folder.string)),["books/RJ300003","books/series/RJ100003"])
        XCTAssertEqual(result.directoriesRead,6)
        XCTAssertTrue(result.missingKnownFolders)
        XCTAssertEqual(result.skippedEmpty,1)
        let paid = try await NASFolderListing.scan(adapter:tree, root:r, singleWork:false,
            supported:["wav"],indexedFolders:known,includeTopLevel:{ ["RJ300003","RJ100001"].contains($0) })
        XCTAssertEqual(paid.folders.map(\.folder.string),["books/RJ300003"])
        XCTAssertEqual(paid.directoriesRead,3)
        XCTAssertFalse(paid.missingKnownFolders)
    }

    func testFlatCollectionRequestSavingsAndPaidFilterSafety() async throws {
        let names=(100000...100999).map { "RJ\($0)" }
        var files=["books":names+["RJ110000","outside","1.wav"]]
        for name in names + ["RJ110000","outside"] {
            files["books/"+name]=["MP3","WAV"]
            files["books/"+name+"/MP3"]=["1.mp3"]
            files["books/"+name+"/WAV"]=["1.wav"]
        }
        let known=Set(try names.map { try ResourcePath("books/"+$0) })
        let root=try ResourcePath("books"), tree=try Tree(files)
        let full=try await NASFolderListing.scan(adapter:tree,root:root,singleWork:false,supported:["mp3","wav"])
        let added=try await NASFolderListing.scan(adapter:tree,root:root,singleWork:false,supported:["mp3","wav"],indexedFolders:known)
        let paid=try await NASFolderListing.scan(adapter:tree,root:root,singleWork:false,supported:["mp3","wav"],indexedFolders:known,includeTopLevel:{ $0=="RJ110000" })
        XCTAssertEqual(full.directoriesRead,3007)
        XCTAssertEqual(added.directoriesRead,7)
        XCTAssertEqual(paid.directoriesRead,4)
        XCTAssertEqual(paid.folders.count,1)
        XCTAssertEqual(paid.folders.first?.audio.count,2)
        XCTAssertFalse(added.missingKnownFolders)
        print("Synthetic 1000 saved + 2 new. Directory reads full=\(full.directoriesRead), incremental=\(added.directoriesRead), purchased=\(paid.directoriesRead)")
        let bad=try Tree(["books":["!elsewhere/audio.mp3"]])
        do {
            _ = try await NASFolderListing.scan(adapter:bad,root:root,singleWork:false,supported:["mp3"],indexedFolders:known,includeTopLevel:{ _ in false })
            XCTFail("Filtering must not bypass validation")
        } catch is ResourceAccessError {}
    }

    func testPaidFirstPassUsesOneListingAndReusesPicker() async throws {
        let root = try ResourcePath("selected")
        let names = (100000...100999).map { "RJ\($0)" }
        var files = ["selected": names + ["staging","@eaDir","RJ200000","audio.wav"]]
        for n in names + ["RJ200000"] { files["selected/"+n] = ["MP3","WAV"] }
        for n in names {
            files["selected/"+n+"/MP3"] = ["01.mp3"]
            files["selected/"+n+"/WAV"] = ["01.wav"]
        }
        let tree = try Tree(files)
        let paid = Set(names)
        let old = try await NASFolderListing.scan(adapter:tree,root:root,singleWork:false,
            supported:["mp3","wav"],includeTopLevel:{ paid.contains($0) })
        let quick = try await NASFolderListing.matchFolders(adapter:tree,root:root,matching:{ paid.contains($0) })
        XCTAssertEqual(old.directoriesRead,3001)
        XCTAssertEqual(quick.directoriesRead,1)
        XCTAssertEqual(quick.folders.map(\.folder),old.folders.map(\.folder))
        XCTAssertTrue(quick.folders.allSatisfy { $0.audio.isEmpty && $0.cover == nil })
        let preview = try await NASFolderListing.preview(adapter:tree,root:root)
        let reused = try await NASFolderListing.matchFolders(adapter:tree,root:root,preview:preview,
            matching:{ paid.contains($0) })
        XCTAssertEqual(reused.directoriesRead,0)
        XCTAssertEqual(reused.folders,quick.folders)
        let work = try await NASFolderListing.scan(adapter:tree,root:quick.folders[0].folder,
            singleWork:true,supported:["mp3","wav"])
        XCTAssertEqual(work.directoriesRead,3)
        XCTAssertEqual(work.folders.first?.audio.count,2)
        print("1000 purchased folders: previous=\(old.directoriesRead), quick=\(quick.directoriesRead), after picker=\(reused.directoriesRead), first detail=\(work.directoriesRead)")
    }

    func testQuickPreviewIsScopedAndRejectsMalformedResults() async throws {
        let root = try ResourcePath("selected")
        let tree = try Tree(["selected":["offline","staging","#recycle","1.wav","RJ100001","bad.tmp"],
                             "selected/RJ100001":["offline"],"selected/bad.tmp":["offline"],"other":[]])
        let list = try await NASFolderListing.preview(adapter:tree,root:root)
        let paid = try await NASFolderListing.matchFolders(adapter:tree,root:root,preview:list,matching:{ _ in true })
        XCTAssertEqual(Set(paid.folders.map(\.folder.string)),["selected/offline","selected/RJ100001"])
        let other = try await NASFolderListing.matchFolders(adapter:tree,root:ResourcePath("other"),
            preview:list,matching:{ _ in true })
        XCTAssertEqual(other.directoriesRead,1)
        XCTAssertTrue(other.folders.isEmpty)
        let otherSource = try Tree(["selected":[]])
        let rebound = try await NASFolderListing.matchFolders(adapter:otherSource,root:root,preview:list,
            indexedFolders:Set(paid.folders.map(\.folder)),matching:{ _ in true })
        XCTAssertEqual(rebound.directoriesRead,1)
        XCTAssertTrue(rebound.folders.isEmpty && rebound.missingKnownFolders)
        for bad in [["!unrelated/RJ100001"],["RJ100001","RJ100001"]] {
            do {
                _ = try await NASFolderListing.matchFolders(adapter:Tree(["selected":bad]),root:root,matching:{ _ in false })
                XCTFail("Directory validation must precede filtering")
            } catch is ResourceAccessError {}
        }
    }

    func testRejectsEscapedDuplicatesLimitsAndPartialReads() async throws {
        for children in [["!elsewhere/file.wav"],["x.wav","x.wav"],["ok.wav","offline"],["1.mp3","2.mp3","3.mp3"]] {
            let tree = try Tree(["only":children])
            do {
                _ = try await NASFolderListing.scan(adapter:tree,root:ResourcePath("only"),singleWork:false,
                    supported:["mp3","wav"],maxEntries:2)
                XCTFail("partial success must not replace the last snapshot")
            } catch is ResourceAccessError {}
        }
    }

    func testRenameRejectsInvalidOrEscapingNamesAndRoot() throws {
        let source = try ResourcePath("chosen/Japanese")
        for name in ["","Japanese","japanese","..","a/b","a\\b"," .z",".a","%2f","x:y","staging","x."] {
            XCTAssertThrowsError(try source.siblingDirectory(named:name))
        }
        XCTAssertThrowsError(try ResourcePath.root.siblingDirectory(named:"new"))
        XCTAssertEqual(try source.siblingDirectory(named:"日本語").string,"chosen/日本語")
    }

    func testWebDAVRenameIsScopedConditionalAndRefusesOverwrite() async throws {
        let adapter = try httpMockAdapter(kind:.webDAV)
        HTTPMockProtocol.install { _ in .init(status:201) }
        try await adapter.renameDirectory(ResourcePath("alpha"),to:"beta",expected:.init(etag:"\"v2\""))
        let request = try XCTUnwrap(HTTPMockProtocol.requests.first)
        XCTAssertEqual(request.httpMethod,"MOVE")
        XCTAssertEqual(request.value(forHTTPHeaderField:"Overwrite"),"F")
        XCTAssertEqual(request.value(forHTTPHeaderField:"If-Match"),"\"v2\"")
        XCTAssertTrue(request.value(forHTTPHeaderField:"Destination")?.hasSuffix("/selected/beta/") == true)
        for status in [207,412,403] {
            HTTPMockProtocol.install { _ in .init(status:status) }
            do { try await adapter.renameDirectory(ResourcePath("alpha"),to:"beta",expected:nil); XCTFail("unexpected success") }
            catch is ResourceAccessError {}
            XCTAssertEqual(HTTPMockProtocol.requests.count,1)
        }
    }
}

private actor NASRenameFixture: SMBNoReplaceRenameTransport {
    var commands: [String] = []
    func stat(_ request: SMBRequest) -> SMBFileInfo {
        SMBFileInfo(kind:.directory, modifiedAt:Date(timeIntervalSince1970:1))
    }
    func listChildren(_ request: SMBRequest) -> [SMBDirectoryItem] { [] }
    func read(_ request: SMBRequest, range: ByteRange) throws -> Data { throw ResourceAccessError.permissionDenied }
    func renameDirectory(_ request: SMBRequest, to destination: ResourcePath) {
        commands.append(request.path.string + " -> " + destination.string)
    }
}

extension NASFolderListingTests {
    func testSMBNoReplaceRenameStaysInShareAndRejectsChangedRevision() async throws {
        let connection = try SourceConnection(kind:.smb,endpoint:URL(string:"smb://nas.invalid/share/library")!)
        let writer = NASRenameFixture()
        let adapter = try SMBResourceAdapter(connection:connection,credentialProvider:InMemoryCredentialStore(),transport:writer)
        let path = try ResourcePath("group/RJ12345678_前")
        for invalid in ["bad/name", "bad?name", "bad:name", ".."] {
            do { try await adapter.renameDirectory(path,to:invalid,expected:nil); XCTFail("invalid name allowed") }
            catch is ResourceAccessError {}
        }
        do {
            try await adapter.renameDirectory(path,to:"changed",expected:.init(modifiedAt:Date(timeIntervalSince1970:2)))
            XCTFail("stale directory should not be renamed")
        } catch ResourceAccessError.resourceChanged {}
        try await adapter.renameDirectory(path,to:"RJ12345678_後",expected:.init(modifiedAt:Date(timeIntervalSince1970:1)))
        let actual = await writer.commands
        XCTAssertEqual(actual,["library/group/RJ12345678_前 -> library/group/RJ12345678_後"])
    }
}

extension NASFolderListingTests {
    func testFullFileInventoryAndDeferredNewWork() async throws {
        let root=try ResourcePath("测试音声库")
        let work=try root.appending("RJ12345678 作品")
        let tree = try Tree([root.string:["RJ12345678 作品","staging","@eaDir","旧作"],
            work.string:["台本","特典","01.flac","empty.wav","02.mp3","封面.jpg",".DS_Store","未完成.part"],
            work.string+"/台本":["01.vtt","script.txt","01.pdf","中文.ass","JP.srt"],
            work.string+"/特典":["01.jpg","illustration.psd","壁紙.webp","特典.zip","未知.xyz","読んで"],
            "测试音声库/旧作":["offline"]])
        let known=Set([try root.appending("旧作")])
        let quick=try await NASFolderListing.scan(adapter:tree,root:root,singleWork:false,supported:["mp3","flac","wav"],indexedFolders:known,
            deferTopLevel:{$0.hasPrefix("RJ")})
        XCTAssertEqual(quick.directoriesRead,1)
        XCTAssertEqual(quick.folders.first?.deferred,true)
        XCTAssertNil(quick.folders.first?.otherFiles)
        let full=try await NASFolderListing.scan(adapter:tree,root:work,singleWork:true,supported:["mp3","flac","wav"])
        let one=try XCTUnwrap(full.folders.first)
        XCTAssertEqual(one.audio.map { $0.components.last! }, ["01.flac","02.mp3"])
        XCTAssertEqual(full.skippedEmpty,1)
        let expected:Set<String> = ["台本/01.vtt","台本/script.txt","台本/01.pdf","台本/中文.ass","台本/JP.srt","特典/01.jpg","特典/illustration.psd","特典/壁紙.webp","特典/特典.zip","特典/未知.xyz","特典/読んで","封面.jpg","empty.wav"]
        XCTAssertEqual(Set(try XCTUnwrap(one.otherFiles).map(\.string)), expected)
        XCTAssertEqual(try JSONDecoder().decode(NASFolderListing.self,from:JSONEncoder().encode(one)),one)
    }

    func testNoAudioStillBrowsableAndNoPhantomLooseFiles() async throws {
        let tree = try Tree(["":["cover.jpg","作品A","作品B","作品C","空"], "作品A":["特典"],"作品A/特典":["voice.ogg","bonus.jpeg"],
            "作品B":["挿絵.psd","台本.pdf"],"作品C":["特典.7z"],"空":[]])
        let r=try await NASFolderListing.scan(adapter:tree,root:.root,singleWork:false,supported:["mp3","wav"])
        XCTAssertEqual(r.folders.count,3)
        XCTAssertEqual(r.folders.compactMap(\.otherFiles).flatMap{$0}.count,5)
        XCTAssertTrue(r.folders.allSatisfy{$0.audio.isEmpty})
        XCTAssertEqual(r.unsupportedCount,1)
    }
}

extension NASFolderListingTests {
    func testThousandNewWorksCanOpenWithoutRecursion() async throws {
        let children=(100000...100999).map { "RJ\($0)" }
        var files=["测试音声库":children]
        for child in children { files["测试音声库/"+child]=["offline"] }
        let root=try ResourcePath("测试音声库")
        let result=try await NASFolderListing.scan(adapter:Tree(files),root:root,singleWork:false,
            supported:["wav","mp3","flac"],deferTopLevel:{$0.hasPrefix("RJ")})
        XCTAssertEqual(result.directoriesRead,1)
        XCTAssertEqual(result.folders.count,1000)
        XCTAssertTrue(result.folders.allSatisfy{$0.deferred == true && $0.audio.isEmpty})
        print("1000 new RJ folders, ordinary discovery directory requests:",result.directoriesRead)
    }

    func testBatchSelectionAndBrowseWithoutPerTrackStat() async throws {
        let root=try ResourcePath("選択/RJ12345678 作品")
        let folder=try root.appending("WAV")
        let tracks=(1...120).map{"\($0).wav"}
        let tree=try Tree([folder.string:tracks + ["other.wav"]])
        let paths=try tracks.map { try folder.appending($0) }
        let info=try await NASImportInventory.metadata(paths,using:tree)
        XCTAssertEqual(Set(info.keys),Set(paths))
        XCTAssertEqual(try NASImportInventory.roots(for:paths,indexed:[]),[root])
        XCTAssertEqual(try NASImportInventory.roots(for:paths,indexed:[folder]),[folder])
        let extra=try root.appending("特典").appending("イラスト（差分）.psd")
        let cached=try NASImportInventory.cachedChildren(paths + [extra],in:root,below:root)
        XCTAssertEqual(Set(cached.map(\.path.string)),[folder.string,root.string+"/特典"])
        XCTAssertTrue(cached.allSatisfy(\.metadata.isDirectory))
        let row=ResourceEntry(path:extra,metadata:.init(size:2))
        XCTAssertThrowsError(try NASImportInventory.children([row],in:folder,below:root))
        XCTAssertThrowsError(try NASImportInventory.children([row],in:.root,below:root))
        let other=try root.appending("特典")
        XCTAssertEqual(try NASImportInventory.children([row],in:other,below:root),[row])
        XCTAssertThrowsError(try NASImportInventory.children([row,row],in:other,below:root))
        print("120 selected SMB tracks in one directory: 1 listing, 0 per-track metadata reads")
    }
}
