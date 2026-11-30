package io.github.reyanna.simo.ui.screens

import android.app.Application
import io.github.reyanna.simo.data.SubtitleCue
import io.github.reyanna.simo.data.CueStatus
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubtitlePipLayoutTest {
    private fun cue(index: Int, text: String, translation: String? = null) = SubtitleCue(index, index * 1000L, index * 1000L + 800, text, translation, identity = "cue-$index")
    private fun frame(cues: List<SubtitleCue>, current: String?, anchor: Int, options: SubtitlePipPreferences = SubtitlePipPreferences()) =
        buildPipFrame(cues, current, anchor, options, "字幕 · 双语", null, "没有原文", "没有译文", "没有正文", "内容较长，请在 App 内阅读")

    @Test fun readingAndFailureStatesTakePriorityOverEmptyOrStaleCues() {
        val stale = listOf(cue(0, "旧曲目字幕"))
        assertEquals(SubtitlePipContentStatus.Loading, subtitlePipContentStatus(emptyList(), true, null))
        assertEquals(SubtitlePipContentStatus.Loading, subtitlePipContentStatus(stale, true, "上次失败"))
        assertEquals(SubtitlePipContentStatus.Error, subtitlePipContentStatus(emptyList(), false, "无法打开文件"))
        assertEquals(SubtitlePipContentStatus.Error, subtitlePipContentStatus(stale, false, "无法打开文件"))
        assertEquals(SubtitlePipContentStatus.Empty, subtitlePipContentStatus(emptyList(), false, null))
        assertEquals(SubtitlePipContentStatus.Empty, subtitlePipContentStatus(emptyList(), false, "没有字幕"))
        assertEquals(SubtitlePipContentStatus.Untimed, subtitlePipContentStatus(listOf(cue(0, "台本").copy(status = CueStatus.UNTIMED)), false, null))
        assertEquals(SubtitlePipContentStatus.Ready, subtitlePipContentStatus(stale, false, " "))
    }

    @Test fun gapsKeepContextWithoutPretendingAnyCueIsCurrent() {
        val cues = (0..3).map { cue(it, "上下文 $it") }
        val result = frame(cues, null, 2)
        assertTrue(result.rows.any { it.cue.cue.identity == "cue-2" })
        assertTrue(result.rows.none { it.cue.current })
    }

    @Test fun longBilingualCurrentKeepsRequestedFontAndAllocatesBothLanguages() {
        val options = SubtitlePipPreferences(fontSize = 38, layout = "small")
        val result = frame(listOf(cue(0, "很长的一句话。".repeat(100), "Long translated text. ".repeat(100))), "cue-0", 0, options)
        assertNotNull(result.footer)
        assertEquals(1, result.rows.size)
        val row = result.rows.single()
        assertTrue(row.cue.current)
        assertEquals(2, row.heights.size)
        assertTrue(row.heights.all { it > 0 })
        assertTrue(row.y + row.height <= options.frameHeight - 34)
        row.cue.blocks.forEach { assertEquals(38f, it.measured.paint.textSize, 0f) }
    }

    @Test fun aLongAdjacentCueIsNeverSkippedForADistantShortCue() {
        val cues = listOf(cue(0, "远处短句"), cue(1, "无法完整容纳的邻句。".repeat(100)), cue(2, "当前句"))
        val result = frame(cues, "cue-2", 2, SubtitlePipPreferences(layout = "small"))
        assertEquals(listOf("cue-2"), result.rows.map { it.cue.cue.identity })
    }

    @Test fun missingTranslationHasExplicitPlaceholderInsteadOfShowingOriginalAsTranslation() {
        val result = frame(listOf(cue(0, "原文")), "cue-0", 0, SubtitlePipPreferences(mode = "translation"))
        assertEquals(listOf("没有译文"), result.rows.single().cue.blocks.map { it.text })
    }

    @Test fun storedPreferencesAreNormalizedAndSmallCanvasKeepsOriginalRatioWithinSystemWindow() {
        val options = SubtitlePipPreferences.fromSettings(mapOf(SubtitlePipPreferences.preferenceKey to """{"mode":"unknown","fontSize":100,"theme":"white","layout":"small"}"""))
        assertEquals("bilingual", options.mode); assertEquals(38, options.fontSize)
        assertEquals(4f, options.frameWidth.toFloat() / options.frameHeight, 0f)
        assertEquals(2.39f, options.requestWidth.toFloat() / options.requestHeight, .001f)
        assertEquals(options, SubtitlePipPreferences.fromSettings(mapOf(SubtitlePipPreferences.preferenceKey to options.serialized())))
    }
}
