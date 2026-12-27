import XCTest
@testable import ResourceAccessCore

final class NASFileChangesTests: XCTestCase {
    func testMetadataAndMissingFiles() {
        let a = ResourceRevision(size: 1, modifiedAt: Date(timeIntervalSince1970: 100))
        let b = ResourceRevision(size: 1, modifiedAt: Date(timeIntervalSince1970: 105))
        let plan = NASFileChanges.compare(audio:["1.wav":a,"2.wav":b],files:["old.pdf","1.vtt","keep.jpg"],
            accepted:["1.vtt":a],current:["1.wav":b,"1.vtt":b,"keep.jpg":a,"bonus.mp3":.init(size:7),
                "new.jpg":b,"excluded.mp3":a,"other.wav":a,"renamed.wav":b],
            playable:["1.wav","bonus.mp3","excluded.mp3","other.wav","renamed.wav"],
            ignored:["excluded.mp3"],occupied:["other.wav"])
        XCTAssertEqual(plan.changedAttachments,["1.vtt"])
        XCTAssertEqual(plan.changedAudio,["1.wav"])
        XCTAssertEqual(plan.newAttachments,["new.jpg"])
        XCTAssertEqual(plan.newAudio,["bonus.mp3"])
        XCTAssertEqual(Set(plan.missing),["2.wav","old.pdf"])
        XCTAssertEqual(Set(plan.uncertain),["other.wav","renamed.wav"])
        XCTAssertTrue(plan.moves.isEmpty)
    }
    func testOnlyUniqueStrongProofMovesAnID() {
        let a = ResourceRevision(size:10,contentHash:String(repeating:"b",count:64))
        func compare(_ paths:[String]) -> NASFileChanges {
            NASFileChanges.compare(audio:["old.wav":a],files:[],accepted:[:],
                current:Dictionary(uniqueKeysWithValues:paths.map{($0,a)}),
                playable:Set(paths),ignored:[],occupied:[])
        }
        XCTAssertEqual(compare(["new.wav"]).moves,["old.wav":"new.wav"])
        XCTAssertTrue(compare(["new.wav","also.wav"]).moves.isEmpty)
        XCTAssertTrue(compare(["new.mp3"]).moves.isEmpty)
    }
    func testSeekYieldsAndCancelStopsWait() async throws {
        let source=UUID(),session=UUID(),budget=NASReadBudget()
        budget.update(.playing, source:source, session:session)
        budget.prepareForSeek(session)
        let waiting=Task { try await budget.yieldToPlayback(on:source) }
        try await budget.yieldToPlayback(on:UUID())
        try await Task.sleep(for:.milliseconds(90))
        waiting.cancel()
        do { try await waiting.value; XCTFail("should yield") } catch is CancellationError {}
        budget.end(session)
        try await budget.yieldToPlayback(on:source)
    }
}
