import Foundation

/// Transaction and product dates belong to the currently linked catalog.
/// Keep them out of the media database and out of the personal library.
enum MediaWorkOrder: String, CaseIterable {
    case recentlyPlayed, addedRecently, title, custom
    case purchaseNewest, purchaseOldest, updateNewest, updateOldest, releaseNewest, releaseOldest

    static func choices(for library: MediaLibraryKind) -> [Self] {
        library == .collection ? allCases : allCases.filter { $0.catalogDate == nil }
    }

    private var catalogDate: CatalogOrder? {
        switch self {
        case .purchaseNewest: return .purchaseNewest
        case .purchaseOldest: return .purchaseOldest
        case .updateNewest: return .updateNewest
        case .updateOldest: return .updateOldest
        case .releaseNewest: return .releaseNewest
        case .releaseOldest: return .releaseOldest
        default: return nil
        }
    }

    var databaseOrder: WorkSortOrder {
        switch self {
        case .recentlyPlayed: return .recentlyPlayed
        case .title: return .title
        case .custom: return .custom
        default: return .addedRecently
        }
    }

    var displayName: String { catalogDate?.title ?? databaseOrder.displayName }

    /// Sort after filtering. Resolve once per work through the same membership
    /// as the catalog, including manual links and distinct language editions.
    func applyingDates(to works: [WorkRecord], catalog: CatalogSnapshot) -> [WorkRecord] {
        guard let order = catalogDate, let field = order.field, works.count > 1 else { return works }
        let dated = works.map { work -> (work: WorkRecord, date: Date?) in
            let sale = catalog.workKeys[work.id].flatMap { catalog.byKey[$0]?.purchase }
            return (work, field.value(sale))
        }
        return dated.sorted { a, b in
            switch (a.date, b.date) {
            case let (x?, y?) where x != y: return order.newestFirst ? x > y : x < y
            case (_?, nil): return true
            case (nil, _?): return false
            case (nil, nil):
                // Preserve a consistent fallback after sign-out and resync.
                if a.work.createdAt != b.work.createdAt { return a.work.createdAt > b.work.createdAt }
                return a.work.id > b.work.id
            default:
                let lhs = catalog.byWork[a.work.id]?.title ?? a.work.title
                let rhs = catalog.byWork[b.work.id]?.title ?? b.work.title
                let comparison = lhs.localizedStandardCompare(rhs)
                return comparison == .orderedSame ? a.work.id < b.work.id : comparison == .orderedAscending
            }
        }.map { $0.work }
    }
}

/// Each library has its own selected sort and full custom order. IDs are stored
/// as decimal strings so UserDefaults never rounds an Int64 through a Double.
final class WorkOrderPreferences {
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    static func sortKey(_ library: MediaLibraryKind) -> String { "library.workSort.\(library.rawValue)" }
    static func customKey(_ library: MediaLibraryKind) -> String { "library.customWorkOrder.\(library.rawValue)" }

    func selectedSort(for library: MediaLibraryKind) -> MediaWorkOrder {
        guard let raw = defaults.string(forKey: Self.sortKey(library)) else { return .addedRecently }
        if raw == "rjCode" { return .custom }
        guard let sort = MediaWorkOrder(rawValue: raw), MediaWorkOrder.choices(for: library).contains(sort)
        else { return .addedRecently }
        return sort
    }

    func setSelectedSort(_ sort: MediaWorkOrder, for library: MediaLibraryKind) {
        guard MediaWorkOrder.choices(for: library).contains(sort) else { return }
        defaults.set(sort.rawValue, forKey: Self.sortKey(library))
    }

    func hasCustomOrder(for library: MediaLibraryKind) -> Bool {
        defaults.object(forKey: Self.customKey(library)) != nil
    }

    private func savedIDs(for library: MediaLibraryKind) -> [Int64] {
        (defaults.stringArray(forKey: Self.customKey(library)) ?? []).compactMap(Int64.init)
    }

    private func unique(_ ids: [Int64]) -> [Int64] {
        var seen = Set<Int64>()
        return ids.filter { $0 > 0 && seen.insert($0).inserted }
    }

    /// Pass the complete library, never a search/creator/tag subset. On first
    /// use its order becomes the seed. Later additions append at the end in the
    /// supplied stable order, and removed IDs disappear without reordering survivors.
    func resolvedOrder(allIDs: [Int64], for library: MediaLibraryKind) -> [Int64] {
        let complete = unique(allIDs)
        let available = Set(complete)
        let existing = unique(savedIDs(for: library)).filter { available.contains($0) }
        let known = Set(existing)
        return existing + complete.filter { !known.contains($0) }
    }

    @discardableResult
    func reconcile(allIDs: [Int64], for library: MediaLibraryKind) -> [Int64] {
        let order = resolvedOrder(allIDs: allIDs, for: library)
        let encoded = order.map(String.init)
        if defaults.stringArray(forKey: Self.customKey(library)) != encoded {
            defaults.set(encoded, forKey: Self.customKey(library))
        }
        return order
    }

    /// Replaces only the original slots occupied by the visible subset. An old
    /// drag snapshot, duplicate/foreign ID or incomplete permutation is rejected.
    /// No write occurs until every check succeeds.
    @discardableResult
    func reordered(_ orderedIDs: [Int64], visibleIDs: [Int64], allIDs: [Int64],
                   for library: MediaLibraryKind) -> [Int64]? {
        guard selectedSort(for: library) == .custom,
              !visibleIDs.isEmpty, unique(visibleIDs) == visibleIDs,
              unique(orderedIDs) == orderedIDs, Set(orderedIDs) == Set(visibleIDs),
              unique(allIDs) == allIDs else { return nil }
        let subset = Set(visibleIDs)
        guard savedIDs(for: library) == allIDs,
              subset.isSubset(of: Set(allIDs)), allIDs.filter({ subset.contains($0) }) == visibleIDs else { return nil }
        var replacements = orderedIDs.makeIterator()
        let result = allIDs.map { subset.contains($0) ? replacements.next()! : $0 }
        guard result != allIDs else { return nil }
        defaults.set(result.map(String.init), forKey: Self.customKey(library))
        return result
    }
}
