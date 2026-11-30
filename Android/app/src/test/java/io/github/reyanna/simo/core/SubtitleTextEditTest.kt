package io.github.reyanna.simo.core
import io.github.reyanna.simo.data.*
import org.junit.Assert.*
import org.junit.Test

class SubtitleTextEditTest {
    @Test fun changingUntimedTextDoesNotCreateFiveSecondCue() {
        val original = SubtitleCue(text = "原句", status = CueStatus.UNTIMED)
        val edited = SubtitleTextEdit.apply(listOf(original), 0, "新句", "译文", "", "", 90_000).single()
        assertEquals("新句", edited.text); assertEquals("译文", edited.translatedText)
        assertFalse(edited.hasTiming); assertEquals(0L, edited.endMs); assertEquals(original.identity, edited.identity)
    }
    @Test fun explicitStartCanRequestAutomaticEndWithoutGuessingBlankStart() {
        val cues = listOf(SubtitleCue(text = "a", status = CueStatus.UNTIMED))
        assertEquals(7_000L, SubtitleTextEdit.apply(cues, 0, "a", "", "00:00:02.000", "", 90_000).single().endMs)
        assertThrows(IllegalStateException::class.java) { SubtitleTextEdit.apply(cues, 0, "a", "", "", "00:00:04.000", 90_000) }
    }
}
