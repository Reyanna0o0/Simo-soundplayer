package io.github.reyanna.simo.ui.screens

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.data.SubtitleCue
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

data class SubtitlePipPreferences(
    val mode: String = "bilingual", val fontSize: Int = 24, val theme: String = "black",
    val background: String = "cover", val layout: String = "medium",
) {
    val frameWidth get() = 720
    val frameHeight get() = when (layout) { "small" -> 180; "large" -> 480; else -> 300 }
    // Android limits the standard system window to 2.39:1. The content canvas keeps
    // the original proportions and is letterboxed, never cropped or squashed.
    val requestWidth get() = if (frameWidth.toFloat() / frameHeight > 2.39f) 239 else frameWidth
    val requestHeight get() = if (frameWidth.toFloat() / frameHeight > 2.39f) 100 else frameHeight
    fun serialized(): String = JSONObject().put("mode", mode).put("fontSize", fontSize).put("theme", theme)
        .put("background", background).put("layout", layout).toString()
    companion object {
        const val preferenceKey = "subtitle.pip.preferences"
        fun fromSettings(settings: Map<String, String>): SubtitlePipPreferences = runCatching {
            val json = JSONObject(settings[preferenceKey] ?: "{}")
            fun choice(key: String, values: Set<String>, fallback: String) = json.optString(key).takeIf { it in values } ?: fallback
            SubtitlePipPreferences(choice("mode", setOf("bilingual", "original", "translation"), "bilingual"),
                json.optInt("fontSize", 24).coerceIn(16, 38), choice("theme", setOf("black", "white"), "black"),
                choice("background", setOf("cover", "solid"), "cover"), choice("layout", setOf("small", "medium", "large"), "medium"))
        }.getOrDefault(SubtitlePipPreferences())
    }
}

/** PiP pause is intentionally independent of the audio service. */
object SubtitlePipRuntime {
    private val mutablePaused = MutableStateFlow(false)
    val paused = mutablePaused.asStateFlow()
    fun setPaused(value: Boolean) { mutablePaused.value = value }
}

internal enum class SubtitlePipContentStatus(val messageKey: String?) {
    Loading("正在读取字幕…"), Error("字幕暂不可用\n请回 App 查看字幕状态"),
    Empty("当前曲目没有可显示的字幕"), Untimed("台本未打轴，请在 App 内阅读"), Ready(null)
}

internal fun subtitlePipContentStatus(cues: List<SubtitleCue>, loading: Boolean, error: String?): SubtitlePipContentStatus = when {
    loading -> SubtitlePipContentStatus.Loading
    !error.isNullOrBlank() && error != "没有字幕" -> SubtitlePipContentStatus.Error
    cues.isEmpty() -> SubtitlePipContentStatus.Empty
    cues.none { it.hasTiming } -> SubtitlePipContentStatus.Untimed
    else -> SubtitlePipContentStatus.Ready
}

@Composable
fun SubtitlePipSettingsPanel(state: PlaybackSnapshot, cues: List<SubtitleCue>, cover: Any?, settings: Map<String, String>,
    onPreference: (String, String) -> Unit, onStart: (SubtitlePipPreferences) -> Unit,
    cueLoading: Boolean = false, cueError: String? = null) {
    val text = LocalStrings.current
    // Keep the local draft authoritative while persistence catches up with slider input.
    var options by remember { mutableStateOf(SubtitlePipPreferences.fromSettings(settings)) }
    fun update(next: SubtitlePipPreferences) { options = next; onPreference(SubtitlePipPreferences.preferenceKey, next.serialized()) }
    Column(Modifier.fillMaxWidth()) {
        SubtitlePipContent(state, cues, cover, options,
            Modifier.fillMaxWidth().heightIn(max = 180.dp).padding(horizontal = 20.dp, vertical = 8.dp).clip(RoundedCornerShape(10.dp)).testTag("subtitlePipPreview"),
            cueLoading = cueLoading, cueError = cueError)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SimoSectionLabel(text.text("显示内容"))
            SegmentedChoices(listOf("bilingual" to text.text("双语"), "original" to text.text("仅原文"), "translation" to text.text("仅译文")), options.mode) { update(options.copy(mode = it)) }
            SimoSectionLabel(text.text("字号"))
            ValueSlider(options.fontSize.toFloat(), 16f..38f, options.fontSize.toString()) { update(options.copy(fontSize = it.roundToInt().coerceIn(16, 38))) }
            SimoSectionLabel(text.text("背景"))
            SegmentedChoices(listOf("cover" to text.text("作品图片"), "solid" to text.text("纯色")), options.background) { update(options.copy(background = it)) }
            SegmentedChoices(listOf("black" to text.text("深色"), "white" to text.text("浅色")), options.theme) { update(options.copy(theme = it)) }
            SimoText(text.text("作品图片会模糊显示；个人音声使用创作者头像，没有图片时使用纯色。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            SimoSectionLabel(text.text("浮窗大小"))
            SegmentedChoices(listOf("small" to text.text("小"), "medium" to text.text("中"), "large" to text.text("大")), options.layout) { update(options.copy(layout = it)) }
            SimoText(text.text("按浮窗高度和字号显示前后字幕，当前字幕高亮；长句不会自动缩小字号。系统控制浮窗外框，较宽内容会保留上下留边。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            SimoPillButton(text.text("开启字幕浮窗"), { onStart(options) }, Modifier.fillMaxWidth())
            SimoText(text.text("关闭浮窗不暂停音频；浮窗播放/暂停只控制字幕显示。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
        }
    }
}

internal data class PipBlock(val text: String, val translated: Boolean, val measured: StaticLayout)
internal data class PipCue(val cue: SubtitleCue, val current: Boolean, val blocks: List<PipBlock>) {
    val height get() = blocks.sumOf { it.measured.height }.toFloat() + max(0, blocks.size - 1) * 6 + 12
}
internal data class PipRow(val cue: PipCue, val y: Float, val heights: List<Float>) {
    val height get() = heights.sum() + max(0, heights.size - 1) * 6 + 12
}
internal data class PipFrame(val header: StaticLayout, val rows: List<PipRow>, val message: StaticLayout?, val footer: StaticLayout?)

/** Uses a fixed 720-point canvas like the original; font size is never reduced to fit. */
@Composable
fun SubtitlePipContent(state: PlaybackSnapshot, cues: List<SubtitleCue>, cover: Any?, preferences: SubtitlePipPreferences,
    modifier: Modifier = Modifier, freezeWithPip: Boolean = false, cueLoading: Boolean = false, cueError: String? = null) {
    val text = LocalStrings.current
    val paused by SubtitlePipRuntime.paused.collectAsState()
    data class FrameSource(val cues: List<SubtitleCue>, val position: Long, val cover: Any?, val loading: Boolean, val error: String?)
    var frozen by remember { mutableStateOf<FrameSource?>(null) }
    val live = FrameSource(cues, state.positionMs, cover, cueLoading, cueError)
    // Snapshot on the pause edge, including track artwork and subtitle identity.
    LaunchedEffect(paused, freezeWithPip) { frozen = if (paused && freezeWithPip) live else null }
    val source = frozen ?: live
    val options = preferences.copy(fontSize = preferences.fontSize.coerceIn(16, 38))
    val timeline = remember(source.cues) { source.cues.filter { it.hasTiming }.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.index }) }
    val current = timeline.lastOrNull { it.contains(source.position) }
    val anchor = current?.let { timeline.indexOf(it) } ?: timeline.indexOfFirst { it.startMs > source.position }.takeIf { it >= 0 } ?: timeline.lastIndex
    val modeTitle = text.text(when (options.mode) { "original" -> "仅原文"; "translation" -> "仅译文"; else -> "双语" })
    val message = subtitlePipContentStatus(source.cues, source.loading, source.error).messageKey?.let { text.text(it) }
    val header = text.text("字幕 · ") + modeTitle + if (message == null && current == null) " · " + text.text("当前时段没有字幕") else ""
    val frame = remember(timeline, current?.identity, anchor, options, header, message, text) {
        buildPipFrame(timeline, current?.identity, anchor, options, header, message,
            text.text("当前字幕没有原文"), text.text("当前字幕没有译文"), text.text("当前字幕没有正文"), text.text("… 内容较长，请在 App 内阅读完整字幕"))
    }
    val background = if (options.theme == "white") Color.White else Color.Black
    val foreground = if (options.theme == "white") android.graphics.Color.BLACK else android.graphics.Color.WHITE
    val description = listOfNotNull(header, message).plus(frame.rows.flatMap { it.cue.blocks.map(PipBlock::text) }).joinToString("\n")
    BoxWithConstraints(modifier.background(background), contentAlignment = Alignment.Center) {
        val ratio = options.frameWidth.toFloat() / options.frameHeight
        val width = if (maxHeight.value.isFinite()) minOf(maxWidth, maxHeight * ratio) else maxWidth
        Box(Modifier.width(width).aspectRatio(ratio).clip(RoundedCornerShape(10.dp))) {
            if (options.background == "cover" && source.cover != null) {
                ObscuredArtwork(source.cover, Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(background.copy(alpha = if (options.theme == "white") .82f else .56f)))
            }
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = description }) {
                drawIntoCanvas { composeCanvas ->
                    val canvas = composeCanvas.nativeCanvas
                    canvas.save(); canvas.scale(size.width / 720f, size.height / options.frameHeight)
                    fun draw(layout: StaticLayout, x: Float, y: Float, alpha: Float = 1f, height: Float = layout.height.toFloat()) {
                        canvas.save(); canvas.translate(x, y); canvas.clipRect(0f, 0f, layout.width.toFloat(), height)
                        layout.paint.color = foreground; layout.paint.alpha = (alpha * 255).roundToInt(); layout.draw(canvas); canvas.restore()
                    }
                    draw(frame.header, 20f, 8f, .7f, 22f)
                    frame.message?.let { draw(it, 30f, 36f + max(0f, (options.frameHeight - 48f - it.height) / 2), height = options.frameHeight - 48f) }
                    frame.rows.forEach { row ->
                        if (row.cue.current) canvas.drawRoundRect(RectF(20f, row.y, 700f, row.y + row.height), 12f, 12f,
                            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = foreground; alpha = if (options.theme == "white") 20 else 31 })
                        var y = row.y + 6
                        row.cue.blocks.forEachIndexed { index, block ->
                            val opacity = if (row.cue.current) { if (block.translated) .9f else 1f } else { if (block.translated) .55f else .65f }
                            val allocated = row.heights[index]
                            val rendered = if (block.measured.height > allocated) pipText(block.text, options.fontSize.toFloat(), 660, row.cue.current, allocated) else block.measured
                            draw(rendered, 30f, y, opacity, allocated); y += allocated + 6
                        }
                    }
                    frame.footer?.let { draw(it, 20f, options.frameHeight - 32f, .75f, 20f) }
                    canvas.restore()
                }
            }
        }
    }
}

private fun pipText(value: String, font: Float, width: Int, current: Boolean = false, maxHeight: Float? = null): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = font; typeface = Typeface.create("sans-serif", if (current) Typeface.BOLD else Typeface.NORMAL) }
    val builder = StaticLayout.Builder.obtain(value, 0, value.length, paint, width)
        .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setLineSpacing(max(2f, font * .12f), 1f)
    if (maxHeight != null) builder.setMaxLines(max(1, (maxHeight / (paint.fontMetrics.descent - paint.fontMetrics.ascent + max(2f, font * .12f))).toInt())).setEllipsize(TextUtils.TruncateAt.END)
    return builder.build()
}

internal fun buildPipFrame(timeline: List<SubtitleCue>, current: String?, anchor: Int, options: SubtitlePipPreferences,
    header: String, message: String?, noOriginal: String, noTranslation: String, noBody: String, longText: String): PipFrame {
    fun measure(cue: SubtitleCue): PipCue {
        val original = cue.text.takeIf(String::isNotBlank); val translation = cue.translatedText?.takeIf(String::isNotBlank)
        val pieces = when (options.mode) {
            "original" -> listOf((original ?: noOriginal) to false)
            "translation" -> listOf((translation ?: noTranslation) to true)
            else -> listOfNotNull(original?.let { it to false }, translation?.let { it to true }).ifEmpty { listOf(noBody to false) }
        }
        return PipCue(cue, cue.identity == current, pieces.map { (value, translated) -> PipBlock(value, translated, pipText(value, options.fontSize.toFloat(), 660, cue.identity == current)) })
    }
    val selected = mutableListOf<PipCue>()
    val bodyHeight = options.frameHeight - 48f
    var allocated: List<Float>? = null
    var footer: StaticLayout? = null
    if (message == null && anchor in timeline.indices) {
        val main = measure(timeline[anchor]); selected += main
        if (main.height > bodyHeight) {
            footer = pipText(longText, 14f, 680)
            val budget = max(1f, bodyHeight - 22 - 12 - max(0, main.blocks.size - 1) * 6)
            val heights = main.blocks.map { it.measured.height.toFloat() }
            allocated = if (heights.size == 1) listOf(budget) else {
                val half = budget / 2
                when { heights[0] <= half -> listOf(heights[0], budget - heights[0]); heights[1] <= half -> listOf(budget - heights[1], heights[1]); else -> listOf(half, half) }
            }
        } else {
            var available = bodyHeight - main.height
            var previous = anchor - 1; var next = anchor + 1
            var back = previous >= 0; var forward = next < timeline.size
            while (back || forward) {
                if (back) { val row = measure(timeline[previous]); if (row.height + 8 <= available) { selected.add(0, row); available -= row.height + 8; previous--; back = previous >= 0 } else back = false }
                if (forward) { val row = measure(timeline[next]); if (row.height + 8 <= available) { selected += row; available -= row.height + 8; next++; forward = next < timeline.size } else forward = false }
            }
        }
    }
    val heights = selected.map { row -> allocated ?: row.blocks.map { it.measured.height.toFloat() } }
    val used = selected.indices.sumOf { index -> (heights[index].sum() + max(0, heights[index].size - 1) * 6 + 12).toDouble() }.toFloat() + max(0, selected.size - 1) * 8
    var y = 36f + max(0f, (bodyHeight - (if (footer == null) 0 else 22) - used) / 2)
    val rows = selected.mapIndexed { index, cue -> PipRow(cue, y, heights[index]).also { y += it.height + 8 } }
    return PipFrame(pipText(header, 16f, 680), rows, message?.let { pipText(it, options.fontSize.toFloat(), 660) }, footer)
}
