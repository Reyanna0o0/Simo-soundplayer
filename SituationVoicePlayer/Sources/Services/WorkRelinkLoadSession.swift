import Foundation

/// A folder is preselected once per explicit picker result, not once per
/// appearance of the navigation root. Superseded tasks cannot finish a newer load.
struct WorkRelinkLoadSession {
    private(set) var loadingRevision: UUID?
    private(set) var loadedRevision: UUID?

    var isLoading: Bool { loadingRevision != nil }

    mutating func begin(_ revision: UUID) -> Bool {
        guard loadedRevision != revision, loadingRevision != revision else { return false }
        loadingRevision = revision
        return true
    }

    func accepts(_ revision: UUID) -> Bool { loadingRevision == revision }

    mutating func finish(_ revision: UUID, succeeded: Bool) {
        guard accepts(revision) else { return }
        if succeeded { loadedRevision = revision }
        loadingRevision = nil
    }
}
