import Foundation

enum CatalogScope: String, CaseIterable, Identifiable {
    case library = "媒体库", nas = "NAS", purchased = "DLsite 已购"
    var id: String { rawValue }
}

// Stable navigation uses id. A card must still redraw when a scan or a sync
// changes its sources, dates, metadata or status without changing that id.
struct CatalogItem: Identifiable, Equatable {
    let id: String
    var work: WorkRecord
    var members: [WorkRecord]
    var folders: [NASIndexedWork]
    var purchase: DLsitePurchase?
    var favoriteGroups: Set<Int64>
    var localCopy: Bool
    var wanted: Bool
    // A display-only split must never create a new product or copy playback data.
    // Personal marks and manual imports keep using the underlying product number.
    static func productKey(for key:String) -> String {
        key.hasPrefix("separate:") ? String(key.dropFirst("separate:".count)) : key
    }
    var productKey: String { Self.productKey(for:id) }
    var joined: Bool { !members.isEmpty }
    var inNAS: Bool { !folders.isEmpty }
    var purchased: Bool { purchase != nil }
    var status: String {
        var values = [joined ? "已入库" : "未入库"]
        if localCopy { values.append("本机") }
        if inNAS {
            values.append("NAS")
            if !folders.contains(where:\.hasTracks) {
                values.append(folders.contains(where: { $0.trackCheck == .pending }) ? "待核对音轨" : "未找到支持的音轨")
            }
        } else if !joined { values.append("未匹配音频") }
        else if !localCopy { values.append("网络来源") }
        if purchased { values.append("DLsite 已购") }
        if wanted && !joined { values.append("想听") }
        return values.joined(separator: " · ")
    }
    func matches(_ scope: CatalogScope) -> Bool {
        switch scope { case .library:return joined; case .nas:return inNAS; case .purchased:return purchased }
    }
}

struct CatalogSnapshot {
    var items: [CatalogItem] = []
    var byKey: [String: CatalogItem] = [:]
    var workKeys: [Int64: String] = [:]
    var byWork: [Int64: WorkRecord] = [:]
    var conflictingFolders = Set<String>()
    private(set) var editionKeys: [UUID: [String]] = [:]

    /// Collapse only rows matching the user's filter, after sorting. A search
    /// for the second edition must surface that edition, even if it is unjoined.
    func displaying(_ filtered: [CatalogItem]) -> [CatalogItem] {
        guard !editionKeys.isEmpty else { return filtered }
        var groups = Set<UUID>()
        return filtered.filter { item in
            guard let group = item.purchase?.confirmedEditionGroup else { return true }
            return groups.insert(group).inserted
        }
    }

    struct FavoritePreview {
        let count: Int
        let cover: WorkRecord?
        let nasFallback: NASIndexedWork?
    }

    /// Filter by folder before collapsing editions, just as the destination grid
    /// does. A different edition may be the only one saved in this folder.
    func favoritePreviews(in items: [CatalogItem], order: CatalogOrder,
                          allowOfficial: Bool, allowNAS: Bool) -> [Int64: FavoritePreview] {
        var folders = [Int64: [CatalogItem]]()
        for item in order.ordered(items.filter { !$0.favoriteGroups.isEmpty }) {
            for id in item.favoriteGroups { folders[id, default: []].append(item) }
        }
        return folders.mapValues { members in
            let visible = displaying(members)
            let cover = visible.first {
                $0.work.resolvedCoverPath != nil || (allowOfficial && $0.work.dlsiteCoverURL != nil)
            }
            // Index lookups only. A visible row may request at most one NAS
            // fallback, and only if there is no local or enabled official cover.
            let nas = cover == nil && allowNAS
                ? visible.lazy.flatMap(\.folders).first { $0.coverPath != nil } : nil
            return FavoritePreview(count: visible.count, cover: cover?.work, nasFallback: nas)
        }
    }

    func groupIDs(for items: [CatalogItem]) -> [Int64: UUID] {
        guard !editionKeys.isEmpty else { return [:] }
        var map = [Int64: UUID]()
        for item in items { map[item.work.id] = item.purchase?.confirmedEditionGroup }
        return map
    }

    func editions(of item: CatalogItem) -> [CatalogItem] {
        guard let group = item.purchase?.confirmedEditionGroup,
              let keys = editionKeys[group], keys.count > 1 else { return [] }
        return [item] + keys.filter { $0 != item.id }.compactMap { byKey[$0] }
    }

    /// A product code, not the display language, groups records. Every existing
    /// media record keeps its own playback identifiers, position and history.
    static func build(works:[WorkRecord], sources:[LibrarySource], sourceMap:[UUID:Int64],
                      indexed:[NASIndexedWork], purchases:[DLsitePurchase], relations:CatalogRelations,
                      memberships:[Int64:Set<Int64>], tags:CatalogTagIndex,
                      unlinkedFolders:Set<String> = []) -> CatalogSnapshot {
        var result = CatalogSnapshot()
        let localSources=Set(sources.filter { $0.type == .local }.map(\.id))
        var sales:[String:DLsitePurchase]=[:], directories:[String:[NASIndexedWork]]=[:]
        var members:[String:[WorkRecord]]=[:], pathMatches:[Int64:Set<String>]=[:]
        var order=[String](), seen=Set<String>()
        func enqueue(_ key:String) { if seen.insert(key).inserted { order.append(key) } }
        for sale in purchases where sale.hasWorkDetails {
            guard let key=CatalogIdentity.code(sale.rjCode) else { continue }
            sales[key]=sale
            enqueue(key)
        }
        let all=works.filter { $0.libraryKind == .collection }.map { work in
            var value=work
            value.rjCode=CatalogIdentity.scannedCode(work.rjCode,folder:work.folderPath,edited:relations.editedCodes.contains(work.id))
            return value
        }
        let records=Dictionary(all.map { ($0.id,$0) },uniquingKeysWith:{ a,_ in a })
        // The user's existing library links take precedence. A disabled collection
        // cannot bypass duplicate prevention by importing an already-joined RJ.
        let joinedCodes = Set(all.compactMap { CatalogIdentity.code(relations.explicit[$0.id] ?? $0.rjCode) })
        for folder in indexed where folder.hasTracks || folder.trackCheck != nil {
            let scanned=CatalogIdentity.scannedCode(folder.rjCode,folder:folder.title)
            let product=CatalogIdentity.key(code:scanned,folder:folder.id)
            let separate = unlinkedFolders.contains(folder.id) && scanned != nil && !joinedCodes.contains(product)
            let key = separate ? "separate:" + product : product
            directories[key,default:[]].append(folder)
            enqueue(key)
            guard let source=sourceMap[folder.sourceID] else { continue }
            for path in folder.paths {
                for workID in relations.paths[CatalogPath(source:source,path:path.string)] ?? [] {
                    guard let work=records[workID] else { continue }
                    let bound = relations.explicit[workID] ?? CatalogIdentity.code(work.rjCode)
                    if let bound, bound != key {
                        result.conflictingFolders.insert(folder.id)
                    } else if !relations.editedCodes.contains(workID) {
                        pathMatches[workID,default:[]].insert(key)
                    }
                }
            }
        }
        for work in all {
            let candidates=pathMatches[work.id] ?? []
            let exact = candidates.count == 1 ? candidates.first : nil
            let key = relations.explicit[work.id] ?? CatalogIdentity.code(work.rjCode) ?? exact ?? "local:\(work.id)"
            members[key,default:[]].append(work); result.workKeys[work.id]=key
            enqueue(key)
        }
        for (index,key) in order.enumerated() {
            let sale=sales[key], folders=directories[key] ?? []
            let original = members[key] ?? []
            let product = CatalogItem.productKey(for:key)
            var favoriteIDs = relations.favorites[product] ?? []
            let real=original.map { record -> WorkRecord in
                var w=record
                if let sale {
                    if !relations.editedTitles.contains(w.id), sale.title != sale.rjCode, !sale.title.isEmpty {
                        w.title = sale.title
                    }
                    if !relations.editedCircles.contains(w.id), let circle=sale.circle, !circle.isEmpty { w.circleName=circle }
                    if !relations.editedActors.contains(w.id), !sale.actors.isEmpty {
                        w.seiyuuNames=sale.actors
                        w.seiyuuName=sale.actors.joined(separator:"、")
                    }
                    if w.coverAssetPath == nil || relations.importedCovers.contains(w.id) { w.dlsiteCoverURL=sale.coverURL }
                }
                favoriteIDs.formUnion(memberships[w.id] ?? [])
                w=tags.applying(to:w)
                result.byWork[w.id]=w
                return w
            }
            var card: WorkRecord
            if let stored=real.first { card=stored }
            else {
                card=WorkRecord(id:-1-Int64(index),title:(sale?.title == sale?.rjCode ? nil : sale?.title) ?? folders.first?.title ?? product,
                                rjCode:CatalogIdentity.code(product),circleName:sale?.circle,folderPath:"",sourceID:-1)
                card.dlsiteCoverURL=sale?.coverURL
                card.seiyuuNames=sale?.actors ?? []
                card=tags.applying(to:card)
            }
            if real.count > 1, let sale, sale.title != sale.rjCode, !relations.editedTitles.contains(card.id) { card.title=sale.title }
            if card.rjCode == nil { card.rjCode=CatalogIdentity.code(product) }
            card.favorite = !favoriteIDs.isEmpty
            let item=CatalogItem(id:key,work:card,members:real,folders:folders,purchase:sale,
                favoriteGroups:favoriteIDs,localCopy:real.contains { localSources.contains($0.sourceID) },
                wanted:relations.wanted.contains(product))
            if let group = sale?.confirmedEditionGroup { result.editionKeys[group, default: []].append(key) }
            result.byKey[key]=item; result.items.append(item)
        }
        return result
    }
}
