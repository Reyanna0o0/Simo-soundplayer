import SwiftUI
import ImageIO
import CryptoKit

enum DLsiteCoverMode: String, CaseIterable {
    case never, visible, cached
    static let key="dlsite.artwork.mode.v1"
    static let limitKey="dlsite.artwork.limitMB.v1"
    var title: String {
        switch self {
        case .never: return "不加载"
        case .visible: return "浏览时加载"
        case .cached: return "加载并缓存"
        }
    }
    static var selected: Self {
        Self(rawValue:UserDefaults.standard.string(forKey:key) ?? "") ?? .visible
    }
    static let limitsMB = [50, 100, 250, 500, 1024, 2048, 3072, 5120]
    static func label(forMB mb: Int) -> String {
        mb >= 1024 ? "\(mb / 1024) GB" : "\(mb) MB"
    }
    static var maximumBytes:Int {
        let mb = UserDefaults.standard.integer(forKey:limitKey)
        return (limitsMB.contains(mb) ? mb : 100)*1_048_576
    }
}

private actor DLsiteImageFiles {
    private let root=URL.cachesDirectory.appending(path:"SimoDLsiteArtwork-v1",directoryHint:.isDirectory)
    private let fm=FileManager.default
    private var generation=0
    // A directory walk on every image made a large prefetch quadratic. Keep
    // the working set inside this actor; rescan on entry to settings, not per
    // write. Caches may be reclaimed by iOS between accesses.
    private struct Entry: Equatable {
        let url: URL
        let size: Int
        let accessed: Date
    }
    // Directory listings and appending(path:) can produce different base URLs
    // for the same file. All keys are generated within this one flat directory.
    private var index: [String: Entry] = [:]
    private var total = 0
    private var loaded = false
    private var evictionOrder: [Entry] = []

    private func record(_ entry: Entry) {
        total += entry.size - (index.updateValue(entry, forKey: entry.url.lastPathComponent)?.size ?? 0)
    }

    private func forget(_ url: URL) {
        total -= index.removeValue(forKey: url.lastPathComponent)?.size ?? 0
    }

    private func scan() {
        let keys: Set<URLResourceKey> = [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey, .isSymbolicLinkKey]
        if !fm.fileExists(atPath: root.path) {
            index.removeAll(); evictionOrder.removeAll(); total = 0; loaded = true
            return
        }
        guard let files = try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: Array(keys),
                                                     options: [.skipsHiddenFiles]) else { return }
        index.removeAll(keepingCapacity: true)
        total = 0
        evictionOrder.removeAll()
        for url in files where url.pathExtension == "jpg" {
            guard let values = try? url.resourceValues(forKeys: keys), values.isRegularFile == true,
                  values.isSymbolicLink != true, let size = values.fileSize else { continue }
            record(Entry(url: url, size: size, accessed: values.contentModificationDate ?? .distantPast))
        }
        loaded = true
    }

    func trim(rescan: Bool = false) -> Int {
        if !loaded || rescan { scan() }
        let limit = DLsiteCoverMode.maximumBytes
        // Rebuild at most once per pass. A touched item no longer matches its
        // stale entry and is considered on the next ordering pass.
        var reordered = false
        while total > limit {
            if evictionOrder.isEmpty {
                if reordered { break }
                evictionOrder = index.values.sorted { $0.accessed > $1.accessed }
                reordered = true
            }
            guard let entry = evictionOrder.popLast() else { break }
            guard index[entry.url.lastPathComponent] == entry else { continue }
            do { try fm.removeItem(at: entry.url) }
            catch { if fm.fileExists(atPath: entry.url.path) { continue } }
            forget(entry.url)
        }
        return total
    }
    func read(_ key:String, token:Int) -> Data? {
        guard token == generation else { return nil }
        let url = root.appending(path: key + ".jpg")
        guard let data = try? Data(contentsOf: url), data.count <= 8 * 1024 * 1024 else {
            if loaded && !fm.fileExists(atPath: url.path) { forget(url) }
            return nil
        }
        let now = Date()
        try? fm.setAttributes([.modificationDate:now], ofItemAtPath:url.path)
        if loaded { record(Entry(url: url, size: data.count, accessed: now)) }
        return data
    }
    func store(_ data:Data, key:String, token:Int) throws {
        guard token == generation, DLsiteCoverMode.selected == .cached,
              !UserDefaults.standard.bool(forKey:CoverPrivacy.settingKey) else { return }
        try fm.createDirectory(at:root, withIntermediateDirectories:true)
        if !loaded { scan() }
        let url = root.appending(path:key+".jpg")
        try data.write(to:url, options:[.atomic,.completeFileProtection])
        record(Entry(url: url, size: data.count, accessed: Date()))
        _ = trim()
    }
    func purge(_ token:Int) throws {
        guard token>=generation else {return}
        generation=token
        if fm.fileExists(atPath:root.path) { try fm.removeItem(at:root) }
        index.removeAll(); evictionOrder.removeAll(); total = 0; loaded = true
    }
}

private final class ArtworkRedirectPolicy: NSObject, URLSessionTaskDelegate, Sendable {
    func urlSession(_ session:URLSession,task:URLSessionTask,willPerformHTTPRedirection response:HTTPURLResponse,
                    newRequest request:URLRequest,completionHandler:@escaping @Sendable (URLRequest?) -> Void) {
        guard let url=request.url, DLsiteFeed.cover(url.absoluteString) == url else {completionHandler(nil);return}
        completionHandler(URLRequest(url:url))
    }
}

/// Catalog and library use the same public, cookie-free image requests.
/// Cache keys include the account identity, never a title or a readable product number.
@MainActor
final class CatalogCoverLoader: ObservableObject {
    static let shared=CatalogCoverLoader()
    private let files=DLsiteImageFiles()
    private let memory=NSCache<NSString,UIImage>()
    private var jobs:[String:Task<UIImage?,Never>]=[:]
    private var batch:Task<Void,Never>?
    private var generation=0
    private let session:URLSession
    @Published private(set) var usage=0
    @Published private(set) var progress:String?
    @Published private(set) var note:String?
    init() {
        let config=URLSessionConfiguration.ephemeral
        config.httpCookieStorage=nil
        config.httpShouldSetCookies=false
        config.urlCredentialStorage=nil
        config.urlCache=nil
        config.timeoutIntervalForRequest=15
        config.timeoutIntervalForResource=30
        config.httpMaximumConnectionsPerHost=4
        session=URLSession(configuration:config,delegate:ArtworkRedirectPolicy(),delegateQueue:nil)
        memory.totalCostLimit=20*1024*1024
        memory.countLimit=64
    }
    func refreshUsage(rescan: Bool = true) async { usage = await files.trim(rescan: rescan) }

    func stop() {
        batch?.cancel();batch=nil;progress=nil
        for t in jobs.values { t.cancel() }
        jobs.removeAll()
        memory.removeAllObjects()
    }
    func clear() {
        stop()
        generation+=1
        let token=generation
        Task {
            do {
                try await files.purge(token)
                if token==generation { note="已清除 DLsite 封面缓存。" }
            } catch { note="部分封面缓存暂时无法清除，请稍后重试。" }
            await refreshUsage()
        }
    }
    static func activeAccount() -> String? {
        let account=DLsiteAccount.shared
        return account.hasOfflineList || account.snapshot == nil ? nil : account.accountKey
    }
    private static var privateMode: Bool { UserDefaults.standard.bool(forKey:CoverPrivacy.settingKey) }
    func thumbnail(_ url: URL) async -> UIImage? {
        let mode=DLsiteCoverMode.selected
        guard mode != .never, !Self.privateMode, let account=Self.activeAccount(),
              DLsiteFeed.cover(url.absoluteString)==url, !Task.isCancelled else {return nil}
        let token=generation
        let key=SHA256.hash(data:Data((account+"|"+url.absoluteString).utf8)).map{String(format:"%02x",$0)}.joined()
        let jobKey=mode.rawValue+"-"+key
        if let image=memory.object(forKey:jobKey as NSString){return image}
        if let other = jobs[jobKey] {
            let image = await other.value
            guard !Task.isCancelled, !other.isCancelled, token == generation, Self.activeAccount() == account,
                  DLsiteCoverMode.selected == mode, !Self.privateMode else { return nil }
            return image
        }
        let service=files,http=session
        let task=Task<UIImage?,Never> {
            if mode == .cached, let data=await service.read(key,token:token),
               !Task.isCancelled,
               let image = await Task.detached(priority: .utility, operation: { Self.decode(data) }).value { return image }
            guard !Task.isCancelled,Self.activeAccount()==account,DLsiteCoverMode.selected==mode,!Self.privateMode else { return nil }
            let download=Task.detached(priority:.utility) { () -> UIImage? in
                do {
                    var request=URLRequest(url:url)
                    request.setValue("image/jpeg, image/png, image/webp, image/*", forHTTPHeaderField:"Accept")
                    let (bytes,response)=try await http.bytes(for:request)
                    let limit=8*1024*1024
                    guard let httpResponse=response as? HTTPURLResponse,httpResponse.statusCode==200,
                          response.expectedContentLength<=limit,response.mimeType?.hasPrefix("image/")==true,
                          let final=response.url,DLsiteFeed.cover(final.absoluteString)==final else {return nil}
                    var data=Data()
                    data.reserveCapacity(max(0,Int(response.expectedContentLength)))
                    for try await byte in bytes {
                        if data.count>=limit {return nil}
                        if data.count & 0x3fff == 0 {try Task.checkCancellation()}
                        data.append(byte)
                    }
                    try Task.checkCancellation()
                    guard let image=Self.decode(data) else {return nil}
                    if mode == .cached,let jpg=image.jpegData(compressionQuality:0.84),!Task.isCancelled {
                        try? await service.store(jpg,key:key,token:token)
                    }
                    return image
                } catch {return nil}
            }
            return await withTaskCancellationHandler(operation:{await download.value},onCancel:{download.cancel()})
        }
        jobs[jobKey]=task
        let image=await task.value
        if jobs[jobKey]==task { jobs[jobKey]=nil }
        guard token==generation,!task.isCancelled,mode==DLsiteCoverMode.selected,!Self.privateMode,
              Self.activeAccount()==account else { return nil }
        if let image {memory.setObject(image,forKey:jobKey as NSString,cost:Int(image.size.width*image.size.height)*4)}
        return image
    }
    func prefetch(_ purchases:[DLsitePurchase]) {
        guard batch==nil,DLsiteCoverMode.selected == .cached,!Self.privateMode,let key=Self.activeAccount() else {return}
        let urls=Array(Set(purchases.compactMap(\.coverURL)))
        guard !urls.isEmpty else {return}
        note=nil
        progress="准备缓存 \(urls.count) 张封面…"
        batch=Task {
            var completed=0,unavailable=0
            for (index,url) in urls.enumerated() {
                if Task.isCancelled {return}
                guard Self.activeAccount()==key,DLsiteCoverMode.selected == .cached,!Self.privateMode else {break}
                progress="正在加载封面 \(index+1) / \(urls.count)"
                if await thumbnail(url) != nil {completed+=1;unavailable=0} else {unavailable+=1}
                if unavailable>=3 {break}
                if (index+1).isMultiple(of:10) { await refreshUsage(rescan: false) }
            }
            guard !Task.isCancelled else {return}
            await refreshUsage()
            if !Task.isCancelled {
                note="已加载 \(completed) / \(urls.count) 张封面，磁盘保留量受缓存上限和可用空间限制。"
                progress=nil;batch=nil
            }
        }
    }
    nonisolated static func decode(_ bytes:Data) -> UIImage? {
        let options=[kCGImageSourceCreateThumbnailFromImageAlways:true,kCGImageSourceCreateThumbnailWithTransform:true,
                     kCGImageSourceThumbnailMaxPixelSize:720] as CFDictionary
        guard let source=CGImageSourceCreateWithData(bytes as CFData,nil),
              let output=CGImageSourceCreateThumbnailAtIndex(source,0,options) else { return nil }
        return UIImage(cgImage:output)
    }
}

struct CatalogCover:View {
    let item:CatalogItem
    var showNAS=false
    var body:some View {
        CoverImageView(path:item.work.resolvedCoverPath, officialURL:item.work.dlsiteCoverURL,
            nasFallback:showNAS ? item.folders.first(where:{$0.coverPath != nil}) : nil)
    }
}
