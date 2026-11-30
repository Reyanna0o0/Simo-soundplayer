package io.github.reyanna.simo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver

data class DetailLocation(val route: String, val workId: Long, val creatorId: Long, val attachmentId: Long) {
    val stateKey get() = when (route) {
        "work" -> "work:$workId"
        "creator" -> "creator:$creatorId"
        "attachment" -> "attachment:$attachmentId"
        else -> route
    }
}

/** Parent identities are captured before changing selection, including nested creator/work paths. */
class SimoDetailHistory(initial: List<DetailLocation> = emptyList()) {
    var parents by mutableStateOf(initial); private set
    fun push(location: DetailLocation) { parents = parents + location }
    fun pop(): DetailLocation? = parents.lastOrNull()?.also { parents = parents.dropLast(1) }
    fun clear() { parents = emptyList() }
    companion object {
        val Saver = listSaver<SimoDetailHistory, String>(save = { state -> state.parents.flatMap { listOf(it.route, it.workId.toString(), it.creatorId.toString(), it.attachmentId.toString()) } },
            restore = { values -> SimoDetailHistory(values.chunked(4).map { DetailLocation(it[0], it[1].toLong(), it[2].toLong(), it[3].toLong()) }) })
    }
}
