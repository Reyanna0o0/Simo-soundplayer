import Foundation
import HibikiCore

// Minimal NAS data shape for exercising CatalogSnapshot without UIKit or network credentials.
struct NASIndexedWork: Equatable {
    enum TrackCheck { case pending, empty }
    struct TrackPath: Equatable { let string: String }
    let id: String
    let sourceID: UUID
    let rjCode: String?
    let title: String
    var paths: [TrackPath] = []
    var coverPath: TrackPath?
    var hasTracks = false
    var trackCheck: TrackCheck? = .pending
}

@main
struct CatalogChecks {
    static func checkRepeatedSync() async throws {
        let token = UUID()
        func sync(_ previous: DLsiteFeed.Snapshot?, empty: Bool = false, customer: Int = 7) async throws -> DLsiteFeed.Snapshot {
            try await DLsiteFeed.synchronize(storeID: token, previous: previous, fetch: { endpoint in
                switch endpoint {
                case .authorize: return Data("{\"customer_id\":\(customer)}".utf8)
                case .count: return Data(#"{"user":2,"page_limit":4}"#.utf8)
                case .sales:
                    return Data(#"[{"workno":"RJ200001"},{"workno":"RJ200002"},{"workno":"RJ200003"},{"workno":"RJ200003"}]"#.utf8)
                case .works(let ids):
                    precondition(ids == ["RJ200001","RJ200002","RJ200003"])
                    if empty { return Data(#"{"works":[]}"#.utf8) }
                    return Data(#"{"works":[{"workno":"RJ200001","name":{"ja_JP":"A"}},{"workno":"RJ200002","name":"B"},{"workno":"RJ200003","name":"RJ200003"},{"workno":"RJ200099","name":"Not owned"}]}"#.utf8)
                }
            }, progress: { _,_ in })
        }
        let original = try await sync(nil)
        precondition(original.purchases.count == 3 && DLsiteFeed.Directory(original.purchases).workCount == 2)
        let linked = original.changingEdition("RJ200001", linking:"RJ200002")!
        for empty in [false, true] {
            let fresh = try await sync(linked, empty:empty)
            let index = DLsiteFeed.Directory(fresh.purchases)
            precondition(index.workCount == 1 && index.editions.count == 2 && index.pending.count == 1)
            precondition(index.pending[0].id == "RJ200003")
            precondition(index.editions.map(\.confirmedEditionGroup) == Array(linked.purchases.prefix(2)).map(\.confirmedEditionGroup))
        }
        do {
            _ = try await sync(linked, customer:8)
            preconditionFailure("No grouping should migrate to a different account")
        } catch DLsiteFailure.switched { }
        let external = try DLsiteFeed.offline(Data(#"{"purchases":[{"rjCode":"RJ200001","title":"Offline","confirmedEditionGroup":"00000000-0000-0000-0000-000000000001"}]}"#.utf8))
        precondition(external.first?.confirmedEditionGroup == nil)
        print("PASS full/partial refresh, duplicate and unowned rows, account changes blocked, offline file cannot silently group works")
    }
    static func main() async throws {
        try await checkRepeatedSync()
        let t = Date(timeIntervalSince1970: 100)
        let cover = URL(string: "https://img.dlsite.jp/modpub/sample.jpg")!
        let a = DLsitePurchase(rjCode:"RJ100001", title:"同名", circle:"社团", coverURL:cover, purchasedAt:t)
        let b = DLsitePurchase(rjCode:"RJ100002", title:"同名", circle:"社团", coverURL:cover, purchasedAt:t)
        let c = DLsitePurchase(rjCode:"BJ100003", title:"第三条", purchasedAt:t)
        let blank = DLsitePurchase(rjCode:"RJ100004", title:" RJ100004 ", purchasedAt:t)
        let otherBlank = DLsitePurchase(rjCode:"RJ100005", title:"rj100005", purchasedAt:t)
        let rows = [a,b,c,blank,otherBlank]
        let directory = DLsiteFeed.Directory(rows)
        precondition(directory.workCount == 3 && directory.editions.map(\.id) == [a.id,b.id,c.id])
        precondition(directory.pending.map(\.id) == [blank.id,otherBlank.id])
        precondition(rows.filter { $0.shouldEnrich(only: nil) } == [c])
        precondition(rows.filter { $0.shouldEnrich(only: blank.id) } == [blank])
        let sample = Data(#"[{"workno":"RJ100006","work_name":"Wrong"}]"#.utf8)
        let unchanged = try DLsiteFeed.enriched(blank, from: sample)
        precondition(!unchanged.hasWorkDetails && unchanged == blank)
        let manual = try DLsiteFeed.enriched(blank,from:Data(#"[{"workno":"RJ100004","work_name":"真实标题"}]"#.utf8))
        precondition(manual.hasWorkDetails && manual.purchasedAt == t)
        print("PASS no inference from identical title, artist, timestamp and cover, BJ work retained, two unresolved IDs explicitly verifiable only")

        let legacy = Data(#"{"key":"fixture","updated":1,"purchases":[{"rjCode":"RJ100005","title":"RJ100005","actors":[]}],"missingDetails":1}"#.utf8)
        let decoded = try JSONDecoder().decode(DLsiteFeed.Snapshot.self, from:legacy)
        precondition(DLsiteFeed.Directory(decoded.purchases).pending.count == 1)
        let snapshot = DLsiteFeed.Snapshot(key:"fixture",storeID:UUID(),updated:t,purchases:rows,missingDetails:2)
        precondition(snapshot.changingEdition(a.id,linking:blank.id) == nil)
        precondition(snapshot.changingEdition(a.id,linking:a.id) == nil)
        let grouped = snapshot.changingEdition(a.id,linking:b.id)!
        precondition(grouped.purchases.count == 5 && grouped.updated == t && grouped.key == snapshot.key)
        precondition(grouped.changingEdition(c.id,linking:b.id) == nil)
        let restored = try JSONDecoder().decode(DLsiteFeed.Snapshot.self,from:JSONEncoder().encode(grouped))
        precondition(DLsiteFeed.Directory(restored.purchases).workCount == 2)
        let linked = restored.changingEdition(a.id,linking:c.id)!
        precondition(DLsiteFeed.Directory(linked.purchases).workCount == 1)
        let separated = linked.changingEdition(b.id,linking:nil)!
        precondition(DLsiteFeed.Directory(separated.purchases).workCount == 2)
        let fullySplit = separated.changingEdition(c.id,linking:nil)!
        precondition(fullySplit.purchases == rows)
        print("PASS old cache load, explicit join and regroup, no implicit transitive merge, persisted group, reversible split")

        let lib = WorkRecord(id:17,title:"Local",rjCode:a.id,folderPath:"local",sourceID:4)
        let nas = NASIndexedWork(id:"nas-dir",sourceID: UUID(),rjCode:b.id,title:b.id)
        let unknown = NASIndexedWork(id:"nas-other",sourceID:UUID(),rjCode:blank.id,title:blank.id)
        let snapshotView = CatalogSnapshot.build(works:[lib],sources:[],sourceMap:[:],indexed:[nas,unknown],
            purchases:grouped.purchases,relations:CatalogRelations(),memberships:[:],tags:CatalogTagIndex())
        precondition(snapshotView.byKey[blank.id]?.purchased == false && snapshotView.byKey[otherBlank.id] == nil)
        precondition(snapshotView.byKey[a.id]?.joined == true && snapshotView.byKey[b.id]?.joined == false)
        precondition(snapshotView.byKey[a.id]?.inNAS == false && snapshotView.byKey[b.id]?.inNAS == true)
        precondition(snapshotView.byKey[b.id]?.folders.first == nas && snapshotView.workKeys[17] == a.id)
        precondition(snapshotView.displaying(snapshotView.items.filter(\.purchased)).count == 2)
        let search = snapshotView.displaying(snapshotView.items.filter { $0.id == b.id })
        precondition(search.count == 1 && search.first?.id == b.id)
        precondition(snapshotView.editions(of: search[0]).map(\.id) == [b.id,a.id])
        print("PASS grouping after filtering, correct per-edition NAS, library and receipt identity; pending receipt does not hide matching NAS folder")

        // Two editions share one folder, but only one of them is in the NAS folder.
        var first = snapshotView.byKey[a.id]!
        var second = snapshotView.byKey[b.id]!
        var third = snapshotView.byKey[c.id]!
        first.favoriteGroups = [1]
        second.favoriteGroups = [1, 2]
        third.favoriteGroups = [1, 3]
        second.folders[0].coverPath = .init(string: "folder/cover.jpg")
        third.work.resolvedCoverPath = "/fixture/local.jpg"
        third.work.title = "A"
        let saved = [first, second, third]
        func previews(_ items: [CatalogItem], order: CatalogOrder = .original,
                      official: Bool = true, nas: Bool = true) -> [Int64: CatalogSnapshot.FavoritePreview] {
            snapshotView.favoritePreviews(in: items, order: order, allowOfficial: official, allowNAS: nas)
        }
        let folders = previews(saved)
        precondition(folders[1]?.count == 2 && folders[1]?.cover?.id == first.work.id)
        precondition(folders[2]?.count == 1 && folders[2]?.cover?.id == second.work.id)
        precondition(folders[3]?.cover?.resolvedCoverPath == "/fixture/local.jpg" && folders[4] == nil)
        precondition(previews(saved, order: .code)[1]?.cover?.id == second.work.id)
        let onNAS = previews(saved.filter(\.inNAS), official: false)
        precondition(onNAS[1]?.count == 1 && onNAS[1]?.nasFallback?.id == nas.id && onNAS[3] == nil)
        precondition(previews(saved, official: false)[1]?.cover?.id == third.work.id)
        let hidden = previews(saved, official: false, nas: false)
        precondition(hidden[2]?.count == 1 && hidden[2]?.cover == nil && hidden[2]?.nasFallback == nil)
        precondition(previews([]).isEmpty)
        print("PASS favorite folder artwork follows scope, order, membership, editions, local/NAS fallback and privacy")

        let later = t.addingTimeInterval(86400)
        let early = DLsitePurchase(rjCode:a.id, title:"A", purchasedAt:t, releasedAt:later, updatedAt:t)
        let late = DLsitePurchase(rjCode:b.id, title:"B", purchasedAt:later, releasedAt:t, updatedAt:later)
        let linkedWork = WorkRecord(id:21,title:"Manual",folderPath:"manual",sourceID:4)
        let pending = WorkRecord(id:22,title:"Missing",rjCode:blank.id,folderPath:"pending",sourceID:4)
        let media = [pending,lib,linkedWork]
        var relations = CatalogRelations()
        relations.explicit[linkedWork.id] = b.id
        func build(_ purchases: [DLsitePurchase]) -> CatalogSnapshot {
            CatalogSnapshot.build(works:media,sources:[],sourceMap:[:],indexed:[],purchases:purchases,
                relations:relations,memberships:[:],tags:CatalogTagIndex())
        }
        let current = build([early,late,blank])
        for option in [MediaWorkOrder.purchaseNewest,.updateNewest,.releaseOldest] {
            precondition(option.applyingDates(to:media,catalog:current).map(\.id) == [21,17,22])
        }
        for option in [MediaWorkOrder.purchaseOldest,.updateOldest,.releaseNewest] {
            precondition(option.applyingDates(to:media,catalog:current).map(\.id) == [17,21,22])
        }
        precondition(MediaWorkOrder.updateNewest.applyingDates(to:[pending,lib],catalog:current).map(\.id)==[17,22])
        precondition(MediaWorkOrder.purchaseNewest.applyingDates(to:media,catalog:build([early])).first?.id==17)
        precondition(MediaWorkOrder.custom.applyingDates(to:media,catalog:current)==media)
        precondition(MediaWorkOrder.choices(for:.personal).count==4 && MediaWorkOrder.choices(for:.collection).count==10)
        let group = "test.library.sort." + UUID().uuidString
        let preferences = UserDefaults(suiteName:group)!
        defer { preferences.removePersistentDomain(forName:group) }
        let orders = WorkOrderPreferences(defaults:preferences)
        preferences.set("rjCode",forKey:WorkOrderPreferences.sortKey(.personal))
        orders.setSelectedSort(.purchaseOldest,for:.collection)
        precondition(WorkOrderPreferences(defaults:preferences).selectedSort(for:.collection) == .purchaseOldest)
        precondition(orders.selectedSort(for:.personal) == .custom)
        print("PASS six library date orders, manual links, pending data last, filters, resync, saved order, library isolation")
    }
}
