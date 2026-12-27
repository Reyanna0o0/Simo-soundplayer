package io.github.reyanna.simo.catalog

import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.NetworkResourceAccess
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The source identity and original root bind a library work. Display titles and RJ numbers never authorize a write. */
data class ContentUpdate(
    val workId: Long, val title: String, val source: NetworkSource, val indexRoot: String,
    val item: NasWork, val added: List<String>, val revised: List<String>, val review: List<String>
) {
    val applicable get() = added.isNotEmpty() || revised.isNotEmpty()
    val flagged get() = applicable || review.isNotEmpty()
}

internal object ContentUpdates {
    fun plans(library: LibrarySnapshot, indices: List<NasIndex>): List<ContentUpdate> {
        val tracks = library.tracks.groupBy { it.workId }
        val attachments = library.attachments.groupBy { it.workId }
        val works = library.works.filter { it.folderPath.startsWith("network-work:") }.groupBy { it.sourceId }
        val resources = library.settings.filterKeys { it.startsWith("networkTrack.") || it.startsWith("networkAttachment.") }
            .mapValues { runCatching { JsonCodec.resource(it.value) }.getOrNull() }
        val owners = tracks.flatMap { (id, values) ->
            values.mapNotNull { t -> resources["networkTrack." + t.id]?.let { (it.sourceId to it.relativePath) to id } }
        }.groupBy({ it.first }, { it.second })
        return buildList {
            for (index in indices) {
                val source = library.networkSources.singleOrNull { it.enabled && index.matches(it) } ?: continue
                val roots = index.works.filter { it.checked }.groupBy { it.id }
                val missing = index.missing.toSet()
                for (work in works[source.librarySourceId].orEmpty()) {
                    val audio = tracks[work.id].orEmpty().associateBy { it.relativePath }
                    val extras = attachments[work.id].orEmpty().associateBy { it.relativePath }
                    val id = library.settings["catalog.root." + work.id]
                    val item = if (id != null) roots[id]?.singleOrNull() else {
                        // Older direct imports have no root key. Require a unique match for every bound track.
                        val files = audio.values.mapNotNull { resources["networkTrack." + it.id] }
                        if (files.isEmpty() || files.size != audio.size) continue
                        index.works.singleOrNull { w -> w.checked && files.all { it.sourceId == source.id && it.relativePath in w.paths } }
                    } ?: continue
                    if (!item.matches(source)) continue
                    val removed = library.excludedFiles[work.id].orEmpty()
                    val added = mutableListOf<String>()
                    val revised = mutableListOf<String>()
                    val review = mutableListOf<String>()
                    if (item.root in missing) review += item.root.ifBlank { item.name }
                    else {
                        for (file in item.files) {
                            val kind = if (file.audio) "track" else "attachment"
                            if ((kind to file.path) in removed) continue
                            val a = audio[file.path]
                            val b = extras[file.path]
                            val old = when {
                                a != null -> resources["networkTrack." + a.id]
                                b != null -> resources["networkAttachment." + b.id]
                                else -> null
                            }
                            when {
                                file.audio && owners[source.id to file.path].orEmpty().any { it != work.id } -> review += file.path
                                a == null && b == null -> added += file.path
                                old == null || old.sourceId != source.id || old.relativePath != file.path || file.audio != (a != null) -> review += file.path
                                old != file.resource(source) -> if (file.audio) review += file.path else revised += file.path
                            }
                        }
                        val keys = audio.values.map { "networkTrack." + it.id } + extras.values.map { "networkAttachment." + it.id }
                        for (key in keys) {
                            val resource = resources[key] ?: continue
                            if (resource.relativePath !in item.paths) review += resource.relativePath
                        }
                    }
                    add(ContentUpdate(work.id, work.title, source, index.root, item, added, revised, review.distinct()))
                }
            }
        }
    }
}

/** Serial listing with independent media connections. Re-list just the selected roots before committing. */
internal class ContentUpdater(private val repo: SimoRepository, private val access: NetworkResourceAccess) {
    private val gate = Mutex()
    suspend fun inspect(plan: ContentUpdate): NasWork = gate.withLock {
        require(plan.source in repo.snapshot().networkSources && plan.item.matches(plan.source))
        val job = currentCoroutineContext()[Job]
        access.withListing(plan.source) { listing ->
            NasScanner(plan.source, listing) { _, _ -> job?.ensureActive() }.one(plan.item.root, plan.indexRoot)
        }
    }

    suspend fun apply(plan: ContentUpdate, actual: NasWork, notify: Boolean = true) {
        require(plan.applicable && plan.item == actual) { "作品文件已变化，请重新核对" }
        // Pass the full folder for ownership validation, but never copy another work’s tracks or a flagged attachment.
        repo.importCatalogWork(plan.source, actual, null, existingId = plan.workId, update = plan, notify = notify)
    }
}
