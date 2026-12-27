package io.github.reyanna.simo.data

import java.util.UUID

enum class LibraryKind(val raw: String) { COLLECTION("collection"), PERSONAL("personal");
    companion object { fun from(raw: String?) = entries.firstOrNull { it.raw == raw } ?: COLLECTION }
}
enum class PlayerCoverMode(val raw: String) { ORIGINAL("original"), FIT_4_3("fit4x3"), FILL_4_3("fill4x3");
    companion object { fun from(raw: String?) = entries.firstOrNull { it.raw == raw } ?: ORIGINAL }
}
enum class SourceKind(val raw: String) { LOCAL("local"), SMB("smb"), HTTP("http"), WEBDAV("webdav");
    companion object { fun from(raw: String) = entries.firstOrNull { it.raw == raw }
        ?: throw IllegalArgumentException("Unsupported source kind: $raw") }
}
enum class ImportGrouping(val raw: String) { AUTOMATIC("automatic"), WHOLE_FOLDER("wholeFolder"), SUBFOLDERS("subfolders"), EACH_FILE("eachFile") }
enum class WorkSort { RECENTLY_PLAYED, ADDED_RECENTLY, TITLE, CUSTOM }
enum class WorkFilter { ALL, FAVORITE, LISTENING, UNLISTENED, LISTENED }

sealed interface MediaRef {
    val id: Long
    data class Track(override val id: Long) : MediaRef
    data class Attachment(override val id: Long) : MediaRef
    data class Clip(override val id: Long) : MediaRef
    val key: String get() = when (this) { is Track -> "track:$id"; is Attachment -> "attachment:$id"; is Clip -> "clip:$id" }
}

data class LibrarySource(val id: Long = 0, val name: String, val kind: SourceKind = SourceKind.LOCAL,
    val rootPath: String? = null, val enabled: Boolean = true, val grouping: String = "automatic",
    val createdAtMs: Long = System.currentTimeMillis())

data class WorkCategory(val key: String, val title: String, val sortOrder: Int = 0, val isBuiltin: Boolean = false)
data class WorkRecord(val id: Long = 0, val title: String, val sourceId: Long,
    val libraryKind: LibraryKind = LibraryKind.COLLECTION, val creatorId: Long? = null,
    val rjCode: String? = null, val circleName: String? = null, val seiyuuNames: List<String> = emptyList(),
    val coverPath: String? = null, val coverAssetPath: String? = null,
    val playerCoverMode: PlayerCoverMode = PlayerCoverMode.ORIGINAL,
    val folderPath: String = "", val folderRelativePath: String = "", val rating: Int = 0,
    val favorite: Boolean = false, val listened: Boolean = false, val playCount: Int = 0,
    val lastPlayedTrackId: Long? = null, val lastPlayedPositionMs: Long = 0,
    val lastPlayedAtMs: Long? = null, val scriptPath: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(), val updatedAtMs: Long = System.currentTimeMillis(),
    val trackCount: Int = 0, val videoCount: Int = 0, val totalDurationMs: Long = 0,
    val customCategories: List<WorkCategory> = emptyList(), val categoryOrder: List<String> = emptyList(),
    val categoryTitleOverrides: Map<String, String> = emptyMap()) {
    val hasResumePoint get() = lastPlayedTrackId != null && lastPlayedPositionMs > 0
    val subtitle get() = (seiyuuNames + listOfNotNull(circleName)).filter { it.isNotBlank() }.joinToString(" · ")
}

data class TrackRecord(val id: Long = 0, val workId: Long = 0, val fileName: String,
    val filePath: String, val relativePath: String? = null, val fileType: String,
    val isVideo: Boolean = false, val trackIndex: Int = 0, val title: String? = null,
    val durationMs: Long? = null, val fileSize: Long? = null, val fileMtimeMs: Long? = null,
    val category: String = "main", val categoryOverride: String? = null, val sortOrder: Int = 0,
    val assetRelativePath: String? = null, val createdAtMs: Long = System.currentTimeMillis()) {
    val displayTitle get() = title?.takeIf { it.isNotBlank() } ?: fileName.substringBeforeLast('.', fileName)
    val effectiveCategoryKey get() = categoryOverride?.takeIf { it.isNotBlank() } ?: category
    val mediaRef get() = MediaRef.Track(id)
}

data class CreatorRecord(val id: Long = 0, val name: String, val avatarAssetPath: String? = null,
    val coverMode: String = "none", val coverAssetPath: String? = null, val note: String = "",
    val createdAtMs: Long = System.currentTimeMillis(), val updatedAtMs: Long = System.currentTimeMillis()) {
    val effectiveCoverAssetPath get() = when (coverMode) { "avatar" -> avatarAssetPath; "image" -> coverAssetPath; else -> null }
}
data class AttachmentRecord(val id: Long = 0, val workId: Long = 0, val relativePath: String,
    val kind: String, val byteCount: Long = 0, val assetRelativePath: String? = null,
    val categoryKey: String = "attachments", val sortOrder: Int = 0) {
    val fileName get() = relativePath.substringAfterLast('/')
    val mediaRef get() = MediaRef.Attachment(id)
}
data class FavoriteGroup(val id: Long = 0, val name: String, val sortOrder: Int = 0)
data class PlaylistGroup(val id: Long = 0, val name: String, val isClips: Boolean, val sortOrder: Int = 0)
data class PlaylistEntry(val id: Long = 0, val groupId: Long, val title: String, val workTitle: String,
    val trackId: Long? = null, val attachmentId: Long? = null, val workId: Long? = null,
    val startMs: Long? = null, val endMs: Long? = null, val clipFilename: String? = null,
    val mergedMs: Long? = null, val sortOrder: Int = 0, val createdAtMs: Long = System.currentTimeMillis()) {
    val isClip get() = clipFilename != null
    val isMerged get() = mergedMs != null
    val clipDurationMs get() = mergedMs ?: if (startMs != null && endMs != null) (endMs - startMs).coerceAtLeast(0) else null
    val mediaRef: MediaRef? get() = when { isClip -> MediaRef.Clip(id); attachmentId != null -> MediaRef.Attachment(attachmentId); trackId != null -> MediaRef.Track(trackId); else -> null }
}

/** Occurrence identity is separate from media identity, including repeated tracks. */
data class QueueItem(val mediaRef: MediaRef, val workId: Long, val workTitle: String,
    val trackTitle: String, val uri: String? = null, val fileType: String = "",
    val durationMs: Long? = null, val subtitle: String? = null, val category: String = "main",
    val networkSourceId: String? = null, val occurrenceId: String = UUID.randomUUID().toString(),
    val savedPositionMs: Long = 0L) {
    val isVideo get() = mediaRef is MediaRef.Attachment || fileType.lowercase() in io.github.reyanna.simo.core.MediaClassification.videoTypes
    val isSavedClip get() = mediaRef is MediaRef.Clip
    val isNetworkAudio get() = networkSourceId != null && !isVideo && !isSavedClip
    val trackId get() = when (mediaRef) { is MediaRef.Track -> mediaRef.id; is MediaRef.Clip -> -mediaRef.id; else -> 0L }
    val attachmentId get() = (mediaRef as? MediaRef.Attachment)?.id
}

enum class CueStatus(val raw: String) { OK("ok"), UNALIGNED("unaligned"), UNTIMED("untimed"), PROVISIONAL("provisional"), LOW_CONFIDENCE("lowConfidence");
    companion object { fun from(raw: String) = entries.firstOrNull { it.raw == raw } ?: OK }
}
data class SubtitleCue(val index: Int = 0, val startMs: Long = 0, val endMs: Long = 0,
    val text: String, val translatedText: String? = null, val speaker: String? = null,
    val status: CueStatus = CueStatus.OK, val identity: String = UUID.randomUUID().toString()) {
    val hasTiming get() = status != CueStatus.UNTIMED && status != CueStatus.UNALIGNED && startMs >= 0 && endMs > startMs
    val displayText get() = if (translatedText.isNullOrBlank()) text else "$text\n$translatedText"
    fun contains(positionMs: Long) = hasTiming && positionMs >= startMs && positionMs < endMs
}
data class SubtitleTrack(val id: Long, val trackId: Long, val kind: String, val language: String?,
    val label: String, val isActive: Boolean, val prefersTimedSidecar: Boolean = false,
    val createdAtMs: Long, val versionCount: Int = 0, val cueCount: Int = 0, val latestVersionId: Long? = null)
data class SubtitleVersion(val id: Long, val subtitleTrackId: Long, val versionNo: Int,
    val note: String, val isBaseline: Boolean, val isPinned: Boolean, val cueCount: Int, val createdAtMs: Long)
data class SubtitleCleanupSummary(val versionIds: List<Long>, val cueCount: Long, val estimatedContentBytes: Long) {
    val versionCount get() = versionIds.size
}
data class ScriptAssignment(val trackId: Long, val label: String, val cues: List<SubtitleCue>,
    val language: String? = null, val kind: String = "script", val prefersTimedSidecar: Boolean = false)
data class ClipSubtitleSnapshot(val cues: List<SubtitleCue>, val sourceStartMs: Long = 0,
    val durationMs: Long, val language: String? = null)

data class CallFraming(val zoom: Double = 1.0, val offsetX: Double = 0.0, val offsetY: Double = 0.0,
    val fillMode: String = "black", val contentMode: String? = null, val spatialEffectEnabled: Boolean? = null)
data class CallProfile(val roleName: String = "", val avatarMode: String = "inherit",
    val avatarAssetPath: String? = null, val avatarFraming: CallFraming = CallFraming(),
    val backgroundMode: String = "inherit", val backgroundAssetPath: String? = null,
    val backgroundKind: String = "image", val backgroundFraming: CallFraming = CallFraming(),
    val prefersWorkVideo: Boolean = true)
data class ProfileOwner(val kind: String, val id: Long)

data class ListeningSessionDelta(val sessionId: String, val startedAtMs: Long,
    val startDateKey: String, val startTimeZoneId: String, val workId: Long, val trackId: Long,
    val workTitle: String, val trackTitle: String, val isSavedClip: Boolean, val seconds: Long,
    val libraryKind: LibraryKind? = null, val creatorId: Long? = null, val creatorName: String? = null)
data class ListeningBucket(val dateKey: String, val hour: Int, val workId: Long, val seconds: Long,
    val title: String?, val circleName: String?, val seiyuuNames: List<String> = emptyList(),
    val libraryKind: LibraryKind? = null, val creatorId: Long? = null, val creatorName: String? = null)
data class RankingEntry(val id: String, val title: String, val seconds: Long)
data class StatisticsSnapshot(val totalSeconds: Long = 0, val workCount: Int = 0,
    val listeningDays: Int = 0, val longestStreak: Int = 0, val currentStreak: Int = 0,
    val hourlySeconds: List<Long> = List(24) { 0L }, val dailySeconds: Map<String, Long> = emptyMap(),
    val workRankings: List<RankingEntry> = emptyList(), val creatorRankings: List<RankingEntry> = emptyList(),
    val circleRankings: List<RankingEntry> = emptyList(), val performerRankings: List<RankingEntry> = emptyList()) {
    val averagePerListeningDaySeconds get() = if (listeningDays == 0) 0 else totalSeconds / listeningDays
}
data class StatisticsQuery(val fromDate: String? = null, val throughDate: String? = null, val libraryKind: LibraryKind? = null)

/** Credentials are referenced, never encoded here or in a backup. */
data class NetworkSource(val id: String = UUID.randomUUID().toString(), val librarySourceId: Long = 0,
    val name: String, val kind: SourceKind, val endpoint: String, val credentialReference: String? = null,
    val allowsInsecureHttp: Boolean = false, val directHttpPath: String? = null, val enabled: Boolean = true,
    val requiresSmbEncryption: Boolean = false, val revision: String = UUID.randomUUID().toString())
data class ResourceRevision(val size: Long? = null, val etag: String? = null,
    val modifiedAtMs: Long? = null, val contentHash: String? = null)
data class NetworkTrackResource(val sourceId: String, val relativePath: String,
    val expectedRevision: ResourceRevision? = null, val byteCount: Long? = null)
data class NetworkImportTrack(val name: String, val relativePath: String, val fileType: String,
    val byteCount: Long? = null, val modifiedAtMs: Long? = null, val resource: NetworkTrackResource)

/** No generated media. An initialized empty install contains only default group rows. */
data class LibrarySnapshot(val loading: Boolean = true, val error: String? = null, val revision: Long = 0,
    val works: List<WorkRecord> = emptyList(), val tracks: List<TrackRecord> = emptyList(),
    val attachments: List<AttachmentRecord> = emptyList(), val creators: List<CreatorRecord> = emptyList(),
    val sources: List<LibrarySource> = emptyList(), val favoriteGroups: List<FavoriteGroup> = emptyList(),
    val favoriteMembership: Map<Long, Set<Long>> = emptyMap(), val playlistGroups: List<PlaylistGroup> = emptyList(),
    val playlistEntries: List<PlaylistEntry> = emptyList(), val networkSources: List<NetworkSource> = emptyList(),
    val settings: Map<String, String> = emptyMap(), val statistics: StatisticsSnapshot = StatisticsSnapshot(),
    val excludedFiles: Map<Long, Set<Pair<String, String>>> = emptyMap(),
    val mountedSubtitles: Set<Long> = emptySet(),
    val catalogUpdates: Map<Long,Boolean> = emptyMap())

class SimoDataException(message: String) : IllegalStateException(message)
