package io.github.reyanna.simo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.core.*
import io.github.reyanna.simo.data.TrackRecord
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import io.github.reyanna.simo.ui.screens.*

@Composable
internal fun ScriptOrderBadge(position: Int) {
    val colors = SimoTheme.colors
    Box(Modifier.defaultMinSize(28.dp, 28.dp).then(if (position < 0) Modifier.border(1.dp, colors.secondary, CircleShape)
        else Modifier.background(colors.accent, CircleShape)), contentAlignment = Alignment.Center) {
        if (position >= 0) SimoControlText((position + 1).toString(), Modifier.padding(horizontal = 4.dp), color = colors.onAccent)
    }
}

@Composable
internal fun ScriptBatchPage(names: List<String>, files: List<List<ScriptImportAssignment>>, tracks: List<TrackRecord>,
                            cancel: () -> Unit, apply: (List<List<ScriptImportAssignment>>) -> Unit) {
    val t = LocalStrings.current
    val order = remember(files) { BatchScriptOrder(files) }
    var selected by remember(order) { mutableStateOf(emptyList<Long?>()) }
    var confirm by remember { mutableStateOf(false) }
    val current = order.steps.getOrNull(selected.size)
    BackHandler { if (confirm) confirm = false else cancel() }
    SimoPage {
        Column(Modifier.fillMaxSize()) {
            CallEditorNavigation(t.text("按顺序点选音轨"), t.text("应用配对"), enabled = selected.any { it != null },
                onCancel = cancel, onConfirm = { if (current == null) apply(order.apply(selected)) else confirm = true })
            if (current != null) {
                SimoText((selected.size + 1).toString() + "/" + order.steps.size + " · " + names[current.file] + " · " +
                    current.row.section.displayName, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SimoPillButton(t.text("撤销上一步"), { selected = selected.dropLast(1) }, Modifier.weight(1f), enabled = selected.isNotEmpty())
                if (current != null) SimoPillButton(t.text("跳过这段"), {
                    if (selected.size < order.steps.size) selected = selected + listOf<Long?>(null)
                }, Modifier.weight(1f))
            }
            if (current != null) {
                SimoControlText(t.text("不同台本可选同一音轨。圆圈显示最近一次点选的序号。"),
                    Modifier.padding(horizontal = 16.dp), style = SimoTheme.typography.footnote)
                LazyColumn(Modifier.weight(1f)) {
                    items(tracks.size, key = { tracks[it].id }) { index ->
                        val track = tracks[index]
                        val count = selected.count { it == track.id }
                        SimoActionRow(track.relativePath ?: track.fileName, leading = { ScriptOrderBadge(selected.lastIndexOf(track.id)) },
                            trailing = { if (count > 1) SimoText("×" + count) },
                            onClick = if (!order.accepts(selected, track.id)) null else ({
                                if (order.accepts(selected, track.id)) selected = selected + track.id
                            }))
                    }
                }
            } else LazyColumn(Modifier.weight(1f)) {
                items(order.steps.size) { n ->
                    val step = order.steps[n]
                    val target = tracks.find { it.id == selected[n] }
                    SimoActionRow(names[step.file] + " · " + step.row.section.displayName,
                        leading = { ScriptOrderBadge(n) }, subtitle = target?.relativePath ?: target?.fileName ?: t.text("未选音轨"))
                }
            }
        }
        if (confirm) SimoChoiceDialog(t.text("只应用已点选的音轨？"), { confirm = false }) {
            SimoText(t.text("其余段落将留空，可在核对页继续配对。已导入的台本不受影响。"), Modifier.padding(16.dp))
            ChoiceRow(t.text("继续配对")) { confirm = false }
            ChoiceRow(t.text("应用配对")) { apply(order.apply(selected)) }
        }
    }
}

@Composable
internal fun ScriptVersionsDialog(names: List<String>, choices: List<List<ScriptImportAssignment>>, tracks: List<TrackRecord>,
                                 cancel: () -> Unit, apply: (List<List<ScriptImportAssignment>>) -> Unit) {
    val t = LocalStrings.current
    var selected by remember(choices) { mutableStateOf(emptySet<Pair<Int, Long>>()) }
    val keys = choices.flatMapIndexed { index, file -> file.mapNotNull { row -> row.trackId?.let { index to it } } }.toSet()
    SimoChoiceDialog(t.text("共用台本文字"), cancel, detent = SimoSheetDetent.Large) {
        SimoText(t.text("请确认这些版本的台词相同。只共用文字和译文，不沿用时间轴。"), Modifier.padding(16.dp))
        SimoPillButton(t.text("应用配对"), {
            apply(choices.mapIndexed { file, list -> list.filter { row -> row.trackId?.let { (file to it) in selected } == true } })
        }, Modifier.padding(12.dp), enabled = selected.isNotEmpty())
        ChoiceRow(t.text(if (selected == keys) "取消全选" else "全选")) { selected = if (selected == keys) emptySet() else keys }
        choices.forEachIndexed { index, file ->
            file.forEach { row ->
                val track = tracks.firstOrNull { it.id == row.trackId } ?: return@forEach
                val key = index to track.id
                ChoiceRow(names[index] + " · " + row.section.displayName + "\n" + (track.relativePath ?: track.fileName), key in selected) {
                    selected = if (key in selected) selected - key else selected + key
                }
            }
        }
    }
}
