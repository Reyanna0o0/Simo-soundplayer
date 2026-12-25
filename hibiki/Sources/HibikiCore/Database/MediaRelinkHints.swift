import Foundation

/// Similarity can order suggestions. It is never proof of audio identity.
public enum MediaRelinkHints {
    public static func folded(_ value:String) -> String {
        value.precomposedStringWithCompatibilityMapping.lowercased()
            .components(separatedBy:.whitespacesAndNewlines).joined()
    }
    public static func rank(original:String, candidate:String) -> Int {
        if original == candidate { return 100 }
        let a = folded(original).split(separator:"/"), b = folded(candidate).split(separator:"/")
        guard let name = a.last, let other = b.last else { return 0 }
        var score = name == other ? 50 : 0
        for (left,right) in zip(a.dropLast().reversed(),b.dropLast().reversed()).prefix(4) {
            if left != right { break }
            score += 8
        }
        return score
    }

    /// For the system document picker the final selection always stays editable.
    /// Equal candidates, conflicting sizes and weak names require user choice.
    public static func suggestion(original:String, size:Int64?, files:[ScannedFile]) -> String? {
        let valid=files.compactMap { file -> (String,Int)? in
            guard size == nil || size == file.size else { return nil }
            let score=rank(original:original,candidate:file.relativePath)
            return score >= 50 ? (file.relativePath,score) : nil
        }
        guard let best=valid.map(\.1).max() else { return nil }
        let matches=valid.filter { $0.1 == best }
        return matches.count == 1 ? matches[0].0 : nil
    }
}

extension LibraryRepository {
    public func networkAudioPaths(sourceID:Int64) throws -> Set<String> {
        let rows=try db.query("SELECT t.file_rel FROM track t JOIN work w ON w.id=t.work_id WHERE w.source_id=?",
            [.integer(sourceID)])
        return Set(rows.compactMap { $0.string("file_rel") })
    }

    /// Change the locator on this row only. Queue and playlist keys, annotations,
    /// the user's title and category overrides are deliberately left alone.
    public func moveNetworkLocator(workID:Int64, trackID:Int64, sourceID:Int64, trackPath:String,
        previousJSON:String, replacementJSON:String, relative:String, locator:String, bytes:Int64,
        modifiedAt:Date?, previousFolder:String?, replacementFolder:String?, verified:Bool) throws {
        try db.transaction {
            guard let work=try work(id:workID), work.sourceID == sourceID,
                  work.folderPath.hasPrefix("network-work:"), !relative.isEmpty, !locator.isEmpty,
                  !locator.hasPrefix("/"), !relative.hasPrefix("/"),
                  locator == relative || locator.hasSuffix("/"+relative),
                  !locator.components(separatedBy:"/").contains(where:{ $0.isEmpty || $0=="." || $0==".." }),
                  try setting("networkFiles."+work.folderPath) == previousFolder,
                  let track=try track(id:trackID), track.workID==workID, track.filePath==trackPath,
                  trackPath.hasPrefix("network-track:"),
                  (locator as NSString).pathExtension.lowercased()==track.fileType.lowercased(),
                  try db.query("SELECT t.id FROM track t JOIN work w ON w.id=t.work_id WHERE w.source_id=? AND t.file_rel=? AND t.id<>? LIMIT 1",
                      [.integer(sourceID),.text(locator),.integer(trackID)]).isEmpty else { throw CatalogError.stale }
            if verified {
                try refreshUnchangedNetworkTrack(workID:workID,trackID:trackID,sourceID:sourceID,
                    trackPath:trackPath,previousJSON:previousJSON,replacementJSON:replacementJSON,
                    byteCount:bytes,modifiedAt:modifiedAt)
            } else {
                try confirmNetworkTrackRevision(workID:workID,trackID:trackID,sourceID:sourceID,
                    previousJSON:previousJSON,replacementJSON:replacementJSON,byteCount:bytes,modifiedAt:modifiedAt)
            }
            try db.execute("UPDATE track SET file_name=?,relative_path=?,file_rel=? WHERE id=? AND work_id=?",
                [.text((locator as NSString).lastPathComponent),.text(relative),.text(locator),.integer(trackID),.integer(workID)])
            if let replacementFolder {
                guard previousFolder != nil, !replacementFolder.isEmpty else { throw CatalogError.stale }
                try setSetting("networkFiles."+work.folderPath,replacementFolder)
            }
        }
    }
}
