import Foundation

/// These dates describe a transaction or a product, never a file timestamp,
/// the date a library record was created, or the last time a sync finished.
enum CatalogDateField: CaseIterable {
    case purchase, release, update

    var title: String {
        switch self {
        case .purchase: return "购买日期"
        case .release: return "发售日"
        case .update: return "更新日"
        }
    }

    func value(_ purchase: DLsitePurchase?) -> Date? {
        switch self {
        case .purchase: return purchase?.purchasedAt
        case .release: return purchase?.releasedAt
        case .update: return purchase?.updatedAt
        }
    }

    func display(_ date: Date) -> String {
        var calendar = Calendar(identifier: .gregorian)
        // Catalog dates are published in Japan. Purchases are shown locally.
        calendar.timeZone = self == .purchase ? .autoupdatingCurrent : TimeZone(identifier: "Asia/Tokyo")!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d.%02d.%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }
}

enum CatalogOrder: String, Identifiable, CaseIterable {
    case original, purchaseNewest, purchaseOldest, updateNewest, updateOldest
    case releaseNewest, releaseOldest, titleAscending, titleDescending, code, unadded

    var id: String { rawValue }
    var title: String {
        switch self {
        case .original: return "默认顺序"
        case .purchaseNewest: return "购买日期 · 最新在前"
        case .purchaseOldest: return "购买日期 · 最旧在前"
        case .releaseNewest: return "发售日 · 最新在前"
        case .releaseOldest: return "发售日 · 最旧在前"
        case .updateNewest: return "更新日 · 最新在前"
        case .updateOldest: return "更新日 · 最旧在前"
        case .titleAscending: return "作品名 · 升序"
        case .titleDescending: return "作品名 · 降序"
        case .code: return "按作品编号"
        case .unadded: return "未入库优先"
        }
    }
    var field: CatalogDateField? {
        switch self {
        case .purchaseNewest, .purchaseOldest: return .purchase
        case .releaseNewest, .releaseOldest: return .release
        case .updateNewest, .updateOldest: return .update
        default: return nil
        }
    }
    var newestFirst: Bool {
        self == .purchaseNewest || self == .releaseNewest || self == .updateNewest
    }

    func ordered(_ items: [CatalogItem]) -> [CatalogItem] {
        guard self != .original else { return items }
        let dateField = field
        let newest = newestFirst
        return items.sorted { a, b in
            if let dateField {
                switch (dateField.value(a.purchase), dateField.value(b.purchase)) {
                case let (x?, y?) where x != y:
                    return newest ? x > y : x < y
                case (_?, nil): return true
                case (nil, _?): return false
                case (nil, nil): return false // Keep the order of undated sources.
                default: break
                }
            } else if self == .code {
                return (a.work.rjCode ?? "") > (b.work.rjCode ?? "")
            } else if self == .unadded {
                return !a.joined && b.joined
            }
            let order = a.work.title.localizedStandardCompare(b.work.title)
            if order == .orderedSame { return a.id < b.id }
            return self == .titleDescending ? order == .orderedDescending : order == .orderedAscending
        }
    }
}
