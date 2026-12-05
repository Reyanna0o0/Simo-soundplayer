@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.*
import org.json.JSONObject
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

fun clockTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}

@Composable
fun PlayerIcon(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
               tint: Color = SimoTheme.colors.iconTint, iconSize: Dp = 25.dp) {
    Box(modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, description, Modifier.size(iconSize), tint = tint)
    }
}

@Composable
fun MiniPlayer(state: PlaybackSnapshot, cover: Any?, onOpen: () -> Unit, onQueue: () -> Unit = onOpen) {
    if (state.current == null) return
    val colors = SimoTheme.colors
    val purple = SimoTheme.palette == AppPalette.purple
    val titleLines = if (SimoDynamicType.isAccessibility) 2 else 1
    val surface = if (purple) Modifier.background(Brush.horizontalGradient(SimoGradientColors.purpleMini)) else Modifier.background(colors.groupedCard)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(28.dp)).then(surface).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(onClick = onOpen).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(cover, Modifier.size(48.dp, 36.dp).clip(RoundedCornerShape(5.dp)), ContentScale.Crop)
            Column(Modifier.weight(1f).padding(start = 10.dp).testTag("miniPlayerTitles"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SimoControlText(state.current!!.trackTitle, style = SimoTheme.typography.body.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                SimoControlText(state.current!!.workTitle, style = SimoTheme.typography.caption, color = colors.secondary, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(colors.secondary.copy(alpha = .17f))) {
                    Box(Modifier.fillMaxWidth(if (state.durationMs > 0) (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f).fillMaxHeight().background(if (purple) SimoGradientColors.purplePlaybackIndicator else colors.iconTint))
                }
            }
            }
            PlayerIcon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, LocalStrings.current.text(if (state.playing) "暂停" else "播放"), { PlaybackRuntime.toggle() })
            PlayerIcon(Icons.AutoMirrored.Filled.QueueMusic, LocalStrings.current.text("当前播放队列"), onQueue, Modifier.padding(end = 8.dp))
        }
    }
}

data class PlayerActions(val onClose: () -> Unit, val onCall: () -> Unit, val onSubtitles: () -> Unit,
    val onQueue: () -> Unit, val onAudioSettings: () -> Unit, val onFavorite: () -> Unit,
    val onAddPlaylist: () -> Unit, val onSleep: () -> Unit, val onClip: () -> Unit, val onPip: () -> Unit)

@Composable
fun PlayerScreen(state: PlaybackSnapshot, work: WorkRecord?, cues: List<SubtitleCue>, cover: Any?,
                 mediaPlayer: Player?, actions: PlayerActions, pip: Boolean = false, clipMarkerStart: Long? = null,
                 settings: Map<String, String> = emptyMap(), cueLoading: Boolean = false, cueError: String? = null) {
    val t = LocalStrings.current
    val colors = SimoTheme.colors
    val timedCues = remember(cues) { cues.filter { it.hasTiming }.sortedBy { it.startMs } }
    val currentCue = timedCues.lastOrNull { it.contains(state.positionMs) }
        ?: timedCues.lastOrNull { it.startMs <= state.positionMs } ?: timedCues.firstOrNull()
    val offersSubtitles = state.current?.let { !it.isVideo && (!it.isSavedClip || cues.isNotEmpty()) } == true
    val subtitleSize = settings["subtitle.fullScreen.fontSize"]?.toFloatOrNull()?.coerceIn(12f, 30f) ?: 17f
    if (pip) {
        if (state.current?.isVideo == true) VideoSurface(mediaPlayer, Modifier.fillMaxSize())
        else SubtitlePipContent(state, cues, cover, SubtitlePipPreferences.fromSettings(settings), Modifier.fillMaxSize(),
            freezeWithPip = true, cueLoading = cueLoading, cueError = cueError)
        return
    }
    SimoPage(backdrop = SimoBackdrop.Player) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                PlayerIcon(Icons.Default.KeyboardArrowDown, t.text("收起播放器"), actions.onClose)
                Spacer(Modifier.weight(1f))
                if (state.current?.isSavedClip == false) PlayerIcon(Icons.Default.Call, t.text("模拟通话"), actions.onCall)
                if (offersSubtitles) PlayerIcon(Icons.Default.OpenInFull, t.text("全屏字幕"), actions.onSubtitles)
                if (state.current?.isVideo == true) PlayerIcon(Icons.Default.PictureInPictureAlt, t.text("画中画"), actions.onPip)
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val wide = maxWidth > maxHeight && maxWidth >= 560.dp
                val availableHeight = maxHeight
                @Composable fun Artwork(modifier: Modifier) {
                    if (state.current?.isVideo == true) VideoSurface(mediaPlayer, modifier)
                    else Cover(cover, modifier.graphicsLayer { scaleX = .97f; scaleY = .97f }
                        .shadow(8.dp, RoundedCornerShape(14.dp / .97f)).clip(RoundedCornerShape(14.dp / .97f)), when (work?.playerCoverMode) {
                        PlayerCoverMode.FILL_4_3 -> ContentScale.Crop
                        else -> ContentScale.Fit
                    })
                }
                @Composable fun Heading() {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        SimoControlText(state.current?.trackTitle.orEmpty(), style = SimoTheme.typography.headline, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        SimoControlText(state.current?.workTitle.orEmpty(), Modifier.padding(top = 3.dp), color = colors.secondary, style = SimoTheme.typography.subheadline, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        SimoControlText("${state.index + 1}/${state.queue.size}", Modifier.padding(top = 3.dp), color = colors.secondary, style = SimoTheme.typography.caption2)
                    }
                }
                @Composable fun CompactSubtitle() {
                        if (offersSubtitles) Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = actions.onSubtitles),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (currentCue != null) {
                                if (settings["subtitle.fullScreen.showOriginal"] != "false") SimoText(currentCue.text,
                                    style = SimoTheme.typography.body.copy(fontSize = subtitleSize.sp, fontWeight = FontWeight.SemiBold), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (settings["subtitle.fullScreen.showTranslation"] != "false" && !currentCue.translatedText.isNullOrBlank()) SimoText(currentCue.translatedText,
                                    style = SimoTheme.typography.body.copy(fontSize = (subtitleSize - 2).sp), color = colors.secondary, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            } else {
                                val upcoming = cues.firstOrNull { it.hasTiming && it.startMs > state.positionMs }?.text?.takeIf { settings["subtitle.fullScreen.showOriginal"] != "false" }
                                val hint = upcoming ?: if (cues.any { !it.hasTiming }) t.text("查看台本 · 尚未打轴") else if (cues.isEmpty()) t.text("添加字幕") else ""
                                SimoControlText(hint, style = SimoTheme.typography.subheadline, color = colors.secondary, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        } else Spacer(Modifier.height(0.dp))
                }
                @Composable fun Panel() {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (state.speakerMuted) SimoPillButton(t.text("允许本次外放"), { PlaybackRuntime.allowSpeaker() })
                        if (state.error != null) SimoText(t.text(state.error), color = Color(0xFFB3261E), style = SimoTheme.typography.caption)
                        if (state.buffering) SimoText(state.preparingMessage?.let { t.text(it) } ?: t.text(if (state.current?.isNetworkAudio == true) "正在等待网络数据，可暂停或重新连接" else "正在准备播放…"), color = colors.secondary, style = SimoTheme.typography.caption)
                        if (state.current?.isNetworkAudio == false && state.current?.isVideo == false && state.current?.isSavedClip == false)
                            Row(Modifier.heightIn(min = 44.dp).clickable(enabled = state.durationMs > 0 &&
                                (clipMarkerStart?.let { state.positionMs > it } ?: (state.positionMs < state.durationMs)), onClick = actions.onClip).padding(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ContentCut, null, Modifier.size(18.dp), tint = colors.iconTint)
                                SimoControlText(t.text(if (clipMarkerStart == null) "标记起点" else "标记终点") + (clipMarkerStart?.let { " · ${clockTime(it)}" } ?: ""),
                                    style = SimoTheme.typography.subheadline, color = colors.iconTint)
                            }
                        SeekBar(state)
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(36.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                            PlayerIcon(Icons.Default.FastRewind, t.text("上一首"), { PlaybackRuntime.previous() }, iconSize = 32.dp)
                            val purple = SimoTheme.palette == AppPalette.purple
                            Box(Modifier.size(64.dp).clip(CircleShape).background(if (purple) SimoGradientColors.purplePlayerButton else colors.iconTint).clickable { PlaybackRuntime.toggle() }, contentAlignment = Alignment.Center) {
                                Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, t.text(if (state.playing) "暂停" else "播放"), Modifier.size(40.dp), tint = if (purple) colors.iconTint else colors.onAccent)
                            }
                            PlayerIcon(Icons.Default.FastForward, t.text("下一首"), { PlaybackRuntime.next() }, iconSize = 32.dp)
                        }
                        PlayerOptionsLayout(6, Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 14.dp).testTag("playerOptions")) { index, itemModifier ->
                            val buttonModifier = itemModifier.testTag("playerOption$index")
                            when (index) {
                            0 -> TextIconButton(Icons.Default.Speed, "${state.speed}×", actions.onAudioSettings, buttonModifier)
                            1 -> TextIconButton(Icons.Default.PlaylistAdd, t.text("加入列表"), actions.onAddPlaylist, buttonModifier)
                            2 -> TextIconButton(Icons.Default.Bedtime, t.text("定时"), actions.onSleep, buttonModifier)
                            3 -> TextIconButton(if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                t.text(when(state.repeatMode) { Player.REPEAT_MODE_ONE -> "单曲循环"; Player.REPEAT_MODE_ALL -> "列表循环"; else -> "不重复" }),
                                { PlaybackRuntime.repeat((state.repeatMode + 1) % 3) }, buttonModifier)
                            4 -> TextIconButton(if (work?.favorite == true) Icons.Default.Favorite else Icons.Default.FavoriteBorder, t.text("收藏"), actions.onFavorite, buttonModifier)
                            else -> TextIconButton(Icons.AutoMirrored.Filled.QueueMusic, t.text("队列"), actions.onQueue, buttonModifier)
                            }
                        }
                        if (state.current?.isNetworkAudio == true) SimoPillButton(t.text("重新连接并恢复位置"), { PlaybackRuntime.reconnect() })
                    }
                }
                if (wide) Row(Modifier.fillMaxSize().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(Modifier.weight(1f).fillMaxHeight().padding(end = 24.dp))
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Heading(); CompactSubtitle(); Panel() }
                } else Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), contentAlignment = Alignment.TopCenter) {
                    PortraitPlayerLayout((availableHeight - 16.dp).coerceAtLeast(0.dp), Modifier.widthIn(max = 660.dp).fillMaxWidth()) {
                        Box(Modifier.offset(y = (-4).dp)) { Heading() }
                        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).offset(y = (-8).dp), contentAlignment = Alignment.Center) {
                            Artwork(Modifier.widthIn(max = 500.dp).fillMaxWidth().height(minOf(400.dp, availableHeight * .38f)))
                        }
                        Box(Modifier.offset(y = (-8).dp)) { CompactSubtitle() }
                        Panel()
                    }
                }
            }
        }
    }
}

/** iOS PortraitPlayerLayout: title and subtitles each receive half the remaining height. */
@Composable
private fun PortraitPlayerLayout(minimumHeight: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        require(measurables.size == 4)
        val children = measurables.map { it.measure(Constraints(minWidth = constraints.maxWidth, maxWidth = constraints.maxWidth, maxHeight = Constraints.Infinity)) }
        val total = children.sumOf { it.height }
        val height = constraints.constrainHeight(maxOf(minimumHeight.roundToPx(), total + 24.dp.roundToPx()))
        val breathingRoom = (height - total).coerceAtLeast(0) / 2f
        val titleRegion = children[0].height + breathingRoom
        val subtitleRegion = children[2].height + breathingRoom
        val positions = listOf(breathingRoom / 2f, titleRegion,
            titleRegion + children[1].height + breathingRoom / 2f,
            titleRegion + children[1].height + subtitleRegion)
        layout(constraints.maxWidth, height) {
            children.forEachIndexed { index, child -> child.placeRelative(0, positions[index].roundToInt()) }
        }
    }
}

@Composable fun Cover(model: Any?, modifier: Modifier, scale: ContentScale = ContentScale.Fit) {
    if (model == null) Box(modifier.background(SimoTheme.colors.surface), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.MusicNote, null, Modifier.size(40.dp), tint = SimoTheme.colors.iconTint)
    } else AsyncImage(model, null, modifier, contentScale = scale)
}

@Composable fun VideoSurface(player: Player?, modifier: Modifier) {
    AndroidView(factory = { PlayerView(it).apply { useController = false; this.player = player } },
        update = { it.player = player }, modifier = modifier, onRelease = { it.player = null })
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable fun SeekBar(state: PlaybackSnapshot) {
    var draft by remember(state.current?.occurrenceId) { mutableStateOf<Float?>(null) }
    val colors = SimoTheme.colors
    val position = draft ?: state.positionMs.toFloat().coerceAtMost(state.durationMs.toFloat())
    val fraction = (position / maxOf(1f, state.durationMs.toFloat())).coerceIn(0f, 1f)
    val activeColor = if (SimoTheme.palette == AppPalette.purple) SimoGradientColors.purplePlaybackIndicator else colors.iconTint
    Slider(value = position,
        onValueChange = { draft = it }, valueRange = 0f..maxOf(1f, state.durationMs.toFloat()),
        enabled = state.durationMs > 0, onValueChangeFinished = { draft?.let { PlaybackRuntime.seek(it.toLong()) }; draft = null },
        thumb = { Box(Modifier.size(36.dp, 24.dp).shadow(3.dp, RoundedCornerShape(14.dp)).background(Color.White, RoundedCornerShape(14.dp))) },
        track = {
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(colors.separator)) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(activeColor))
            }
        })
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        SimoControlText(clockTime(draft?.toLong() ?: state.positionMs), color = colors.secondary, style = SimoTheme.typography.caption)
        Spacer(Modifier.weight(1f)); SimoControlText(clockTime(state.durationMs), color = colors.secondary, style = SimoTheme.typography.caption)
    }
}

@Composable fun TextIconButton(icon: ImageVector, label: String, action: () -> Unit, modifier: Modifier = Modifier, tint: Color = SimoTheme.colors.ink) {
    val expands = SimoDynamicType.isAccessibility
    Column(modifier.heightIn(min = 44.dp).clickable(onClick = action).padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(25.dp), tint = tint)
        SimoControlText(label, Modifier.padding(top = 4.dp), color = tint, style = SimoTheme.typography.caption,
            maxLines = if (expands) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** Mirrors PlayerOptionsRow: only accessibility sizes use two columns. */
@Composable
fun PlayerOptionsLayout(count: Int, modifier: Modifier = Modifier, content: @Composable (Int, Modifier) -> Unit) {
    if (SimoDynamicType.isAccessibility) Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (start in 0 until count step 2) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            content(start, Modifier.weight(1f))
            if (start + 1 < count) content(start + 1, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
        }
    } else Row(modifier, horizontalArrangement = Arrangement.SpaceBetween) {
        repeat(count) { content(it, Modifier.weight(1f)) }
    }
}

/** The landscape branch of iOS SubtitleReaderLayout, in density-independent points. */
internal data class SubtitleLandscapeLayout(val width: Float, val value: Float) {
    private val legacy = minOf(width * .47f + 8, (width - 324).coerceAtLeast(0f))
    val maximum = maxOf(legacy, width - minOf(324f, width))
    val standard = maxOf(minOf(60f, legacy), minOf(legacy, maximum - 20))
    val minimum = minOf(standard, 60f)
    private val normalized = value.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
    val boundary = standard + normalized * if (normalized >= 0) maximum - standard else standard - minimum
    val framingFraction = normalized.coerceAtLeast(0f)

    fun valueAt(position: Float): Float {
        val delta = position - standard
        val travel = if (delta >= 0) maximum - standard else standard - minimum
        return if (travel > 0) (delta / travel).coerceIn(-1f, 1f) else 0f
    }
}

@Composable
private fun SubtitleLandscapeBackdrop(cover: Any?, layout: SubtitleLandscapeLayout, height: Dp) {
    val amount = layout.framingFraction
    val left = 16 * amount
    val top = 52 * amount
    val margin = 22 * amount
    val width = (layout.boundary - 8 - left - margin).coerceAtLeast(1f)
    val imageHeight = (height.value - top - 16 * amount).coerceAtLeast(1f)
    val end = width / (width + margin)
    val scale = remember(amount) { object : ContentScale {
        override fun computeScaleFactor(srcSize: Size, dstSize: Size): ScaleFactor {
            if (srcSize.width <= 0 || srcSize.height <= 0) return ScaleFactor(1f, 1f)
            val x = dstSize.width / srcSize.width
            val y = dstSize.height / srcSize.height
            val fill = maxOf(x, y)
            val factor = fill + (minOf(x, y) - fill) * amount
            return ScaleFactor(factor, factor)
        }
    } }
    Cover(cover, Modifier.fillMaxSize().blur(32.dp), ContentScale.Crop)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
        0f to Color.Black.copy(alpha = .34f), .24f to Color.Black.copy(alpha = .39f),
        .46f to Color.Black.copy(alpha = .62f), .68f to Color.Black.copy(alpha = .77f), 1f to Color.Black.copy(alpha = .80f))))
    Box(Modifier.offset(left.dp, top.dp).size((width + margin).dp, imageHeight.dp)
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(Brush.horizontalGradient(
                (.72f + (end - .72f) * amount) to Color.White,
                (.79f + (end + (1 - end) * .25f - .79f) * amount) to Color.White.copy(alpha = .90f),
                (.86f + (end + (1 - end) * .50f - .86f) * amount) to Color.White.copy(alpha = .50f),
                (.94f + (end + (1 - end) * .80f - .94f) * amount) to Color.White.copy(alpha = .10f),
                1f to Color.Transparent), blendMode = BlendMode.DstIn)
        }) { Cover(cover, Modifier.size(width.dp, imageHeight.dp), scale) }
}

@Composable
fun SubtitleScreen(state: PlaybackSnapshot, cues: List<SubtitleCue>, cover: Any?, onClose: () -> Unit,
    onEdit: (SubtitleCue) -> Unit, onStyle: () -> Unit, onPip: () -> Unit,
    repository: SimoRepository, settings: Map<String, String>, onManage: () -> Unit,
    onClipRange: ((Long, Long) -> Unit)? = null) {
    val t = LocalStrings.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val currentIndex = cues.indexOfLast { it.contains(state.positionMs) }
    val hasTiming = cues.any { it.hasTiming }
    val editable = state.current?.isSavedClip != true
    var follow by remember { mutableStateOf(settings["subtitle.followPlayback"] != "false") }
    var menu by remember { mutableStateOf(false) }
    var clipFrom by remember(state.current?.occurrenceId) { mutableStateOf<Int?>(null) }
    var clipThrough by remember(state.current?.occurrenceId) { mutableStateOf<Int?>(null) }
    var clipBoundary by remember(state.current?.occurrenceId) { mutableStateOf<String?>(null) }
    var boundaryY by remember { mutableFloatStateOf(0f) }
    var fraction by remember { mutableFloatStateOf(.34f) }
    var landscapeDivision by remember { mutableFloatStateOf(0f) }
    var resizingReader by remember { mutableStateOf(false) }
    var resizeAnchor by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    var activeSource by remember { mutableStateOf<Long?>(null) }
    var restored by remember(state.current?.mediaRef) { mutableStateOf(false) }
    val fontSize = settings["subtitle.fullScreen.fontSize"]?.toFloatOrNull()?.coerceIn(12f, 30f) ?: 17f
    val showOriginal = settings["subtitle.fullScreen.showOriginal"] != "false"
    val showTranslation = settings["subtitle.fullScreen.showTranslation"] != "false"
    LaunchedEffect(state.current?.mediaRef, cues.firstOrNull()?.identity) {
        if (cues.isEmpty()) return@LaunchedEffect
        restored = false
        activeSource = state.current?.takeIf { it.mediaRef is MediaRef.Track }?.let { repository.subtitleTracks(it.trackId).firstOrNull { source -> source.isActive }?.id }
        activeSource?.let { id -> repository.subtitleReadingPosition(id)?.let { payload -> runCatching {
            val saved = JSONObject(payload); fraction = saved.optDouble("divider", .34).toFloat().coerceIn(.1f, .7f)
            landscapeDivision = saved.optDouble("landscapeDivider", 0.0).toFloat().coerceIn(-1f, 1f)
            if (!hasTiming || !follow) list.scrollToItem(saved.optInt("index").coerceIn(0, (cues.size - 1).coerceAtLeast(0)), saved.optInt("offset").coerceAtLeast(0))
        } } }
        restored = true
    }
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false } }
    LaunchedEffect(activeSource, restored) { if (restored) snapshotFlow {
        if (resizingReader) null else Triple(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, fraction to landscapeDivision)
    }.collectLatest { position ->
        if (position == null) return@collectLatest
        val (index, offset, dividers) = position
        kotlinx.coroutines.delay(350); activeSource?.let { repository.saveSubtitleReadingPosition(it, JSONObject().put("index", index).put("offset", offset)
            .put("divider", dividers.first).put("landscapeDivider", dividers.second).toString()) }
    } }
    LaunchedEffect(currentIndex, follow, restored, hasTiming, resizingReader) { if (restored && hasTiming && follow && !resizingReader && clipFrom == null && currentIndex >= 0 && !list.isScrollInProgress) list.animateScrollToItem((currentIndex - 1).coerceAtLeast(0)) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF292727))) {
        val availableHeight = maxHeight
        val density = LocalDensity.current
        val screenHeight = with(density) { maxHeight.toPx() }
        val landscape = maxWidth > maxHeight && maxWidth >= 560.dp
        val landscapeLayout = SubtitleLandscapeLayout(maxWidth.value, landscapeDivision)
        val latestLandscapeLayout by rememberUpdatedState(landscapeLayout)
        LaunchedEffect(landscape) { resizingReader = false; resizeAnchor = null }
        if (landscape) SubtitleLandscapeBackdrop(cover, landscapeLayout, maxHeight)
        else {
            Cover(cover, Modifier.fillMaxWidth().height(maxHeight * (fraction + .12f)), ContentScale.Crop)
            Box(Modifier.fillMaxWidth().height(maxHeight * (fraction + .14f)).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xFF292727)), startY = screenHeight * .2f)))
        }
        Column(Modifier.fillMaxSize().padding(start = if (landscape) landscapeLayout.boundary.dp else 0.dp).testTag("subtitleReaderPane")) {
            if (!landscape) {
            Row(Modifier.fillMaxWidth().padding(12.dp)) {
                PlayerIcon(Icons.Default.ArrowBack, t.text("返回"), onClose, tint = Color.White)
                Spacer(Modifier.weight(1f))
                PlayerIcon(Icons.Default.MoreHoriz, t.text("更多"), { menu = true }, tint = Color.White)
                PlayerIcon(Icons.Default.PictureInPictureAlt, t.text("字幕浮窗"), onPip, tint = Color.White)
            }
            Spacer(Modifier.height((availableHeight * fraction - 68.dp).coerceAtLeast(0.dp)))
            Box(Modifier.fillMaxWidth().height(20.dp).pointerInput(screenHeight) {
                detectVerticalDragGestures { change, amount -> change.consume(); fraction = (fraction + amount / screenHeight).coerceIn(.1f, .7f) }
            }, contentAlignment = Alignment.Center) { Box(Modifier.size(110.dp, 4.dp).clip(CircleShape).background(Color.White.copy(alpha = .22f))) }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val density = LocalDensity.current
            val viewportHeight = with(density) { maxHeight.toPx() }
            val halfHandle = with(density) { 22.dp.toPx() }
            fun updateBoundary(y: Float) {
                val boundary = clipBoundary ?: return
                val layout = list.layoutInfo
                val candidate = layout.visibleItemsInfo.filter { cues.getOrNull(it.index)?.hasTiming == true }
                    .minByOrNull { kotlin.math.abs(it.offset - layout.viewportStartOffset + it.size / 2f - y) }?.index ?: return
                if (boundary == "start" && candidate <= (clipThrough ?: candidate)) clipFrom = candidate
                if (boundary == "end" && candidate >= (clipFrom ?: candidate)) clipThrough = candidate
            }
            LaunchedEffect(clipBoundary) {
                while (isActive && clipBoundary != null) {
                    val speed = when { boundaryY < halfHandle * 2 -> -12f; boundaryY > viewportHeight - halfHandle * 2 -> 12f; else -> 0f }
                    if (speed != 0f) { list.scrollBy(speed); updateBoundary(boundaryY) }
                    kotlinx.coroutines.delay(33)
                }
            }
            LazyColumn(Modifier.fillMaxSize().testTag("subtitleCues"), state = list, userScrollEnabled = clipBoundary == null && !resizingReader,
                contentPadding = PaddingValues(horizontal = if (landscape) 8.dp else 24.dp, vertical = 10.dp)) {
                itemsIndexed(cues, key = { _, cue -> cue.identity }) { index, cue ->
                    val selected = clipFrom?.let { index in it..(clipThrough ?: it) } == true
                    val isCurrent = index == currentIndex
                    val opacity = if (!cue.hasTiming) .85f else if (selected || isCurrent) 1f else if (kotlin.math.abs(index - currentIndex) < 2) .77f else .56f
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (selected) Color(0xFFDCC6F4).copy(alpha = .13f) else if (isCurrent) Color.White.copy(alpha = .05f) else Color.Transparent)
                        .padding(vertical = 11.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProvideSimoControlScale(maxScale = 1f) {
                            SimoText(if (cue.hasTiming) clockTime(cue.startMs) else "", Modifier.width(40.dp).clearAndSetSemantics { }, color = Color.White.copy(alpha = .55f),
                                style = SimoTheme.typography.caption.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace), maxLines = 1)
                        }
                        Column(Modifier.weight(1f).combinedClickable(onClick = {
                            val from = clipFrom
                            if (from != null) { if (index >= from && cue.hasTiming) clipThrough = index }
                            else if (cue.hasTiming) { PlaybackRuntime.seek(cue.startMs); follow = true }
                        }, onLongClick = { if (editable) onEdit(cue) }), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (showOriginal || (!cue.hasTiming && cue.translatedText.isNullOrBlank())) SimoText(cue.text, color = Color.White.copy(alpha = opacity),
                                style = SimoTheme.typography.body.copy(fontSize = (fontSize + 3).sp, fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold))
                            if (showTranslation && !cue.translatedText.isNullOrBlank()) SimoText(cue.translatedText, color = Color.White.copy(alpha = opacity),
                                style = SimoTheme.typography.body.copy(fontSize = fontSize.sp, fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal))
                        }
                        Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                            if (isCurrent && clipFrom == null && onClipRange != null && cue.hasTiming && state.current?.isNetworkAudio == false && !state.current!!.isSavedClip && !state.current!!.isVideo)
                                PlayerIcon(Icons.Default.ContentCut, t.text("从第 {#0} 句开始摘取", index + 1), { clipFrom = index; clipThrough = index; follow = false }, tint = Color.White.copy(alpha = .6f))
                        }
                    }
                }
            }
            if (clipFrom != null) listOf("start", "end").forEach { boundary ->
                val index = if (boundary == "start") clipFrom!! else clipThrough ?: clipFrom!!
                val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                val desired = row?.let { it.offset - list.layoutInfo.viewportStartOffset + if (boundary == "start") 0f else it.size.toFloat() }
                    ?: if (index < list.firstVisibleItemIndex) 0f else viewportHeight
                val centerY = desired.coerceIn(halfHandle, (viewportHeight - halfHandle).coerceAtLeast(halfHandle))
                val latestCenterY by rememberUpdatedState(centerY)
                Row(Modifier.fillMaxWidth().offset { IntOffset(0, (centerY - halfHandle).roundToInt()) }.height(44.dp).padding(horizontal = if (landscape) 8.dp else 24.dp)
                    .pointerInput(boundary, viewportHeight) {
                        detectVerticalDragGestures(onDragStart = { clipBoundary = boundary; boundaryY = latestCenterY }, onDragEnd = { clipBoundary = null }, onDragCancel = { clipBoundary = null }) { change, amount ->
                            change.consume(); boundaryY = (boundaryY + amount).coerceIn(0f, viewportHeight); updateBoundary(boundaryY)
                        }
                    }, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(1.dp).background(Color(0xFFDCC6F4)))
                    SimoControlText("≡", Modifier.padding(horizontal = 12.dp).background(Color(0xFF46374F)), color = Color(0xFFDCC6F4))
                    Box(Modifier.weight(1f).height(1.dp).background(Color(0xFFDCC6F4)))
                }
            }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = if (landscape) 6.dp else 20.dp, vertical = if (landscape) 6.dp else 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                PlayerIcon(Icons.Default.FormatSize, t.text("字幕样式"), onStyle, tint = Color.White)
                PlayerIcon(Icons.Default.FastRewind, t.text("上一首"), { PlaybackRuntime.previous() }, tint = Color.White)
                PlayerIcon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, t.text("播放"), { PlaybackRuntime.toggle() }, Modifier.size(58.dp).background(Color(0xFFDCC6F4), CircleShape), Color(0xFF362346))
                PlayerIcon(Icons.Default.FastForward, t.text("下一首"), { PlaybackRuntime.next() }, tint = Color.White)
                PlayerIcon(if (hasTiming) Icons.Default.MyLocation else Icons.Default.VerticalAlignTop, t.text(if (hasTiming) "回到当前句" else "从头阅读"), {
                    if (hasTiming) follow = true else scope.launch { list.animateScrollToItem(0) }
                }, tint = Color.White)
                if (landscape) PlayerIcon(Icons.Default.MoreHoriz, t.text("更多"), { menu = true }, tint = Color.White)
            }
            if (clipFrom != null) FlowRow(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SimoPillButton(t.text("取消"), { clipBoundary = null; clipFrom = null; clipThrough = null })
                SimoPillButton(t.text("保存摘选"), {
                    val first = cues.getOrNull(clipFrom!!); val last = cues.getOrNull(clipThrough ?: clipFrom!!)
                    if (first != null && last != null && last.endMs > first.startMs) onClipRange?.invoke(first.startMs, last.endMs)
                    clipBoundary = null; clipFrom = null; clipThrough = null
                })
            }
        }
        if (landscape) {
            PlayerIcon(Icons.Default.ArrowBack, t.text("返回"), onClose, Modifier.padding(start = 12.dp, top = 4.dp), tint = Color.White)
            fun beginResize() {
                val anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex }
                resizeAnchor = list.firstVisibleItemIndex to (list.firstVisibleItemScrollOffset.toFloat() / (anchor?.size ?: 1).coerceAtLeast(1))
                resizingReader = true
                scope.launch { list.stopScroll() }
            }
            fun finishResize() {
                val anchor = resizeAnchor
                resizeAnchor = null
                if ((!hasTiming || !follow) && anchor != null) scope.launch {
                    withFrameNanos { }
                    val height = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchor.first }?.size
                    if (height != null) list.scrollToItem(anchor.first, (height * anchor.second).roundToInt().coerceAtLeast(0))
                    resizingReader = false
                } else resizingReader = false
            }
            Box(Modifier.offset(x = (landscapeLayout.boundary - 26).dp, y = maxHeight / 2 - 46.dp).size(44.dp, 92.dp)
                .testTag("subtitleDivider")
                .semantics {
                    contentDescription = t.text("封面与台词分界")
                    progressBarRangeInfo = ProgressBarRangeInfo((landscapeDivision + 1) * 50, 0f..100f)
                    setProgress { value -> beginResize(); landscapeDivision = (value / 50 - 1).coerceIn(-1f, 1f); finishResize(); true }
                }
                .pointerInput(maxWidth, density.density) {
                    var start = 0f
                    var movement = 0f
                    detectHorizontalDragGestures(onDragStart = { start = latestLandscapeLayout.boundary; movement = 0f; beginResize() },
                        onDragEnd = { finishResize() }, onDragCancel = { finishResize() }) { change, amount ->
                        change.consume(); movement += amount / density.density
                        landscapeDivision = latestLandscapeLayout.valueAt(start + movement)
                    }
                }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(4.dp, 60.dp).shadow(3.dp, CircleShape).clip(CircleShape).background(Color.White.copy(alpha = .75f)))
            }
        }
        if (menu) SimoChoiceDialog(t.text("更多"), { menu = false }) {
            if (editable && cues.isNotEmpty()) ChoiceRow(t.text(if (hasTiming) "编辑字幕与时间轴" else "编辑字幕")) {
                menu = false; onEdit(cues[(if (hasTiming && currentIndex >= 0) currentIndex else list.firstVisibleItemIndex).coerceIn(0, cues.lastIndex)])
            }
            if (hasTiming) ChoiceRow(t.text("跟随播放位置"), follow) { follow = !follow; scope.launch { repository.setPreference("subtitle.followPlayback", follow.toString()) } }
            else ChoiceRow(t.text("从头阅读")) { menu = false; scope.launch { list.scrollToItem(0) } }
            ChoiceRow(t.text("字幕样式")) { menu = false; onStyle() }
            ChoiceRow(t.text("字幕浮窗")) { menu = false; onPip() }
            ChoiceRow(t.text(if (state.current?.mediaRef is MediaRef.Clip) "导出摘选字幕" else "字幕与版本")) { menu = false; onManage() }
        }
    }
}
