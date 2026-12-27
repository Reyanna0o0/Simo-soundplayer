import Foundation

/// A work-local comparison. No inference from a shared product number or a
/// display title. The caller only supplies complete, successful traversals.
public struct NASFileChanges: Equatable, Sendable {
    public var newAudio = [String]()
    public var newAttachments = [String]()
    public var changedAttachments = [String]()
    public var changedAudio = [String]()
    public var missing = [String]()
    public var uncertain = [String]()
    /// old path -> new path. Only a unique, strong content match can move an ID.
    public var moves = [String:String]()
    public var applicable: Int { newAudio.count + newAttachments.count + changedAttachments.count + moves.count }
    public var review: Int { missing.count + changedAudio.count + uncertain.count }

    public init() {}

    public static func compare(audio: [String: ResourceRevision], files: Set<String>,
                               accepted: [String: ResourceRevision], current: [String: ResourceRevision],
                               playable: Set<String>, ignored: Set<String>, occupied: Set<String>) -> Self {
        var delta = Self()
        let known = files.union(audio.keys)
        let lost = known.subtracting(current.keys)
        let candidates = Set(current.keys).subtracting(known).subtracting(ignored)
        let lostAudio = lost.filter { audio[$0] != nil }
        let missingNames = Set(lostAudio.map { ($0 as NSString).lastPathComponent.lowercased() })
        let missingSizes = Set(lostAudio.compactMap { audio[$0]?.size })
        let missingFileNames = Set(lost.intersection(files).map { ($0 as NSString).lastPathComponent.lowercased() })
        func proof(_ revision: ResourceRevision?) -> String? {
            guard let revision, let size = revision.size, size > 0,
                  let hash = AudioRevisionCheck.digest(revision.contentHash) else { return nil }
            return "\(size)/\(hash)"
        }
        let oldByProof = Dictionary(grouping: lostAudio, by: { proof(audio[$0]) })
        let newByProof = Dictionary(grouping: candidates.intersection(playable), by: { proof(current[$0]) })
        for (path, revision) in current {
            if let before = audio[path] {
                if !playable.contains(path) || before.match(revision) == .different { delta.changedAudio.append(path) }
            } else if files.contains(path) {
                if playable.contains(path) { delta.uncertain.append(path) }
                else if accepted[path]?.match(revision) == .different { delta.changedAttachments.append(path) }
            } else if candidates.contains(path) {
                let name = (path as NSString).lastPathComponent.lowercased()
                if occupied.contains(path) {
                    delta.uncertain.append(path)
                } else if playable.contains(path) {
                    if let key = proof(revision), let old = oldByProof[key], old.count == 1,
                       newByProof[key]?.count == 1,
                       (old[0] as NSString).pathExtension.lowercased() == (path as NSString).pathExtension.lowercased() {
                        delta.moves[old[0]] = path
                    } else if missingNames.contains(name) || revision.size.map(missingSizes.contains) == true ||
                                (!lostAudio.isEmpty && (revision.size == nil || missingSizes.isEmpty)) {
                        delta.uncertain.append(path)
                    } else {
                        delta.newAudio.append(path)
                    }
                } else if missingFileNames.contains(name) {
                    delta.uncertain.append(path)
                } else {
                    delta.newAttachments.append(path)
                }
            }
        }
        delta.missing = Array(lost.subtracting(delta.moves.keys))
        func natural(_ a: String, _ b: String) -> Bool {
            let cmp = a.localizedStandardCompare(b)
            return cmp == .orderedSame ? a < b : cmp == .orderedAscending
        }
        delta.newAudio.sort(by: natural)
        delta.newAttachments.sort(by: natural)
        delta.changedAudio.sort(by: natural)
        delta.changedAttachments.sort(by: natural)
        delta.uncertain.sort(by: natural)
        delta.missing.sort(by: natural)
        return delta
    }
}
