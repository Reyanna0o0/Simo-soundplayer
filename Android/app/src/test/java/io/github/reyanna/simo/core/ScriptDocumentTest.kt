package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.CueStatus
import io.github.reyanna.simo.data.TrackRecord
import org.junit.Assert.*
import org.junit.Test

class ScriptDocumentTest {
    private val classifier = ScriptLanguageClassifier { text, _ -> if (text.any(BilingualText::isKana)) ScriptLanguage.JAPANESE else if (text.any { it in "你好这我谢" }) ScriptLanguage.CHINESE else null }
    @Test fun plainScriptKeepsNoTimingAndDoesNotCrossBlankParagraphs() {
        val sections = ScriptSectioner.split(ScriptDocument("こんにちは\n\n你好欢迎"), classifier)
        val cues = ScriptImportPlan.cues(sections.single())
        assertEquals(listOf("こんにちは", "你好欢迎"), cues.map { it.text })
        assertTrue(cues.all { it.status == CueStatus.UNTIMED && !it.hasTiming && it.translatedText == null })
    }
    @Test fun explicitRepeatedLabelsKeepQuotesAndMatchSpeaker() {
        val lines = ScriptParser.parse("原文: 【A】「こんにちは」\n译文: 【A】（你好）\n原文: またね\n译文: 再见", classifier)
        assertEquals(2, lines.size); assertEquals("A", lines[0].speaker)
        assertEquals("「こんにちは」", lines[0].text); assertEquals("（你好）", lines[0].translatedText)
        assertEquals("再见", lines[1].translatedText)
    }
    @Test fun completePrintedRangesKeepBodyRowsAndMissingTimeStaysUntimed() {
        val sections = ScriptSectioner.split(ScriptDocument("preface\n1\n00:01.000 --> 00:03.000\nFirst\nwrapped\n\nMissing time\n\n2\n00:05.000 --> 00:06.000\nSecond"))
        val cues = ScriptImportPlan.cues(sections.single())
        assertEquals(listOf("preface", "First\nwrapped", "Missing time", "Second"), cues.map { it.text })
        assertEquals(listOf(CueStatus.UNTIMED, CueStatus.OK, CueStatus.UNTIMED, CueStatus.OK), cues.map { it.status })
        assertEquals(1000L, cues[1].startMs); assertEquals(3000L, cues[1].endMs)
        assertEquals(listOf("First", "wrapped"), sections.single().lines[1].sourceLines.map { it.text })
    }
    @Test fun inlineTimelineProseIsNotThrownAwayOrTimed() {
        val line = ScriptParser.parseSection(ScriptDocument("00:01 --> 00:02 inline prose\nmore body").lines).single()
        assertEquals("00:01 --> 00:02 inline prose\nmore body", line.text); assertNull(line.printedStartMs)
    }
    @Test fun printedStartOverOneHourIsProvisionalAndContinuationStaysTogether() {
        val lines = ScriptParser.parseSection(ScriptDocument("65:02 「First」\nwrapped\n\n65:09 Second").lines)
        val cues = ScriptImportPlan.cues(ScriptSection(0, lines = lines))
        assertEquals(3902000L, cues[0].startMs); assertEquals(CueStatus.PROVISIONAL, cues[0].status)
        assertEquals("「First」\nwrapped", cues[0].text)
    }
    @Test fun duplicateOrDescendingTimesRemainVisibleForReview() {
        val lines = listOf(ScriptLine(text = "A", printedStartMs = 1000, printedEndMs = 2000), ScriptLine(text = "B", printedStartMs = 1000, printedEndMs = 3000))
        val cues = ScriptImportPlan.cues(ScriptSection(0, lines = lines))
        assertTrue(cues.all { it.status == CueStatus.UNTIMED && it.text.startsWith("[00:00:01.000 -->") })
    }
    @Test fun unreliablePdfOrderCannotSupplyUnlabelledBilingualPair() {
        val layout = ScriptLineLayout(0, 10.0, 20.0, 100.0, 10.0, 500.0, 700.0, isReliable = false)
        val lines = ScriptParser.parseSection(listOf(ScriptTextLine("こんにちは", layout), ScriptTextLine("你好欢迎", layout.copy(top = 40.0))), classifier)
        assertEquals(2, lines.size); assertTrue(lines.all { it.translatedText == null && it.sourceLines.size == 1 })
    }
    @Test fun duplicateTrackNumberDoesNotGuessAssignment() {
        val sections = ScriptSectioner.split(ScriptDocument("Track １ First\nHello\nTrack 1 Second\nAgain"))
        val track = TrackRecord(id = 7, fileName = "01 hello.mp3", filePath = "/work/01 hello.mp3", fileType = "mp3")
        assertEquals(2, sections.size); assertTrue(ScriptImportPlan.make(sections, listOf(track)).all { it.trackId == null })
    }
    @Test fun manualBoundaryAcrossChapterRemovesPrintedAxisButKeepsItsText() {
        val sections = listOf(ScriptSection(0, 1, lines = listOf(ScriptLine(text = "A", printedStartMs = 1000, printedEndMs = 2000), ScriptLine(text = "B", printedStartMs = 3000, printedEndMs = 4000))))
        val assignments = OrderedScriptMapping(sections).assignments(listOf(11, 12), mapOf(12L to 1))!!
        assertTrue(assignments.flatMap { it.section.lines }.all { it.printedStartMs == null && it.text.startsWith("[00:") })
    }
    @Test fun ambiguousHanDoesNotBecomeTranslationWithoutLanguageEvidence() {
        assertNull(BilingualText.split("こんにちは\n東京大学"))
        assertNull(BilingualText.split("こんにちは\n（你好）", classifier))
    }
}
