import Foundation

/// Normalized framing keeps following a work's source image when its cover changes.
public struct SubtitleCoverCrop: Codable, Equatable, Hashable, Sendable {
    public var zoom: Double
    public var panX: Double
    public var panY: Double
    public init(zoom: Double = 1, panX: Double = 0, panY: Double = 0) {
        self.zoom = zoom; self.panX = panX; self.panY = panY
    }
    public var isValid: Bool {
        zoom.isFinite && (1...5).contains(zoom) && panX.isFinite && (-1...1).contains(panX)
            && panY.isFinite && (-1...1).contains(panY)
    }
    public func rect(width: Double, height: Double) -> CGRect {
        let cropWidth = min(width, height * 4 / 3) / zoom
        let cropHeight = cropWidth * 3 / 4
        return CGRect(x: (width - cropWidth) * (1 - panX) / 2,
                      y: (height - cropHeight) * (1 - panY) / 2,
                      width: cropWidth, height: cropHeight)
    }
}

public struct SubtitleCoverProfile: Codable, Equatable, Sendable {
    public enum Mode: String, Codable, CaseIterable, Sendable { case inherit, custom }
    public var mode: Mode
    public var assetPath: String?
    public var inheritedCrop: SubtitleCoverCrop?
    public var customCrop: SubtitleCoverCrop?
    public init(mode: Mode = .inherit, assetPath: String? = nil,
                inheritedCrop: SubtitleCoverCrop? = nil, customCrop: SubtitleCoverCrop? = nil) {
        self.mode = mode; self.assetPath = assetPath
        self.inheritedCrop = inheritedCrop; self.customCrop = customCrop
    }
}

public enum SubtitleCoverError: LocalizedError {
    case invalid, missingWork
    public var errorDescription: String? {
        InterfaceLocalization.text(self == .missingWork
            ? "这部作品已不在媒体库中，请返回后重试。"
            : "无法读取或保存全屏字幕封面，请重新选择图片或调整裁剪。原有设置已保留。")
    }
}

extension LibraryRepository {
    public func subtitleCover(workID: Int64) throws -> SubtitleCoverProfile {
        guard let row = try db.query("SELECT profile_json FROM subtitle_cover WHERE work_id = ?", [.integer(workID)]).first
        else { return SubtitleCoverProfile() }
        guard let json = row.string("profile_json"),
              let profile = try? JSONDecoder().decode(SubtitleCoverProfile.self, from: Data(json.utf8))
        else { throw SubtitleCoverError.invalid }
        try validateSubtitleCover(profile)
        return profile
    }

    public func saveSubtitleCover(_ profile: SubtitleCoverProfile, workID: Int64) throws {
        try validateSubtitleCover(profile)
        guard try work(id: workID) != nil else { throw SubtitleCoverError.missingWork }
        let json = String(decoding: try JSONEncoder().encode(profile), as: UTF8.self)
        try db.execute("""
            INSERT INTO subtitle_cover(work_id, profile_json) VALUES (?, ?)
            ON CONFLICT(work_id) DO UPDATE SET profile_json = excluded.profile_json
            """, [.integer(workID), .text(json)])
    }

    public func allSubtitleCoverAssetPaths() throws -> Set<String> {
        var paths = Set<String>()
        for row in try db.query("SELECT work_id FROM subtitle_cover") {
            guard let id = row.int64("work_id") else { throw SubtitleCoverError.invalid }
            if let path = try subtitleCover(workID: id).assetPath { paths.insert(path) }
        }
        return paths
    }

    private func validateSubtitleCover(_ profile: SubtitleCoverProfile) throws {
        guard [profile.inheritedCrop, profile.customCrop].compactMap({ $0 }).allSatisfy(\.isValid),
              profile.mode != .custom || profile.assetPath != nil else { throw SubtitleCoverError.invalid }
        if let path = profile.assetPath {
            guard !path.contains("\0"), LibraryPathResolver.assetPath(relative: path, assetsRoot: "/assets") != nil
            else { throw SubtitleCoverError.invalid }
        }
    }
}
