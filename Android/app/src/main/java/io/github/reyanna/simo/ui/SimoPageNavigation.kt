package io.github.reyanna.simo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import kotlin.reflect.KProperty

/** Modal navigation keeps the source page and nested editor drafts composed. */
class SimoPageNavigation(initialRoutes: List<String> = listOf("root")) {
    var routes by mutableStateOf(initialRoutes.ifEmpty { listOf("root") }); private set
    val current get() = routes.last()
    val baseRoute get() = routes.first()
    val overlays get() = routes.drop(1)
    fun open(route: String) {
        if (route == current) return
        routes = if (route !in modalRoutes) listOf(route)
        else routes.indexOf(route).takeIf { it >= 0 }?.let { routes.take(it + 1) } ?: (routes + route)
    }
    fun dismiss(route: String = current) {
        if (current == route && routes.size > 1) routes = routes.dropLast(1)
    }
    operator fun getValue(thisRef: Any?, property: KProperty<*>) = current
    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = open(value)
    companion object {
        val modalRoutes = setOf("editWork", "editCreator", "workCallProfile", "creatorCallProfile", "callProfile",
            "scriptImport", "relink", "personalRelink", "singleRelink", "organize", "editSubtitle", "subtitleManager", "clip", "mergeClips",
            "audioExport", "import", "soundgasm", "report")
        val Saver = listSaver<SimoPageNavigation, String>(save = { it.routes }, restore = { SimoPageNavigation(it) })
    }
}
