import Foundation
import XCTest
@testable import ResourceAccessCore

final class NASFileIndexTests: XCTestCase {
    func testNestedSearchAndDuplicates() throws {
        let root=try ResourcePath("RJ12345678")
        let items = try ["WAV/01.wav","MP3/01.mp3","文档/第１话.vtt","文档/01.txt","台本/01.txt","图/封面.png","图/封面.png","特典/abc.xyz","特典/a.avi","其他/empty.wav",".tmp/f.wav"].map { try ResourcePath("RJ12345678/"+$0) }
        let idx=try NASFileIndex(paths:items,directory:root,root:root)
        XCTAssertEqual(idx.files.count,9)
        XCTAssertEqual(idx.counts[.document],3)
        XCTAssertEqual(idx.counts[.art],1)
        XCTAssertEqual(idx.counts[.movie],1)
        XCTAssertEqual(idx.counts[.other],1)
        XCTAssertEqual(idx.filtered("文档 1话",kind:.document).count,1)
        XCTAssertEqual(idx.filtered("01.txt",kind:nil).map(\.parent).sorted(),["台本","文档"].sorted())
        XCTAssertEqual(idx.filtered("01",kind:.audio).count,2)
        let sub=try root.appending("文档")
        XCTAssertEqual(idx.folderCounts[sub],2)
        let now=try NASFileIndex(paths:items,directory:root,root:root,live:[ResourceEntry(path:sub,metadata:.init(isDirectory:true))])
        XCTAssertEqual(now.files.count,2)
        XCTAssertThrowsError(try NASFileIndex(paths:items,directory:.root,root:root))
    }
}
