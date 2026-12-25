package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.TrackRecord
import org.junit.Assert.*
import org.junit.Test

class ScriptRecordingsTest {
    private fun track(id: Long, path: String) = TrackRecord(id, 8, path.substringAfterLast('/'), path, path,
        path.substringAfterLast('.'), durationMs = 32000L)
    private val pair = listOf(track(1, "SEあり/WAV/Disc1/01.wav"), track(2, "SEあり/MP3/Disc1/01.mp3"))
    private val variants = pair + track(3, "SEなし/WAV/Disc1/01.wav") + track(4, "SEあり/WAV/Disc2/01.wav")
    private val first = ScriptSection(0, 1, lines = listOf(ScriptLine(text = "こんにちは", translatedText = "你好", printedStartMs = 500, printedEndMs = 2500)))
    private val rows = ScriptImportPlan.make(listOf(first), pair)

    @Test fun formatCopiesOnlyShareAutomaticTimingForConsistentTakes() {
        assertEquals(listOf(1L, 2L), rows.map { it.trackId })
        for (conflict in listOf(variants, pair.take(1) + pair.last().copy(durationMs = 40000))) {
            assertNull(ScriptImportPlan.make(listOf(first), conflict).single().trackId)
        }
    }
    @Test fun explicitDiscAndEffectsLimitCandidates() {
        assertEquals(pair, ScriptRecordings.scope(variants, "台本/有SE/CD 01/01.txt"))
        assertEquals(listOf(variants[2]), ScriptRecordings.scope(variants, "SEなし/01.md"))
        assertEquals(listOf(variants[3]), ScriptRecordings.scope(variants, "台本/CD ０２/01.txt"))
    }
    @Test fun sharedSuggestionsKeepTranslationWithoutTransferringTimingOrChangingOtherDiscs() {
        val one = ScriptRecordings.suggestions(rows, variants + variants[2].copy(id = 5, workId = 15)).single()
        assertEquals(3L, one.trackId)
        assertEquals("你好", one.section.lines.single().translatedText)
        assertNull(one.section.lines.single().printedStartMs)
        assertNull(one.section.lines.single().printedEndMs)
        assertEquals(500L, rows.first().section.lines.single().printedStartMs)
    }
    @Test fun distinctTextsCannotSuggestAnAutomaticWinner() {
        val conflict = rows.last().copy(section = first.copy(lines = listOf(ScriptLine(text = "another"))))
        assertTrue(ScriptRecordings.suggestions(listOf(rows.first(), conflict), variants).isEmpty())
    }
    @Test fun orderedPickerHasOneStepPerSectionAndCanReuseTracksInAnotherDocument() {
        val second = rows.first().copy(id = 2, section = first.copy(index = 1, trackNumber = 2))
        val order = BatchScriptOrder(listOf(rows + second, rows))
        assertEquals(3, order.steps.size)
        assertFalse(order.accepts(listOf(3L), 3L))
        assertTrue(order.accepts(listOf(3L, null), 3L))
        assertTrue(runCatching { order.apply(listOf(3L, 3L)) }.isFailure)
        val applied = order.apply(listOf(3L, null, 3L))
        assertEquals(listOf(3L, null), applied.first().map { it.trackId })
        assertEquals(3L, applied.last().single().trackId)
    }
}
