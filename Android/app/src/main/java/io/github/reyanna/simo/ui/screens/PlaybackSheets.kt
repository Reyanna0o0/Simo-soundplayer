package io.github.reyanna.simo.ui.screens

import android.os.SystemClock
import android.widget.NumberPicker
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.reyanna.simo.data.QueueItem
import io.github.reyanna.simo.playback.PlaybackRuntime
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.playback.SleepTimer
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme

@Composable
fun PlaybackQueueSheet(playback: PlaybackSnapshot, onDismiss: () -> Unit) {
    val t = LocalStrings.current
    val list = rememberLazyListState()
    var options by remember { mutableStateOf<String?>(null) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    var y by remember { mutableFloatStateOf(0f) }
    val latest by rememberUpdatedState(playback)
    LaunchedEffect(Unit) { if (playback.queue.isNotEmpty()) list.scrollToItem(playback.index.coerceIn(playback.queue.indices)) }
    SimoSheet(onDismiss, detent = SimoSheetDetent.Half) {
        SimoSheetHeader(t.text("当前播放队列"), onDismiss)
        SimoControlText(playback.current?.workTitle.orEmpty(), Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
        LazyColumn(Modifier.weight(1f).testTag("PlaybackQueueList").pointerInput(Unit) {
            detectDragGesturesAfterLongPress(onDragStart = { point ->
                val row = list.layoutInfo.visibleItemsInfo.firstOrNull { point.y >= it.offset && point.y < it.offset + it.size }
                dragging = row?.key as? String; target = dragging; y = point.y
            }, onDrag = { change, amount ->
                if (dragging != null) {
                    change.consume(); y += amount.y
                    target = list.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.key as? String ?: target
                }
            }, onDragEnd = {
                val from = latest.queue.indexOfFirst { it.occurrenceId == dragging }
                val to = latest.queue.indexOfFirst { it.occurrenceId == target }
                if (from >= 0 && to >= 0 && from != to) PlaybackRuntime.moveOccurrence(from, to)
                dragging = null; target = null
            }, onDragCancel = { dragging = null; target = null })
        }, state = list, contentPadding = PaddingValues(horizontal = 16.dp)) {
            items(playback.queue, key = QueueItem::occurrenceId) { item ->
                val index = playback.queue.indexOf(item)
                val actions = buildList {
                    if (index > 0) add(CustomAccessibilityAction(t.text("上移")) { PlaybackRuntime.moveOccurrence(index, index - 1); true })
                    if (index < playback.queue.lastIndex) add(CustomAccessibilityAction(t.text("下移")) { PlaybackRuntime.moveOccurrence(index, index + 1); true })
                    add(CustomAccessibilityAction(t.text("移除")) { PlaybackRuntime.removeOccurrence(item.occurrenceId); true })
                }
                Row(Modifier.fillMaxWidth().background(if (item.occurrenceId == target && dragging != null) SimoTheme.colors.surface else androidx.compose.ui.graphics.Color.Transparent)
                    .semantics { customActions = actions }.clickable { PlaybackRuntime.select(index) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        SimoText(item.trackTitle)
                        SimoText(listOf(item.workTitle, item.fileType.uppercase()).filter(String::isNotBlank).joinToString(" · "),
                            style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                    }
                    if ((playback.sleepTimer as? SleepTimer.EndOfQueueItem)?.occurrenceId == item.occurrenceId)
                        Symbol(Icons.Default.DarkMode, t.text("播完后停止"), Modifier.padding(start = 4.dp).size(18.dp))
                    if (index == playback.index) Symbol(Icons.Default.VolumeUp, t.text("当前音轨"), Modifier.padding(start = 4.dp).size(20.dp))
                    SymbolButton(Icons.Default.DragHandle, t.text("调整顺序")) { options = item.occurrenceId }
                }
                SimoSeparator()
            }
            item(key = "queueFooter") {
                SimoText(t.text("拖动右侧把手调整播放顺序，正在播放的音轨不会从头开始。"),
                    Modifier.padding(vertical = 16.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            }
        }
    }
    options?.let { id ->
        val index = playback.queue.indexOfFirst { it.occurrenceId == id }
        if (index >= 0) SimoChoiceDialog(playback.queue[index].trackTitle, { options = null }) {
            if (index > 0) ChoiceRow(t.text("上移")) { PlaybackRuntime.moveOccurrence(index, index - 1); options = null }
            if (index < playback.queue.lastIndex) ChoiceRow(t.text("下移")) { PlaybackRuntime.moveOccurrence(index, index + 1); options = null }
            ChoiceRow(t.text("移除"), destructive = true) { PlaybackRuntime.removeOccurrence(id); options = null }
        }
    }
}

@Composable
fun SleepTimerSheet(playback: PlaybackSnapshot, onDismiss: () -> Unit) {
    val t = LocalStrings.current
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    var targets by rememberSaveable { mutableStateOf(false) }
    fun duration(value: Int): String = when {
        value < 60 -> t.text("{#0} 分钟", value)
        value % 60 == 0 -> t.text("{#0} 小时", value / 60)
        else -> t.text("{#0} 小时 {#1} 分钟", value / 60, value % 60)
    }
    fun choose(timer: SleepTimer) { PlaybackRuntime.sleep(timer); onDismiss() }
    SimoSheet(onDismiss, detent = SimoSheetDetent.Large) {
        SimoSheetHeader(t.text(if (targets) "播完指定音轨后停止" else "睡眠定时"), if (targets) ({ targets = false }) else onDismiss,
            t.text(if (targets) "返回" else "关闭"))
        if (targets) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp)) {
                items(playback.queue.drop(playback.index), key = QueueItem::occurrenceId) { item ->
                    SimoActionRow(item.trackTitle, subtitle = item.workTitle,
                        onClick = { choose(SleepTimer.EndOfQueueItem(item.occurrenceId)) },
                        trailing = { if (item.occurrenceId == playback.current?.occurrenceId) Symbol(Icons.Default.VolumeUp, t.text("当前音轨")) })
                }
            }
        } else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (playback.sleepTimer != SleepTimer.Off) {
                SimoSectionLabel(t.text("当前定时"))
                SimoGroupedCard {
                    when (val timer = playback.sleepTimer) {
                        is SleepTimer.Deadline -> SimoActionRow(t.text("剩余时间"), subtitle = clockDuration((playback.sleepRemainingSeconds ?: 0) * 1000))
                        is SleepTimer.EndOfTrack -> SimoActionRow(t.text("播完当前音轨就停"))
                        is SleepTimer.EndOfQueueItem -> SimoActionRow(t.text("播完后停止"), subtitle = playback.queue.firstOrNull { it.occurrenceId == timer.occurrenceId }?.trackTitle)
                        SleepTimer.Off -> Unit
                    }
                    ChoiceRow(t.text("取消定时"), destructive = true) { choose(SleepTimer.Off) }
                }
                Spacer(Modifier.height(20.dp))
            }
            SimoGroupedCard {
                SimoActionRow(t.text("播完当前音轨就停"), onClick = playback.current?.let { item -> ({ choose(SleepTimer.EndOfTrack(item.occurrenceId)) }) }, leading = { Symbol(Icons.Default.MusicNote, null) })
                SimoActionRow(t.text("播完指定音轨后停止"), onClick = if (playback.queue.isEmpty()) null else ({ targets = true }), leading = { Symbol(Icons.Default.List, null) }, trailing = { Symbol(Icons.Default.ChevronRight, null) })
            }
            SimoSectionLabel(t.text("按时长停止"))
            SimoGroupedCard {
                val presets = if (SimoDynamicType.isAccessibility) listOf(listOf(15, 30), listOf(45, 60), listOf(120, 360), listOf(720))
                    else listOf(listOf(15, 30, 45, 60), listOf(120, 360, 720))
                presets.forEach { values -> Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    values.forEach { value -> Box(Modifier.weight(1f).heightIn(min = 44.dp).clickable { minutes = value }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        SimoControlText(if (value <= 60) t.text("{#0} 分", value) else duration(value), color = SimoTheme.colors.iconTint, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    } }
                } }
                val labels = remember(t) { Array(720) { duration(it + 1) } }
                val ink = SimoTheme.colors.ink.toArgb()
                val textSize = with(LocalDensity.current) { (17 * minOf(fontScale, SimoDynamicType.controlMaximumScale)).dp.toPx() }
                AndroidView(factory = { context -> NumberPicker(context).apply {
                    minValue = 1; maxValue = 720; displayedValues = labels; wrapSelectorWheel = false
                    descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
                    setOnValueChangedListener { _, _, value -> minutes = value }
                } }, update = { picker ->
                    if (picker.value != minutes) picker.value = minutes
                    picker.textColor = ink; picker.textSize = textSize
                    picker.contentDescription = t.text("分钟")
                }, modifier = Modifier.fillMaxWidth().height(180.dp).testTag("SleepMinutesPicker"))
                SimoSeparator()
                ChoiceRow(t.text("%@后停止", duration(minutes))) { choose(SleepTimer.minutes(minutes, SystemClock.elapsedRealtime())) }
            }
            SimoText(t.text("最多 12 小时；暂停或锁屏时倒计时继续。"), Modifier.padding(top = 10.dp, bottom = 16.dp),
                style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
        }
    }
}
