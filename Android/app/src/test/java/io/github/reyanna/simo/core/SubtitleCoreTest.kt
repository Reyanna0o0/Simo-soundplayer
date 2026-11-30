package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.CueStatus
import io.github.reyanna.simo.data.SubtitleCue
import org.junit.Assert.*
import org.junit.Test

class SubtitleCoreTest {
    @Test fun srtKeepsBilingualLineStructureAndDecodesEntities() {
        val result = SubtitleParser.parse("1\r\n00:00:01,000 --> 00:00:03,500\r\n<i>こんにちは</i><br>你好 &amp; 欢迎\r\n", "srt")
        assertEquals(1, result.cues.size); val cue = result.cues.single()
        assertEquals("こんにちは\n你好 & 欢迎", cue.text)
        assertEquals(1000L, cue.startMs); assertEquals(3500L, cue.endMs)
    }
    @Test fun vttIgnoresMetadataAndCapturesSpeaker() {
        val text = "WEBVTT\n\nNOTE editor notes\nnot a cue\n\nvoice-id\n00:01.000 --> 00:04.000 align:start\n<v Alice>Hello</v>\n"
        val cue = SubtitleParser.parse(text, "vtt").cues.single()
        assertEquals("Alice", cue.speaker); assertEquals("Hello", cue.text)
    }
    @Test fun lrcMultipleTimestampsOffsetStableDuplicatesAndTrailingDuration() {
        val result = SubtitleParser.parse("[ti:Demo]\n[offset:-500]\n[00:01.00][00:04.500]A\n[00:01.000]B", "lrc")
        assertEquals(listOf("A", "B", "A"), result.cues.map { it.text })
        assertEquals(listOf(500L, 500L, 4000L), result.cues.map { it.startMs })
        assertEquals(600L, result.cues[0].endMs); assertEquals(7000L, result.cues.last().endMs)
        assertEquals("Demo", result.metadata["ti"])
    }
    @Test fun assHonorsDeclaredFieldOrderAndTextCommas() {
        val text = "[Events]\nFormat: Start, End, Name, Text\nDialogue: 0:00:01.00,0:00:03.00,Speaker,{\\i1}Hello, world\\N你好"
        val cue = SubtitleParser.parse(text, "ass").cues.single()
        assertEquals("Hello, world\n你好", cue.text); assertEquals("Speaker", cue.speaker)
    }
    @Test fun samiBlankSyncClosesPreviousSubtitleWithoutBecomingCue() {
        val result = SubtitleParser.parse("<SYNC Start=1000><P>Hello<SYNC Start=2500><P>&nbsp;<SYNC Start=4000><P>Again", "smi")
        assertEquals(2, result.cues.size); assertEquals(2500L, result.cues.first().endMs); assertEquals(6000L, result.cues.last().endMs)
    }
    @Test fun timeParserRejectsOverflowAndInvalidMinutes() {
        assertNull(SubtitleTime.parseMilliseconds("9999999999999999999:00:00"))
        assertNull(SubtitleTime.parseMilliseconds("00:61:00")); assertNull(SubtitleTime.parseMilliseconds("-01:20"))
        assertEquals(7234500L, SubtitleTime.parseMilliseconds("2:00:34.5"))
    }
    @Test fun untimedTextCannotBeFollowedOrShifted() {
        val cues = SubtitleParser.parse("一\n二", "txt").cues
        assertFalse(cues.any { it.hasTiming }); assertEquals(cues, CueEditor.shift(cues, 4000))
    }
    @Test fun automaticEndUsesChronologicalNextCueNotDocumentOrder() {
        val cues = listOf(SubtitleCue(text = "Later", startMs = 3000, endMs = 4000), SubtitleCue(text = "Earlier", status = CueStatus.UNTIMED))
        val result = CueEditor.settingEditableRange(cues, 1, 1000, null, 10000)!!
        assertEquals(3000L, result[1].endMs); assertEquals(CueStatus.PROVISIONAL, result[1].status)
    }
    @Test fun provisionalEndRecalculatesAfterNeighborMoves() {
        val cues = listOf(SubtitleCue(text = "A", startMs = 1000, endMs = 3000, status = CueStatus.PROVISIONAL), SubtitleCue(text = "B", startMs = 5000, endMs = 6000))
        assertEquals(5000L, CueEditor.resolvingAutomaticEnds(cues, 10000)[0].endMs)
        assertEquals(2000L, CueEditor.resolvingAutomaticEnds(cues, 2000)[0].endMs)
    }
    @Test fun clipTrimsAndRebasesSubtitlesAndMergeAddsOffsets() {
        val original = listOf(SubtitleCue(text = "A", startMs = 1000, endMs = 4000), SubtitleCue(text = "B", startMs = 6000, endMs = 8000))
        val clip = CueEditor.clip(original, 2000, 7000)
        assertEquals(listOf(0L, 4000L), clip.map { it.startMs }); assertEquals(listOf(2000L, 5000L), clip.map { it.endMs })
        val merged = CueEditor.concatenate(listOf(5000L to clip, 5000L to clip))
        assertEquals(listOf(0L, 4000L, 5000L, 9000L), merged.map { it.startMs }); assertEquals(listOf(0, 1, 2, 3), merged.map { it.index })
    }
    @Test fun exportTimedFormatsRoundTripMillisecondsAndLiteralTags() {
        val cues = listOf(SubtitleCue(text = "Literal <word> & quote", startMs = 1234, endMs = 7890))
        for (format in listOf(SubtitleFormat.SRT, SubtitleFormat.VTT)) {
            val parsed = SubtitleParser.parse(SubtitleExporter.export(cues, format), format).cues.single()
            assertEquals(cues[0].text, parsed.text); assertEquals(1234L, parsed.startMs); assertEquals(7890L, parsed.endMs)
        }
    }
    @Test fun translationPairingRetainsUnmatchedRowsForReview() {
        val original = listOf(SubtitleCue(text = "こんにちは", startMs = 1000, endMs = 2000))
        val translations = listOf(SubtitleCue(text = "你好", startMs = 1100, endMs = 2200), SubtitleCue(text = "extra", startMs = 10000, endMs = 12000))
        val result = SubtitleTranslationMerger.pair(original, translations)
        assertEquals("你好", result.cues.single().translatedText); assertEquals("extra", result.unmatchedTranslations.single().text)
    }
    @Test fun decoderHonorsUtf16BomAndShiftJis() {
        assertEquals("你好", SubtitleTextDecoder.decode(byteArrayOf(0xff.toByte(), 0xfe.toByte()) + "你好".toByteArray(Charsets.UTF_16LE)))
        assertEquals("こんにちは", SubtitleTextDecoder.decode("こんにちは".toByteArray(java.nio.charset.Charset.forName("Shift_JIS"))))
    }
}
