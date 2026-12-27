package io.github.reyanna.simo.catalog

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.core.net.toUri
import io.github.reyanna.simo.core.ScriptImportPlan
import io.github.reyanna.simo.core.SubtitleParser
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.data.SimoRepository.Companion.settingDb
import io.github.reyanna.simo.importing.*
import io.github.reyanna.simo.playback.PlaybackRuntime
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** The index contains names only. Parsing runs outside database transactions, one work at a time. */
internal class NasCompanions(private val context: Context, private val repo: SimoRepository) {
    private val gate = Mutex()
    private data class Input(val attachment: AttachmentRecord, val binding: String) {
        val path get() = attachment.relativePath
        val type get() = path.substringAfterLast('.', "").lowercase()
        val size get() = attachment.byteCount
    }

    suspend fun match(workId: Long, retry: Boolean = false) = withContext(Dispatchers.IO) {
        gate.withLock {
            val tracks = repo.tracks(workId).filter { it.relativePath != null && !it.isVideo }
            if (tracks.isEmpty()) return@withLock
            val attachments = repo.attachments(workId)
            val inputs = repo.readDomain { db ->
                attachments.mapNotNull { attachment ->
                    val type = attachment.relativePath.substringAfterLast('.', "").lowercase()
                    if (type !in ImportCoordinator.subtitleTypes && type !in AutomaticPDFScripts.supported) return@mapNotNull null
                    val binding = settingDb(db, "networkAttachment." + attachment.id) ?: return@mapNotNull null
                    Input(attachment, binding)
                }
            }
            if (inputs.isEmpty()) return@withLock
            val key = "catalog.matched.$workId"
            val revision = (tracks.sortedBy { it.id }.map { it.id to it.relativePath }.toString() +
                inputs.sortedBy { it.path }.map { it.attachment.id to it.binding }).fingerprint()
            if (!retry && repo.preference(key) == revision) return@withLock
            var complete = true
            var changed = false
            suspend fun local(input: Input): Uri {
                val state = PlaybackRuntime.state.value
                if (state.current?.isNetworkAudio == true && (state.buffering || state.playing)) delay(if (state.buffering) 400 else 90)
                currentCoroutineContext().ensureActive()
                return repo.attachmentUri(input.attachment.id).toUri()
            }
            suspend fun read(input: Input): List<SubtitleCue> {
                require(input.size in 1..MAX_TEXT)
                val data = requireNotNull(context.contentResolver.openInputStream(local(input))).use { it.readBounded(MAX_TEXT.toInt()) }
                return SubtitleParser.parse(data, input.type).cues.also { require(it.isNotEmpty() && it.size <= 30_000) }
            }
            suspend fun store(track: TrackRecord, assignment: ScriptAssignment, sources: List<Input>) {
                currentCoroutineContext().ensureActive()
                repo.writeDomain(notify = false) { db ->
                    require(db.scalar("SELECT id FROM track WHERE id=? AND work_id=? AND relative_path=?", track.id, workId, track.relativePath) == track.id)
                    for (input in sources) {
                        require(settingDb(db, "networkAttachment." + input.attachment.id) == input.binding)
                    }
                    if (assignment.kind == "sidecar") {
                        val id = SubtitleData.importNetworkSidecar(db, assignment) ?: return@writeDomain
                        val links = JSONObject()
                        for (input in sources) links.put(input.attachment.id.toString(), input.binding.fingerprint())
                        settingDb(db, "catalog.mounted.$id", links.toString())
                    } else {
                        SubtitleData.importScanned(db, listOf(assignment))
                    }
                    changed = true
                }
            }
            try {
                val subtitles = inputs.filter { it.type in ImportCoordinator.subtitleTypes }.associateBy { it.path }
                val paths = subtitles.keys.toList()
                val matches = AutomaticSidecars.matches(tracks.mapNotNull { it.relativePath }, paths)
                for (track in tracks) {
                    val match = matches[track.relativePath] ?: continue
                    val pair = AutomaticSidecars.pair(match, paths)
                    val primary = subtitles.getValue(pair.primary.path)
                    if (primary.size !in 1..MAX_TEXT) continue
                    try {
                        val sources = mutableListOf(primary)
                        val first = read(primary)
                        val secondary = pair.secondary?.let { subtitles.getValue(it.path) }
                        val second = secondary?.let {
                            try { read(it).also { sources += secondary } }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { complete = false; null }
                        }
                        val cues = if (second == null) first else AutomaticSidecars.merge(first, second)
                        store(track, ScriptAssignment(track.id, primary.path, cues, pair.primary.language, "sidecar"), sources)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { complete = false }
                }
                // Parse the original relative paths, never the user's renamed groups or hashed cache filenames.
                val documents = inputs.filter { it.type in AutomaticPDFScripts.supported &&
                    it.size in 1..(if (it.type == "pdf") MAX_PDF else MAX_TEXT) }.associateBy { it.path }
                if (documents.isNotEmpty()) {
                    val candidates = documents.values.map { ImportCandidate(it.attachment.fileName, it.path, "", it.size, it.type) }
                    val importer = ScriptDocumentImporter(context)
                    val root = repo.preference("catalog.root.$workId")?.substringAfter(':')?.substringAfter(':').orEmpty()
                    val results = AutomaticPDFScripts.read(candidates, tracks, root) { input, scoped ->
                        try { importer.readNamed(local(documents.getValue(input.relativePath)), input.relativePath, scoped,
                            if (input.type == "pdf") MAX_PDF else MAX_TEXT) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { complete = false; throw e }
                    }
                    for (document in results.documents) for (a in document.assignments) {
                        val track = tracks.singleOrNull { it.id == a.trackId } ?: continue
                        val label = document.relativePath + " · " + (a.section.trackNumber?.let { "#" + it } ?: "整份台本")
                        val cues = ScriptImportPlan.cues(a.section, track.durationMs)
                        if (cues.isNotEmpty()) store(track, ScriptAssignment(track.id, label, cues, kind = "script", prefersTimedSidecar = true),
                            listOf(documents.getValue(document.relativePath)))
                    }
                }
                if (complete) repo.writeDomain(notify = false) { db ->
                    if (db.scalar("SELECT id FROM work WHERE id=?", workId) != null) settingDb(db, key, revision)
                }
            } finally {
                if (changed) withContext(NonCancellable) { repo.refresh() }
            }
        }
    }

    companion object {
        const val MAX_TEXT = 4L * 1024 * 1024
        const val MAX_PDF = 16L * 1024 * 1024
        fun mounted(db: SQLiteDatabase, settings: Map<String,String>): Set<Long> = buildSet {
            // A removed subtitle, a failed parse or a changed attachment is immediately visible again.
            val bindings = db.rows("SELECT a.value FROM app_setting a JOIN subtitle_track s ON a.key='catalog.mounted.' || s.id WHERE s.kind='sidecar'") {
                it.getString(0)
            }
            for (value in bindings) {
                val data = runCatching { JSONObject(value) }.getOrNull() ?: continue
                for (key in data.keys()) {
                    val id = key.toLongOrNull() ?: continue
                    if (settings["networkAttachment.$id"]?.fingerprint() == data.optString(key)) add(id)
                }
            }
        }
    }
}
