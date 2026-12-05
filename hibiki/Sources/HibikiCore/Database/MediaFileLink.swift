import Foundation

public struct MediaFileLink: Equatable, Sendable {
    public let mediaID: WorkMediaID
    public let workID: Int64
    public let filePath: String
    public let bookmark: Data
    public init(mediaID: WorkMediaID, workID: Int64, filePath: String, bookmark: Data) {
        self.mediaID = mediaID; self.workID = workID; self.filePath = filePath; self.bookmark = bookmark
    }
}

public struct MediaFileLinkSnapshot: Equatable, Sendable {
    public let mediaID: WorkMediaID
    public let workID: Int64
    public let fileExtension: String
    public let attachmentKind: WorkAttachmentKind?
    fileprivate let mediaRow: SQLRow
    fileprivate let sourceID: Int64
    fileprivate let folder: String
    fileprivate let previousLink: MediaFileLink?
}

public enum MediaFileLinkError: LocalizedError {
    case missing, changed, invalidFile, occupied
    public var errorDescription: String? {
        switch self {
        case .missing: return InterfaceLocalization.text("这条音轨或附件已不存在，请返回后重新选择。")
        case .changed: return InterfaceLocalization.text("文件资料在选择期间发生了变化，本次未更改关联，请重新选择。")
        case .invalidFile: return InterfaceLocalization.text("请选择与原音轨或附件类型相同的文件。")
        case .occupied: return InterfaceLocalization.text("这个文件已关联到另一条音轨或附件，请检查选择。")
        }
    }
}

extension WorkMediaID {
    var fileLinkKind: String { if case .track = self { return "track" }; return "attachment" }
    var fileLinkID: Int64 { switch self { case .track(let id), .attachment(let id): return id } }
}

extension LibraryRepository {
    public func mediaFileLinks(workID: Int64? = nil) throws -> [WorkMediaID: MediaFileLink] {
        guard db.userVersion >= 28 else { return [:] }
        let rows = try db.query("SELECT * FROM media_file_link" + (workID == nil ? "" : " WHERE work_id = ?"),
                                workID.map { [.integer($0)] } ?? [])
        var result: [WorkMediaID: MediaFileLink] = [:]
        for row in rows {
            guard let kind = row.string("kind"), let id = row.int64("media_id"),
                  let work = row.int64("work_id"), let path = row.string("file_path"),
                  let bookmark = row.data("bookmark") else { throw MediaFileLinkError.invalidFile }
            let media: WorkMediaID = kind == "track" ? .track(id) : .attachment(id)
            result[media] = MediaFileLink(mediaID: media, workID: work, filePath: path, bookmark: bookmark)
        }
        return result
    }

    public func mediaFileLinkSnapshot(workID: Int64, mediaID: WorkMediaID) throws -> MediaFileLinkSnapshot {
        guard let work = try work(id: workID) else { throw MediaFileLinkError.missing }
        let table = mediaID.fileLinkKind == "track" ? "track" : "work_attachment"
        guard let row = try db.query("SELECT * FROM \(table) WHERE id = ? AND work_id = ?",
                                    [.integer(mediaID.fileLinkID), .integer(workID)]).first else { throw MediaFileLinkError.missing }
        let ext: String
        let kind: WorkAttachmentKind?
        switch mediaID {
        case .track(let id):
            guard let track = try track(id: id) else { throw MediaFileLinkError.missing }
            ext = track.fileType.lowercased(); kind = nil
        case .attachment(let id):
            guard let record = try attachmentRecords(workID: workID).first(where: { $0.id == id }) else { throw MediaFileLinkError.missing }
            ext = (record.attachment.fileName as NSString).pathExtension.lowercased(); kind = record.attachment.kind
        }
        return MediaFileLinkSnapshot(mediaID: mediaID, workID: workID, fileExtension: ext, attachmentKind: kind,
            mediaRow: row, sourceID: work.sourceID, folder: work.folderPath,
            previousLink: try mediaFileLinks(workID: workID)[mediaID])
    }

    /// Only the selected file's bookmark changes. Source rows, IDs, subtitles,
    /// duration, ordering and reading/playback positions remain byte-for-byte intact.
    public func saveMediaFileLink(_ link: MediaFileLink, expected: MediaFileLinkSnapshot) throws {
        guard link.mediaID == expected.mediaID, link.workID == expected.workID,
              link.filePath.hasPrefix("/"), !link.filePath.contains("\0"), !link.bookmark.isEmpty else {
            throw MediaFileLinkError.invalidFile
        }
        let ext = (link.filePath as NSString).pathExtension.lowercased()
        if let kind = expected.attachmentKind {
            guard WorkAttachmentFinder.kind(forExtension: ext) == kind else { throw MediaFileLinkError.invalidFile }
        } else {
            guard ext == expected.fileExtension else { throw MediaFileLinkError.invalidFile }
        }
        try db.transaction {
            guard try mediaFileLinkSnapshot(workID: expected.workID, mediaID: expected.mediaID) == expected else {
                throw MediaFileLinkError.changed
            }
            guard try mediaFileLinks().values.allSatisfy({ $0.mediaID == link.mediaID || $0.filePath != link.filePath }) else {
                throw MediaFileLinkError.occupied
            }
            try db.execute("""
                INSERT INTO media_file_link(kind, media_id, work_id, file_path, bookmark) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(kind, media_id) DO UPDATE SET file_path = excluded.file_path, bookmark = excluded.bookmark
                """, [.text(link.mediaID.fileLinkKind), .integer(link.mediaID.fileLinkID), .integer(link.workID),
                      .text(link.filePath), .blob(link.bookmark)])
        }
    }

    public func removeMediaFileLink(_ id: WorkMediaID) throws {
        guard db.userVersion >= 28 else { return }
        try db.execute("DELETE FROM media_file_link WHERE kind = ? AND media_id = ?", [.text(id.fileLinkKind), .integer(id.fileLinkID)])
    }
}
