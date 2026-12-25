import Foundation
import CryptoKit
#if os(iOS)
import WebKit
import Combine
#endif

/// Sales are the ownership evidence. Product metadata on its own never creates a purchase.
struct DLsitePurchase: Codable, Identifiable, Hashable, Sendable {
    let rjCode: String
    let title: String
    let circle: String?
    let actors: [String]
    let coverURL: URL?
    let makerID: String?
    let workType: String?
    // Optional so build 47 snapshots remain readable, including while offline.
    var purchasedAt: Date?
    var releasedAt: Date?
    var updatedAt: Date?
    // Stored only in the current private account snapshot, never learned from a
    // title, cover, timestamp or a JSON import. The receipt remains the identity.
    var confirmedEditionGroup: UUID?
    var id: String { rjCode }

    var hasWorkDetails: Bool {
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        return !name.isEmpty && DLsiteFeed.code(name.precomposedStringWithCompatibilityMapping) != rjCode
    }
    var needsDetails: Bool { !hasWorkDetails || coverURL == nil }
    func shouldEnrich(only code: String?) -> Bool {
        if let code { return code == rjCode && needsDetails }
        return hasWorkDetails && needsDetails
    }

    init(rjCode: String, title: String, circle: String? = nil, actors: [String] = [],
         coverURL: URL? = nil, makerID: String? = nil, workType: String? = nil,
         purchasedAt: Date? = nil, releasedAt: Date? = nil, updatedAt: Date? = nil) {
        self.rjCode = rjCode
        self.title = title
        self.circle = circle
        self.actors = actors
        self.coverURL = coverURL
        self.makerID = makerID
        self.workType = workType
        self.purchasedAt = purchasedAt
        self.releasedAt = releasedAt
        self.updatedAt = updatedAt
    }
}

enum DLsiteFailure: LocalizedError {
    case expired, switched, partial, invalidFile, unavailable, tooLarge, storage, throttled
    var errorDescription: String? {
        switch self {
        case .expired: return "登录状态已失效或尚未完成验证。请重新登录。"
        case .switched: return "当前账号与上次同步的账号不同。若要切换，请先退出原账号。"
        case .partial: return "购买记录不完整或格式发生了变化。本机清单保持不变。"
        case .invalidFile: return "无法识别清单。请选择包含完整作品编号和标题的购买清单 JSON。"
        case .unavailable: return "暂时无法访问 DLsite。请检查网络后再试。"
        case .tooLarge: return "清单超过了可处理的大小。未更改原有资料。"
        case .storage: return "无法更新本机的购买记录。请检查设备可用空间。"
        case .throttled: return "DLsite 暂时限制了请求，请稍后再同步。"
        }
    }
}

enum DLsiteFeed {
    struct Snapshot: Codable, Sendable {
        let key: String
        let storeID: UUID?
        let updated: Date
        let purchases: [DLsitePurchase]
        let missingDetails: Int
    }

    /// Split the sales feed before publishing to the catalog, tag lists, NAS
    /// matcher and artwork cache. Do not synthesize a work from a bare ID.
    struct Directory {
        let editions: [DLsitePurchase]
        let pending: [DLsitePurchase]
        let workCount: Int

        init(_ rows: [DLsitePurchase]) {
            var confirmed = [DLsitePurchase](), unresolved = [DLsitePurchase]()
            var seen = Set<String>(), groups = Set<UUID>()
            var count = 0
            for row in rows where row.hasWorkDetails && seen.insert(row.rjCode).inserted {
                confirmed.append(row)
                if let group = row.confirmedEditionGroup, !groups.insert(group).inserted { continue }
                count += 1
            }
            for row in rows where seen.insert(row.rjCode).inserted {
                unresolved.append(row)
            }
            editions = confirmed
            pending = unresolved
            workCount = count
        }
    }

    enum Request: Equatable, Sendable {
        case authorize, count, sales, works([String])
        var url: URL {
            let path: String
            switch self {
            case .authorize: path = "/api/authorize"
            case .count: path = "/api/v4/content/count?last=0"
            case .sales: path = "/api/v4/content/sales?last=0"
            case .works: path = "/api/v4/content/works"
            }
            return URL(string: "https://play.dlsite.com" + path)!
        }
    }

    private struct Identity: Decodable {
        let customer_id: Identifier
        struct Identifier: Decodable {
            let value: String
            init(from decoder: Decoder) throws {
                let c = try decoder.singleValueContainer()
                if let n = try? c.decode(UInt64.self) { value = String(n) }
                else { value = try c.decode(String.self).trimmingCharacters(in: .whitespacesAndNewlines) }
            }
        }
    }
    private struct Count: Decodable { let user: Int; let page_limit: Int? }
    /// Match Manager's UTC convention for timestamps without an explicit zone.
    /// A broken optional field must not discard the rest of a purchase list.
    private struct Timestamp: Decodable {
        let value: Date?
        init(from decoder: Decoder) throws {
            let field = try decoder.singleValueContainer()
            value = (try? field.decode(String.self)).flatMap(Self.parse)
        }

        static func parse(_ raw: String) -> Date? {
            let input = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard (10...48).contains(input.utf8.count), input.utf8.allSatisfy({ $0 < 128 }) else { return nil }
            var text = input
            if text.count == 10 { text += "T00:00:00" }
            guard text.count >= 19 else { return nil }
            let sep = text.index(text.startIndex, offsetBy: 10)
            if text[sep] == " " { text.replaceSubrange(sep...sep, with:"T") }
            let suffix = text.dropFirst(19)
            if !suffix.contains("+") && !suffix.contains("-") && !text.hasSuffix("Z") {
                text += "Z"
            }
            guard !text.hasPrefix("0000-"),
                  let date = try? Date.ISO8601FormatStyle(includingFractionalSeconds: text.contains(".")).parse(text)
            else { return nil }
            return date
        }
    }
    private struct Sale: Decodable {
        let workno: String
        let sales_date: Timestamp?
    }
    private struct Batch: Decodable { let works: [Work] }
    private struct DisplayText: Decodable {
        let text: String?
        init(from decoder: Decoder) throws {
            let c = try decoder.singleValueContainer()
            if let raw = try? c.decode(String.self) { text = clean(raw); return }
            let dict = try c.decode([String: String?].self)
            text = (["ja_JP", "ja", "zh_CN", "zh_TW", "en_US"] + dict.keys.sorted())
                .lazy.compactMap { clean(dict[$0] ?? nil) }.first
        }
    }
    private struct Maker: Decodable { let id: String?; let name: DisplayText? }
    private struct Images: Decodable { let main: String?; let thumb: String? }
    private struct Tag: Decodable { let classification: String?; let name: String? }
    private struct Work: Decodable {
        let workno: String
        let name: DisplayText?
        let maker: Maker?
        let original_maker: Maker?
        let work_type: String?
        let images: Images?
        let tags: [Tag]?
        let release_date: Timestamp?
        let last_release_date: Timestamp?
    }
    private struct OfflineList: Decodable {
        let purchases: [Record]
        struct Record: Decodable {
            let rjCode: String
            let title: String
            let circle: String?
            let actors: [String]?
            let purchasedAt: Timestamp?
            let releasedAt: Timestamp?
            let updatedAt: Timestamp?
        }
    }
    static let byteLimit = 32 * 1024 * 1024

    private static func clean(_ text: String?) -> String? {
        guard let value = text?.trimmingCharacters(in: .whitespacesAndNewlines),
              !value.isEmpty, value.utf8.count <= 4096 else { return nil }
        return value
    }

    static func code(_ input: String) -> String? {
        let key = input.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard (8...14).contains(key.utf8.count),
              key.utf8.prefix(2).allSatisfy({ (65...90).contains($0) }),
              key.utf8.dropFirst(2).allSatisfy({ (48...57).contains($0) }) else { return nil }
        return key
    }

    /// No arbitrary image URLs from files, redirects or page metadata.
    static func cover(_ text: String?) -> URL? {
        guard let text = clean(text),
              let url = URL(string: text.hasPrefix("//") ? "https:" + text : text),
              url.scheme == "https", let host = url.host?.lowercased(),
              ["img.dlsite.jp", "img.dlsite.com", "img.dlsite.co.jp"].contains(host),
              url.port == nil, url.user == nil, url.password == nil,
              url.fragment == nil, (url.path.hasPrefix("/modpub/") || url.path.hasPrefix("/resize/images2/work/")),
              ["jpg", "jpeg", "png", "webp"].contains(url.pathExtension.lowercased()) else { return nil }
        var components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        components?.query = nil
        return components?.url
    }

    static func allowedLogin(_ url: URL?, mainFrame: Bool) -> Bool {
        guard let url, url.scheme == "https", url.port == nil, url.user == nil, url.password == nil,
              let host = url.host?.lowercased() else { return false }
        return ["www.dlsite.com", "play.dlsite.com", "login.dlsite.com"].contains(host)
            || (!mainFrame && host == "challenges.cloudflare.com")
    }

    private static func account(_ data: Data) throws -> String {
        guard let id = try? JSONDecoder().decode(Identity.self, from: data).customer_id.value,
              !id.isEmpty, id != "0", id.count <= 200 else { throw DLsiteFailure.expired }
        return "dlsite-" + SHA256.hash(data: Data(id.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func offline(_ data: Data) throws -> [DLsitePurchase] {
        guard data.count <= byteLimit else { throw DLsiteFailure.tooLarge }
        guard let list = try? JSONDecoder().decode(OfflineList.self, from: data),
              !list.purchases.isEmpty, list.purchases.count <= 100_000 else { throw DLsiteFailure.invalidFile }
        var seen = Set<String>()
        return try list.purchases.map { row in
            guard let id = code(row.rjCode), seen.insert(id).inserted, let title = clean(row.title),
                  (row.actors?.count ?? 0) <= 256 else { throw DLsiteFailure.invalidFile }
            var names = Set<String>()
            return DLsitePurchase(rjCode: id, title: title, circle: clean(row.circle),
                                  actors: (row.actors ?? []).compactMap(clean).filter { names.insert($0).inserted },
                                  purchasedAt: row.purchasedAt?.value, releasedAt: row.releasedAt?.value,
                                  updatedAt: row.updatedAt?.value)
        }
    }

    /// The public product endpoint may include several language editions.
    /// A public row can enrich one existing receipt, never create ownership.
    static func enriched(_ purchase:DLsitePurchase, from data:Data) throws -> DLsitePurchase {
        guard data.count <= 1_500_000 else { throw DLsiteFailure.tooLarge }
        let response = try JSONSerialization.jsonObject(with:data)
        guard let rows=response as? [[String:Any]], let row=rows.first(where:{
            ($0["workno"] as? String)?.uppercased() == purchase.rjCode
        }) else { return purchase }
        func text(_ k:String) -> String? { clean(row[k] as? String) }
        let main = (row["image_main"] as? [String:Any])?["url"] as? String ?? text("image_main")
        let creators = row["creaters"] as? [String:Any] ?? row["creators"] as? [String:Any]
        let voices = (creators?["voice_by"] ?? row["voice_by"]) as? [[String:Any]] ?? []
        var seen = Set<String>()
        let actors = voices.compactMap { clean($0["name"] as? String) }.filter { seen.insert($0).inserted }
        let title = purchase.hasWorkDetails ? purchase.title : text("work_name") ?? purchase.title
        var detail = DLsitePurchase(rjCode:purchase.rjCode,title:title,circle:purchase.circle ?? text("maker_name"),
            actors:purchase.actors.isEmpty ? actors : purchase.actors,
            coverURL:purchase.coverURL ?? cover(main) ?? cover(text("image_thumb")),
            makerID:purchase.makerID ?? text("maker_id"),workType:purchase.workType ?? text("work_type"),
            purchasedAt:purchase.purchasedAt,
            releasedAt:purchase.releasedAt ?? text("regist_date").flatMap(Timestamp.parse),
            updatedAt:purchase.updatedAt ?? text("update_date").flatMap(Timestamp.parse))
        detail.confirmedEditionGroup = purchase.confirmedEditionGroup
        return detail
    }

    static func synchronize(storeID: UUID, previous: Snapshot?,
                            fetch: (Request) async throws -> Data,
                            progress: (Int, Int) async -> Void) async throws -> Snapshot {
        let key = try account(await fetch(.authorize))
        if let previous, previous.key != key { throw DLsiteFailure.switched }
        let decoder = JSONDecoder()
        let count = try decoder.decode(Count.self, from: await fetch(.count))
        let sales = try decoder.decode([Sale].self, from: await fetch(.sales))
        guard count.user >= 0, sales.count >= count.user, sales.count <= 250_000,
              !sales.isEmpty || previous?.purchases.isEmpty != false else {
            throw DLsiteFailure.partial
        }
        var seen = Set<String>()
        var ids = [String]()
        var purchaseDates = [String: Date]()
        for sale in sales {
            guard let id = code(sale.workno) else { throw DLsiteFailure.partial }
            if seen.insert(id).inserted { ids.append(id) }
            // Deduplicate sales by edition, keeping the latest actual transaction.
            if let date = sale.sales_date?.value {
                purchaseDates[id] = max(date, purchaseDates[id] ?? date)
            }
        }
        // Missing details are not proof of lost ownership. Keep each sales row.
        let last = Dictionary((previous?.purchases ?? []).map { ($0.rjCode, $0) },
                              uniquingKeysWith: { first, _ in first })
        let limit = min(100, max(1, count.page_limit ?? 50))
        var purchases = [DLsitePurchase]()
        var missing = 0
        await progress(0, ids.count)
        for offset in stride(from: 0, to: ids.count, by: limit) {
            try Task.checkCancellation()
            let group = Array(ids[offset..<min(ids.count, offset + limit)])
            let batch = try decoder.decode(Batch.self, from: await fetch(.works(group)))
            let byID = Dictionary(batch.works.map { ($0.workno.uppercased(), $0) },
                                  uniquingKeysWith: { first, _ in first })
            for id in group {
                guard let work = byID[id], let title = work.name?.text, code(title.precomposedStringWithCompatibilityMapping) != id else {
                    missing += 1
                    var saved = last[id] ?? DLsitePurchase(rjCode: id, title: id)
                    saved.purchasedAt = purchaseDates[id] ?? saved.purchasedAt
                    saved.releasedAt = byID[id]?.release_date?.value ?? saved.releasedAt
                    saved.updatedAt = byID[id]?.last_release_date?.value ?? saved.updatedAt
                    purchases.append(saved)
                    continue
                }
                let maker = work.original_maker ?? work.maker
                var names = Set<String>()
                let actors = (work.tags ?? []).filter { $0.classification == "voice_by" }
                    .compactMap { clean($0.name) }.filter { names.insert($0).inserted }
                var record = DLsitePurchase(rjCode: id, title: title,
                    circle: maker?.name?.text ?? last[id]?.circle, actors: actors.isEmpty ? (last[id]?.actors ?? []) : actors,
                    coverURL: cover(work.images?.main) ?? cover(work.images?.thumb) ?? last[id]?.coverURL,
                    makerID: clean(maker?.id), workType: clean(work.work_type),
                    purchasedAt: purchaseDates[id] ?? last[id]?.purchasedAt,
                    releasedAt: work.release_date?.value ?? last[id]?.releasedAt,
                    updatedAt: work.last_release_date?.value ?? last[id]?.updatedAt)
                record.confirmedEditionGroup = last[id]?.confirmedEditionGroup
                purchases.append(record)
            }
            await progress(purchases.count, ids.count)
        }
        try Task.checkCancellation()
        guard try account(await fetch(.authorize)) == key else { throw DLsiteFailure.switched }
        return Snapshot(key: key, storeID: storeID, updated: Date(), purchases: purchases, missingDetails: missing)
    }
}


extension DLsiteFeed.Snapshot {
    // Always operate on a fresh copy and commit atomically. Linking an already
    // grouped target would implicitly merge several unrelated editions.
    func changingEdition(_ code: String, linking other: String?) -> Self? {
        var rows = purchases
        guard let index = rows.firstIndex(where: { $0.rjCode == code && $0.hasWorkDetails }) else { return nil }
        let existing = rows[index].confirmedEditionGroup
        if let other {
            guard code != other,
                  let target = rows.firstIndex(where: { $0.rjCode == other && $0.hasWorkDetails }),
                  rows[target].confirmedEditionGroup == nil else { return nil }
            let group = existing ?? UUID()
            rows[index].confirmedEditionGroup = group
            rows[target].confirmedEditionGroup = group
        } else {
            guard let existing else { return nil }
            rows[index].confirmedEditionGroup = nil
            let rest = rows.indices.filter { rows[$0].confirmedEditionGroup == existing }
            if rest.count == 1 { rows[rest[0]].confirmedEditionGroup = nil }
        }
        return Self(key: key, storeID: storeID, updated: updated, purchases: rows, missingDetails: missingDetails)
    }
}

#if os(iOS)
/// This session only talks to the four Play endpoints. Do not use a shared URL cache
/// or shared login jar, and never forward a request to a redirection target.
private final class DLsiteTransport: NSObject, URLSessionTaskDelegate, Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    @MainActor
    static func session(for id: UUID) async -> URLSession {
        let store = WKWebsiteDataStore(forIdentifier: id)
        let cookies = await store.httpCookieStore.allCookies()
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.urlCredentialStorage = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 35
        config.timeoutIntervalForResource = 90
        for cookie in cookies where [".dlsite.com", "play.dlsite.com", ".play.dlsite.com"].contains(cookie.domain.lowercased()) {
            config.httpCookieStorage?.setCookie(cookie)
        }
        return URLSession(configuration: config, delegate: DLsiteTransport(), delegateQueue: nil)
    }

    static func fetch(_ endpoint: DLsiteFeed.Request, session: URLSession) async throws -> Data {
        try Task.checkCancellation()
        var request = URLRequest(url: endpoint.url)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if case .works(let ids) = endpoint {
            request.httpMethod = "POST"
            request.httpBody = try JSONEncoder().encode(["worknos": ids])
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, response.url == endpoint.url else { throw DLsiteFailure.unavailable }
        switch http.statusCode {
        case 200: break
        case 300..<400, 401, 403: throw DLsiteFailure.expired
        case 429: throw DLsiteFailure.throttled
        default: throw DLsiteFailure.unavailable
        }
        guard data.count <= DLsiteFeed.byteLimit else { throw DLsiteFailure.tooLarge }
        guard response.mimeType?.lowercased() != "text/html" else { throw DLsiteFailure.expired }
        return data
    }
}

@MainActor
final class DLsiteAccount: ObservableObject {
    static let shared = DLsiteAccount()

    @Published private(set) var purchases: [DLsitePurchase] = []
    private(set) var pending: [DLsitePurchase] = []
    private(set) var workCount = 0

    private func publish(_ rows: [DLsitePurchase]) {
        let directory = DLsiteFeed.Directory(rows)
        pending = directory.pending
        workCount = directory.workCount
        purchases = directory.editions
    }
    @Published private(set) var busy = false
    @Published private(set) var paused = false
    private var pendingRequest: CheckedContinuation<Void, Never>?
    @Published private(set) var progress: (done: Int, total: Int)?
    @Published private(set) var message: String?
    @Published private(set) var mustLogin = false
    @Published private(set) var snapshot: DLsiteFeed.Snapshot?
    var accountKey: String? { snapshot?.key }
    var isConnected: Bool { snapshot?.storeID != nil && !mustLogin }
    var hasOfflineList: Bool { snapshot != nil && snapshot?.storeID == nil }

    private var operation: Task<Void, Never>?
    private var ticket: UUID?
    private let file: URL
    private let pendingKey = "simo.dlsite.pendingStore.v1"
    private let expiredKey = "simo.dlsite.expiredStore.v1"

    private init() {
        // Keep private session metadata outside both Documents and Application Support.
        // Neither iOS File Sharing nor the app's media backup should include this account.
        file = URL.libraryDirectory.appending(path: "SimoDLsitePrivate", directoryHint: .isDirectory)
            .appending(path: "purchases-v1.json")
        if FileManager.default.fileExists(atPath: file.path) {
            do {
                let saved = try JSONDecoder().decode(DLsiteFeed.Snapshot.self, from: Data(contentsOf: file))
                snapshot = saved
                publish(saved.purchases)
                if let id = saved.storeID {
                    mustLogin = UserDefaults.standard.string(forKey: expiredKey) == id.uuidString
                }
            } catch {
                message = "上次的购买清单暂时无法读取。请解锁设备后重新打开，或重新导入。"
            }
        }
        if let raw = UserDefaults.standard.string(forKey: pendingKey), let id = UUID(uuidString: raw) {
            if id != snapshot?.storeID { Self.clearBrowser(id) }
            UserDefaults.standard.removeObject(forKey: pendingKey)
        }
    }

    private static func clearBrowser(_ id: UUID) {
        Task {
            // Only profiles created for this feature may be cleared.
            let dataStore = WKWebsiteDataStore(forIdentifier: id)
            await dataStore.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast)
            try? await WKWebsiteDataStore.remove(forIdentifier: id)
        }
    }

    func startLogin() -> UUID {
        let id = UUID()
        UserDefaults.standard.set(id.uuidString, forKey: pendingKey)
        return id
    }

    func abandonLogin(_ id: UUID) {
        if UserDefaults.standard.string(forKey: pendingKey) == id.uuidString {
            UserDefaults.standard.removeObject(forKey: pendingKey)
        }
        if id != snapshot?.storeID { Self.clearBrowser(id) }
    }

    private func commit(_ next: DLsiteFeed.Snapshot, keepLoginState: Bool = false) throws {
        do {
            var directory = file.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var flags = URLResourceValues()
            flags.isExcludedFromBackup = true
            try directory.setResourceValues(flags)
            let data = try JSONEncoder().encode(next)
            guard data.count <= DLsiteFeed.byteLimit else { throw DLsiteFailure.tooLarge }
            try data.write(to: file, options: [.atomic, .completeFileProtection])
        } catch let error as DLsiteFailure { throw error }
        catch { throw DLsiteFailure.storage }
        let old = snapshot?.storeID
        snapshot = next
        publish(next.purchases)
        if !keepLoginState {
            mustLogin = false
            UserDefaults.standard.removeObject(forKey: expiredKey)
        }
        message = nil
        if let old, old != next.storeID { Self.clearBrowser(old) }
    }

    func changeEdition(_ code: String, linking target: String?, in account: String) throws {
        guard !busy, let current = snapshot, current.key == account,
              let next = current.changingEdition(code, linking: target) else {
            throw DLsiteEditionError.stale
        }
        try commit(next, keepLoginState: true)
    }

    enum DLsiteEditionError: LocalizedError {
        case stale
        var errorDescription: String? { "清单已更新或正在同步。请返回清单，重新选择作品。" }
    }

    func importList(_ records: [DLsitePurchase]) {
        guard !busy, !records.isEmpty, snapshot?.storeID == nil else { return }
        do {
            try commit(.init(key: "offline-" + UUID().uuidString, storeID: nil, updated: Date(),
                             purchases: records, missingDetails: 0))
        } catch { message = error.localizedDescription }
    }

    func sync(loginID: UUID? = nil) {
        guard !busy, !hasOfflineList, let id = loginID ?? snapshot?.storeID else { return }
        let previous = snapshot
        let token = UUID()
        ticket = token
        busy = true
        progress = nil
        message = nil
        operation = Task {
            defer {
                if let loginID { abandonLogin(loginID) }
                if ticket == token {
                    resume()
                    operation = nil
                    busy = false
                    progress = nil
                    ticket = nil
                }
            }
            let session = await DLsiteTransport.session(for: id)
            defer { session.invalidateAndCancel() }
            do {
                let next = try await DLsiteFeed.synchronize(storeID: id, previous: previous,
                    fetch: { endpoint in
                        try await self.waitForResume(token)
                        return try await DLsiteTransport.fetch(endpoint, session: session)
                    },
                    progress: { done, total in
                        await MainActor.run {
                            if self.ticket == token { self.progress = (done, total) }
                        }
                    })
                try Task.checkCancellation()
                guard ticket == token else { return }
                try commit(next)
            } catch {
                guard ticket == token, !Task.isCancelled else { return }
                if let reason = error as? DLsiteFailure {
                    if case .expired = reason, loginID == nil {
                        mustLogin = true
                        UserDefaults.standard.set(id.uuidString, forKey: expiredKey)
                    }
                    message = reason.localizedDescription
                } else {
                    message = (error is DecodingError ? DLsiteFailure.partial : DLsiteFailure.unavailable).localizedDescription
                }
            }
        }
    }

    private func waitForResume(_ token: UUID) async throws {
        while paused, ticket == token, !Task.isCancelled {
            await withCheckedContinuation { pendingRequest = $0 }
        }
        guard ticket == token, !Task.isCancelled else { throw CancellationError() }
    }

    @Published private(set) var enriching = false

    func fillMissingDetails(only code:String? = nil) {
        guard !busy, isConnected, let base = snapshot else { return }
        let positions = base.purchases.indices.filter {
            base.purchases[$0].shouldEnrich(only: code)
        }
        guard !positions.isEmpty else { return }
        let token=UUID()
        ticket=token
        busy=true
        enriching=true
        progress=(0,positions.count)
        message=nil
        operation=Task {
            defer {
                if ticket == token {
                    resume(); operation=nil; busy=false; enriching=false; progress=nil; ticket=nil
                }
            }
            let config=URLSessionConfiguration.ephemeral
            config.httpCookieStorage=nil
            config.httpShouldSetCookies=false
            config.urlCredentialStorage=nil
            config.urlCache=nil
            config.timeoutIntervalForRequest=15
            let session=URLSession(configuration:config,delegate:DLsiteTransport(),delegateQueue:nil)
            defer { session.invalidateAndCancel() }
            var records=base.purchases
            var changed=0
            var failed=0
            var stopped=false
            var consecutiveFailures=0
            @MainActor func saveProgress() throws {
                guard ticket == token, accountKey == base.key, !Task.isCancelled else { throw CancellationError() }
                try commit(.init(key:base.key,storeID:base.storeID,updated:base.updated,purchases:records,
                                 missingDetails:records.filter { !$0.hasWorkDetails }.count))
            }
            do {
                for (offset,index) in positions.enumerated() {
                    try await waitForResume(token)
                    let item=records[index]
                    guard DLsiteFeed.code(item.rjCode) == item.rjCode,
                          let url=URL(string:"https://www.dlsite.com/home/api/=/product.json?workno="+item.rjCode)
                    else { continue }
                    do {
                        let (bytes,reply)=try await session.bytes(from:url)
                        guard let http=reply as? HTTPURLResponse else { throw DLsiteFailure.unavailable }
                        if [403,429].contains(http.statusCode) { stopped=true;break }
                        guard http.statusCode == 200, reply.expectedContentLength <= 1_500_000 else { throw DLsiteFailure.unavailable }
                        var data=Data()
                        for try await b in bytes {
                            guard data.count < 1_500_000 else { throw DLsiteFailure.tooLarge }
                            data.append(b)
                        }
                        let detail=try DLsiteFeed.enriched(item,from:data)
                        if detail.hasWorkDetails && detail != item { records[index]=detail; changed+=1 }
                        consecutiveFailures=0
                    } catch {
                        try Task.checkCancellation()
                        consecutiveFailures+=1;failed+=1
                        if consecutiveFailures>=3 { stopped=true;break }
                    }
                    guard ticket==token else { return }
                    progress=(offset+1,positions.count)
                    if changed>0 && (offset+1).isMultiple(of:10) { try saveProgress() }
                    if offset+1<positions.count { try await Task.sleep(for:.milliseconds(450)) }
                }
                try await waitForResume(token)
                if changed>0 { try saveProgress() }
                if let code, !stopped, failed == 0, records.contains(where: { $0.rjCode == code && !$0.hasWorkDetails }) {
                    message="官网未返回有效作品资料，已保留该编号。"
                    return
                }
                message="补充了 \(changed) 部作品的资料。" + (stopped ? "官网暂时无法继续查询，请稍后再试。" :
                    (failed>0 ? "有 \(failed) 次查询未成功。" : "没有返回的字段保留原值。"))
            } catch {
                if ticket == token && !Task.isCancelled { message = "未能保存补充资料，保留上一次已保存的清单。" }
            }
        }
    }

    func togglePause() {
        guard busy else { return }
        if paused { resume() } else { paused = true }
    }

    private func resume() {
        paused = false
        pendingRequest?.resume()
        pendingRequest = nil
    }

    func cancel() {
        guard busy else { return }
        enriching=false
        ticket = nil
        operation?.cancel()
        resume()
        operation = nil
        busy = false
        progress = nil
        message = "操作已取消，保留上次保存的清单。"
    }

    func disconnect() {
        cancel()
        do {
            if FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
        } catch {
            message = "未能清除本机记录，请解锁设备后重试。"
            return
        }
        let old = snapshot?.storeID
        CatalogCoverLoader.shared.clear()
        snapshot = nil
        publish([])
        mustLogin = false
        UserDefaults.standard.removeObject(forKey: expiredKey)
        message = nil
        if let old { Self.clearBrowser(old) }
    }
}
#endif
