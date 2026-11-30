package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import org.json.JSONArray

internal enum class StatisticsModule(val key: String, val title: String, val pinned: Boolean = false) {
    Summary("summary", "概览", true), Trend("trend", "收听趋势"), Hours("hours", "24 小时时段"), Rankings("rankings", "收听排行", true)
}

internal fun statisticsModuleOrder(settings: Map<String, String>): List<StatisticsModule> {
    val keys = runCatching { val values = JSONArray(settings["stats.widgets.order"] ?: "[]"); (0 until values.length()).map { values.getString(it) } }.getOrDefault(emptyList())
    return (keys.mapNotNull { key -> StatisticsModule.entries.firstOrNull { it.key == key } } + StatisticsModule.entries).distinct()
}

internal fun <T> List<T>.moving(index: Int, offset: Int): List<T> = toMutableList().apply {
    if (index in indices) add((index + offset).coerceIn(0, lastIndex), removeAt(index))
}

/** A drag handle also exposes explicit moves for touch exploration and keyboard use. */
@Composable
internal fun CollectionOrderHandle(index: Int, count: Int, onMove: (Int) -> Unit) {
    val text = LocalStrings.current
    var menu by remember { mutableStateOf(false) }
    val currentIndex by rememberUpdatedState(index)
    val currentCount by rememberUpdatedState(count)
    val move by rememberUpdatedState(onMove)
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    SymbolButton(Icons.Outlined.DragHandle, text.text("调整顺序"), Modifier
        .semantics {
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction(text.text("上移")) { move(-1); true })
                if (index < count - 1) add(CustomAccessibilityAction(text.text("下移")) { move(1); true })
            }
        }
        .pointerInput(threshold) {
            var distance = 0f
            detectDragGesturesAfterLongPress(onDragStart = { distance = 0f }, onDragCancel = { distance = 0f }, onDragEnd = { distance = 0f }) { change, amount ->
                change.consume(); distance += amount.y
                if (distance <= -threshold && currentIndex > 0) { move(-1); distance += threshold }
                else if (distance >= threshold && currentIndex < currentCount - 1) { move(1); distance -= threshold }
            }
        }) { menu = true }
    if (menu) SimoChoiceDialog(text.text("调整顺序"), { menu = false }) {
        if (index > 0) ChoiceRow(text.text("上移")) { menu = false; move(-1) }
        if (index < count - 1) ChoiceRow(text.text("下移")) { menu = false; move(1) }
    }
}

@Composable
internal fun StatisticsModuleSettings(settings: Map<String, String>, onSettingChanged: (String, String) -> Unit) {
    val text = LocalStrings.current
    var ordering by remember { mutableStateOf(false) }
    val modules = statisticsModuleOrder(settings)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SimoSectionLabel(text.text("统计组件"), Modifier.weight(1f))
        SimoPillButton(text.text(if (ordering) "完成" else "排序"), { ordering = !ordering })
    }
    SimoGroupedCard {
        modules.forEachIndexed { index, module ->
            SimoActionRow(text.text(module.title), trailing = {
                if (ordering) CollectionOrderHandle(index, modules.size) { offset ->
                    onSettingChanged("stats.widgets.order", JSONArray(modules.moving(index, offset).map { it.key }).toString())
                } else if (module.pinned) SimoControlText(text.text("常驻"), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                else SimoSwitch(settings["stats.widgets.${module.key}"] != "false", { onSettingChanged("stats.widgets.${module.key}", it.toString()) }, label = text.text(module.title))
            })
            if (index < modules.lastIndex) SimoSeparator(Modifier.padding(start = 16.dp))
        }
    }
    SimoText(text.text("统计页可长按组件拖到其他组件调整顺序；点「排序」后也可在此调整。概览和收听排行常驻。"),
        style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
}
