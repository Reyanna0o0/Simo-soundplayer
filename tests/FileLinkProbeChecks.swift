import Foundation
import FileProvider
import HibikiCore

// Production probe receives this resolver by default; external tests inject
// granted/denied/provider results explicitly without relying on host grants.
enum FolderImporter {
    static func resolve(bookmark: Data) throws -> (url: URL, needsStop: Bool) {
        throw CocoaError(.fileReadNoPermission)
    }
}

@main
struct FileLinkProbeChecks {
    static func main() throws {
        let fm = FileManager.default
        let root = fm.temporaryDirectory.appendingPathComponent("simo-file-links-" + UUID().uuidString)
        try fm.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: root) }
        let work = root.appendingPathComponent("work")
        try fm.createDirectory(at: work, withIntermediateDirectories: true)
        for name in ["present.wav", "notes.txt", "selected.wav"] { try Data([1, 2, 3]).write(to: work.appendingPathComponent(name)) }
        let source = WorkAttachmentSource(sourceRootPath: root.path, bookmark: nil, workRelativePath: "work")
        var count = 0
        func expect<T: Equatable>(_ value: T, _ expected: T, _ name: String) {
            guard value == expected else { fatalError("\(name): got \(value), expected \(expected)") }
            count += 1
        }
        func snapshot(_ refs: [WorkFileLinkProbe.Reference], source selectedSource: WorkAttachmentSource? = nil,
                      appHome: String? = nil) -> WorkFileLinkProbe.Snapshot {
            .init(assetsRoot: work.path, appHome: appHome ?? root.path,
                  source: selectedSource ?? source, references: refs)
        }
        let mixed = snapshot([.source(relative: "present.wav"), .source(relative: "missing.wav"),
                              .attachment(relative: "notes.txt"), .attachment(relative: "missing.pdf")])
        expect(WorkFileLinkProbe.inspectEach(mixed), [.available, .missing, .available, .missing], "部分失联逐项标记")
        expect(WorkFileLinkProbe.inspect(mixed), .missing, "作品提示来自任一缺失文件")
        try fm.removeItem(at: work.appendingPathComponent("present.wav"))
        expect(WorkFileLinkProbe.inspectEach(mixed), [.missing, .missing, .available, .missing], "删除一个文件不影响其他项")
        try Data([1]).write(to: work.appendingPathComponent("present.wav"))
        expect(WorkFileLinkProbe.inspectEach(mixed)[0], .available, "恢复文件后消除对应提示")
        expect(WorkFileLinkProbe.inspectEach(snapshot([.owned("present.wav"), .owned("gone.wav")])), [.available, .missing], "App内文件逐项检查")
        expect(WorkFileLinkProbe.inspectEach(snapshot([.owned("../escape.wav")])), [.unknown], "无效路径不越界探测")
        let denied = snapshot([.source(relative: "absent.wav")], appHome: root.appendingPathComponent("other").path)
        expect(WorkFileLinkProbe.inspectEach(denied, startAccessing: { _ in false }), [.unknown], "无授权不误判删除")
        try Data().write(to: work.appendingPathComponent(".cloud.wav.icloud"))
        expect(WorkFileLinkProbe.inspectEach(snapshot([.source(relative: "cloud.wav")])), [.unknown], "云占位不当作文件被删除")
        let linked = MediaFileLink(mediaID: .track(1), workID: 1, filePath: "/old/missing.wav", bookmark: Data([1]))
        let chosen = snapshot([.linked(linked), .source(relative: "missing.wav"), .attachment(relative: "notes.txt")])
        let resolve: (Data) throws -> (url: URL, needsStop: Bool) = { _ in (work.appendingPathComponent("selected.wav"), false) }
        expect(WorkFileLinkProbe.inspectEach(chosen, resolveBookmark: resolve), [.available, .missing, .available], "只修复选中的音轨")
        let external = snapshot([.linked(linked)], appHome: root.appendingPathComponent("app-home").path)
        expect(WorkFileLinkProbe.inspectEach(external, resolveBookmark: resolve), [.available], "已解析外部文件不以新增授权次数判断存在性")
        try fm.removeItem(at: work.appendingPathComponent("selected.wav"))
        expect(WorkFileLinkProbe.inspectEach(chosen, resolveBookmark: resolve), [.missing, .missing, .available], "所选文件再次删除会重新标记")
        expect(WorkFileLinkProbe.inspectEach(external, resolveBookmark: resolve), [.missing], "外部文件删除后无法新增授权仍须标记失联")
        expect(WorkFileLinkProbe.inspectEach(chosen, resolveBookmark: { _ in throw CocoaError(.fileReadNoPermission) }),
               [.unknown, .missing, .available], "书签授权失效不误判其他项")
        expect(WorkFileLinkProbe.inspectEach(chosen, resolveBookmark: { _ in throw CocoaError(.fileReadCorruptFile) }),
               [.missing, .missing, .available], "损坏书签只标记对应文件")
        expect(WorkFileLinkProbe.inspectEach(chosen, resolveBookmark: { _ in
            throw NSError(domain: NSFileProviderErrorDomain, code: NSFileProviderError.Code.noSuchItem.rawValue)
        }), [.missing, .missing, .available], "文件提供方确认所选文件已删除时恢复对应断链提示")
        expect(WorkFileLinkProbe.inspectEach(chosen, resolveBookmark: { _ in
            throw NSError(domain: NSFileProviderErrorDomain, code: NSFileProviderError.Code.serverUnreachable.rawValue)
        }), [.unknown, .missing, .available], "文件提供方暂时离线不当作删除")
        let removedSource = WorkAttachmentSource(sourceRootPath: root.appendingPathComponent("removed-source").path,
            bookmark: Data([2]), workRelativePath: "work")
        let sourceDeleted = snapshot([.source(relative: "first.wav"), .attachment(relative: "cover.jpg")],
            source: removedSource, appHome: root.appendingPathComponent("app-home").path)
        expect(WorkFileLinkProbe.inspectEach(sourceDeleted, startAccessing: { _ in false }, resolveBookmark: { _ in
            throw NSError(domain: NSFileProviderErrorDomain, code: NSFileProviderError.Code.noSuchItem.rawValue)
        }), [.missing, .missing], "来源文件夹确认删除时分别标记其中音轨和附件")
        expect(WorkFileLinkProbe.inspectEach(sourceDeleted, startAccessing: { _ in false }, resolveBookmark: { _ in
            throw NSError(domain: NSFileProviderErrorDomain, code: NSFileProviderError.Code.serverUnreachable.rawValue)
        }), [.unknown, .unknown], "来源提供方暂时离线不误判为整个作品删除")
        expect(WorkFileLinkProbe.summary([.unknown, .missing, .available]), .missing, "未知项不隐藏已确认失联")
        expect(WorkFileLinkProbe.inspectEach(snapshot([.unavailable, .owned("gone.wav")])), [.unknown, .missing], "NAS 离线不误报为本地删除，独立本地缺失仍标记")
        print("File link probe: \(count) checks passed")
    }
}
