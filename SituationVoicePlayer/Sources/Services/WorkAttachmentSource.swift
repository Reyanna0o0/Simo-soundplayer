import Foundation
#if FILE_LINK_CHECKS
import HibikiCore
#endif

struct WorkAttachmentSource: Hashable, Sendable {
    let sourceRootPath: String
    let bookmark: Data?
    let workRelativePath: String
    var includeSourceRootAttachments = false
    var grouping: ScanOptions.Grouping = .automatic
    var retainedCompanionPaths: [String] = []
}

