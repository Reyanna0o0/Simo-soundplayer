package io.github.reyanna.simo.importing

import io.github.reyanna.simo.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutomaticImportRulesTest {
    private fun track(path: String, id: Long) = TrackRecord(id = id, fileName = path.substringAfterLast('/'), filePath = path,
        relativePath = path, fileType = path.substringAfterLast('.'), isVideo = path.endsWith(".mp4"))
    private fun pdf(path: String, size: Long = 1024) = ImportCandidate(path.substringAfterLast('/'), path, path, size, "pdf")
    private suspend fun read(documents: Map<String, String>, tracks: List<TrackRecord>, root: String = "", digest: (String, String) -> String = { _, text -> text }) =
        AutomaticPDFScripts.read(documents.keys.map { pdf(it) }, tracks, root) { file, scoped ->
            ScriptDocumentImporter.fromText(file.name, documents.getValue(file.relativePath), scoped).copy(sourceDigest = digest(file.relativePath, documents.getValue(file.relativePath)))
        }
    @Test fun plainTextAndMarkdownMatchButNotInstructions() = runBlocking<Unit> {
        for (ext in listOf("txt", "md", "markdown")) {
            val files = listOf("台本.$ext", "README.$ext").map { ImportCandidate(it, it, it, 12, ext) }
            val loaded = mutableListOf<String>()
            val r = AutomaticPDFScripts.read(files, listOf(track("01.wav", 1))) { file, scoped ->
                loaded += file.name
                ScriptDocumentImporter.fromText(file.name, "Track 01\nこんにちは。", scoped).copy(sourceDigest = "test")
            }
            assertEquals(listOf("台本.$ext"), loaded)
            assertEquals(1L, r.documents.single().assignments.single().trackId)
        }
    }
    @Test fun sameDirectoryLanguageSidecarsBecomeOneJapanesePrimarySource() {
        val paths = listOf("disc/01.zh.srt", "disc/01.ja.srt")
        val selected = AutomaticSidecars.matches(listOf("disc/01.wav"), paths).getValue("disc/01.wav")
        val pair = AutomaticSidecars.pair(selected, paths)
        assertEquals("disc/01.ja.srt", pair.primary.path); assertEquals("disc/01.zh.srt", pair.secondary!!.path)
        val primary = listOf(SubtitleCue(text = "原文1", startMs = 0, endMs = 1000), SubtitleCue(text = "原文2", startMs = 2000, endMs = 3000))
        val translated = listOf(SubtitleCue(text = "译文1", startMs = 50, endMs = 950), SubtitleCue(text = "译文2", startMs = 2050, endMs = 2950))
        val merged = AutomaticSidecars.merge(primary, translated)
        assertEquals(primary.map { it.startMs }, merged.map { it.startMs }); assertEquals(listOf("译文1", "译文2"), merged.map { it.translatedText })
    }
    @Test fun languageAliasesThirdLanguagesAndMixedFormatsAreNotGuessed() {
        fun pair(vararg paths: String) = AutomaticSidecars.pair(AutomaticSidecars.Match(paths[0], paths[0].substringBeforeLast('.').substringAfterLast('.'), 1.0), paths.toList())
        assertNull(pair("01.zh.srt", "01.chs.srt").secondary)
        assertNull(pair("01.ja.srt", "01.zh.srt", "01.en.srt").secondary)
        assertNull(pair("01.ja.srt", "01.zh.vtt").secondary)
        assertNull(pair("a/01.ja.srt", "b/01.zh.srt").secondary)
    }
    @Test fun differentContentEditionsNeverShareAnAmbiguousSubtitle() {
        val audio = listOf("SEあり/01.wav", "SEなし/01.wav")
        assertTrue(AutomaticSidecars.matches(audio, listOf("subs/01.srt")).isEmpty())
        val local = AutomaticSidecars.matches(audio, listOf("SEあり/01.srt", "subs/01.srt"))
        assertEquals("SEあり/01.srt", local.getValue("SEあり/01.wav").path); assertFalse(local.containsKey("SEなし/01.wav"))
        assertTrue(AutomaticSidecars.matches(listOf("audio/01.wav"), listOf("one/01.srt", "two/01.srt")).isEmpty())
    }
    @Test fun encodingVariantsShareGenericSidecarButPreferTheirExplicitFormat() {
        val audio = listOf("01.wav", "01.mp3")
        val matches = AutomaticSidecars.matches(audio, listOf("01.srt", "01.wav.srt"))
        assertEquals("01.wav.srt", matches.getValue("01.wav").path); assertEquals("01.srt", matches.getValue("01.mp3").path)
        assertTrue(AutomaticSidecars.matches(listOf("01.mp3"), listOf("other/01.wav.srt")).isEmpty())
        assertEquals("subs/01) translated.srt", AutomaticSidecars.matches(listOf("01) recording.wav"), listOf("subs/01) translated.srt")).getValue("01) recording.wav").path)
    }
    @Test fun crossDirectoryLanguagePairIsAllowedButConflictingPairsRemainManual() {
        val audio = listOf("audio/01.wav")
        assertEquals(1, AutomaticSidecars.matches(audio, listOf("subs/01.ja.srt", "subs/01.zh.srt")).size)
        assertTrue(AutomaticSidecars.matches(audio, listOf("subs/01.ja.srt", "subs/01.zh.srt", "other/01.srt")).isEmpty())
    }
    @Test fun unequalCueCountsUseEachTranslationOnceAndLeaveDistantLinesAlone() {
        val primary = listOf(SubtitleCue(text = "a", startMs = 0, endMs = 1000), SubtitleCue(text = "b", startMs = 1100, endMs = 1400), SubtitleCue(text = "c", startMs = 8000, endMs = 9000))
        val secondary = listOf(SubtitleCue(text = "译", startMs = 0, endMs = 1400), SubtitleCue(text = "过远", startMs = 15000, endMs = 16000))
        val result = AutomaticSidecars.merge(primary, secondary)
        assertEquals(listOf("译", null, null), result.map { it.translatedText })
        val near = AutomaticSidecars.merge(primary, listOf(SubtitleCue(text = "近", startMs = 9500, endMs = 10000)))
        assertEquals(listOf(null, null, "近"), near.map { it.translatedText })
    }
    @Test fun explicitScriptAndTrackNamesMatchButPlainNovelChaptersDoNot() = runBlocking<Unit> {
        val tracks = listOf(track("01.wav", 1), track("02.wav", 2))
        val result = read(mapOf("台本.pdf" to "Track 1\nFirst\n\nTrack 2\nSecond", "小説.pdf" to "Track 1\nNovel", "book.pdf" to "第1章\nNovel"), tracks)
        assertEquals(listOf("台本.pdf"), result.documents.map { it.relativePath }); assertEquals(setOf(1L, 2L), result.documents.single().assignments.map { it.trackId }.toSet())
        assertTrue(result.reasons.getValue("小説.pdf").contains("小说")); assertTrue(result.reasons.getValue("book.pdf").contains("没有明确"))
        assertEquals(2L, read(mapOf("Track 2.pdf" to "Only line"), tracks).documents.single().assignments.single().trackId)
        assertTrue(read(mapOf("02.pdf" to "Only line"), tracks).documents.isEmpty())
    }
    @Test fun nearestDiscScopesNumberedScriptsAndRootAmbiguityIsReported() = runBlocking<Unit> {
        val tracks = listOf(track("work/disc1/01.wav", 1), track("work/disc2/01.wav", 2))
        val result = read(mapOf("work/disc1/scripts/script.pdf" to "Track 1\nFirst", "work/disc2/script.pdf" to "Track 1\nSecond", "work/script.pdf" to "Track 1\nUnknown"), tracks, "work")
        assertEquals(setOf("work/disc1/scripts/script.pdf", "work/disc2/script.pdf"), result.documents.map { it.relativePath }.toSet())
        assertEquals(setOf("work/script.pdf"), result.forReview)
        assertEquals(1L, result.documents.first { it.relativePath.contains("disc1") }.assignments.single().trackId)
    }
    @Test fun conflictingScriptsStayManualWhileByteCopiesAndLanguageEditionsAreSafe() = runBlocking<Unit> {
        val tracks = listOf(track("01.wav", 1))
        val conflict = read(mapOf("scriptA.pdf" to "Track 1\nFirst", "scriptB.pdf" to "Track 1\nSecond"), tracks)
        assertTrue(conflict.documents.isEmpty()); assertEquals(setOf("scriptA.pdf", "scriptB.pdf"), conflict.forReview)
        val copies = read(mapOf("script.pdf" to "Track 1\nSame", "translations/script.pdf" to "Track 1\nSame"), tracks)
        assertEquals(listOf("translations/script.pdf"), copies.documents.map { it.relativePath }); assertTrue(copies.forReview.isEmpty())
        val editions = read(mapOf("script 日本語.pdf" to "Track 1\nOriginal", "script 简体中文.pdf" to "Track 1\nTranslation"), tracks)
        assertEquals(listOf("script 简体中文.pdf", "script 日本語.pdf"), editions.documents.map { it.relativePath })
    }
    @Test fun mainStoryExcludesBonusAndVideoButAfterstoryKeepsItsOwnScope() = runBlocking<Unit> {
        val tracks = listOf(track("main/01.wav", 1), track("bonus/01.wav", 2), track("01.mp4", 3))
        val main = read(mapOf("本篇台本.pdf" to "Track 1\nMain"), tracks)
        assertEquals(1L, main.documents.single().assignments.single().trackId)
        val afterstory = read(mapOf("bonus/本篇後日談台本.pdf" to "Track 1\nBonus"), tracks)
        assertEquals(2L, afterstory.documents.single().assignments.single().trackId)
    }
    @Test fun oversizedAndUnreadableScriptsRemainReviewableAndCancellationIsNotSwallowed() = runBlocking<Unit> {
        val tracks = listOf(track("01.wav", 1)); var read = false
        val large = AutomaticPDFScripts.read(listOf(pdf("台本.pdf", AutomaticPDFScripts.MAXIMUM_BYTES + 1)), tracks) { _, _ -> read = true; error("must not read") }
        assertFalse(read); assertEquals(setOf("台本.pdf"), large.forReview)
        val failed = AutomaticPDFScripts.read(listOf(pdf("台本.pdf")), tracks) { _, _ -> error("需要密码") }
        assertEquals("需要密码", failed.reasons["台本.pdf"]); assertEquals(setOf("台本.pdf"), failed.forReview)
        assertTrue(runCatching { AutomaticPDFScripts.read(listOf(pdf("台本.pdf")), tracks) { _, _ -> throw CancellationException("cancel") } }.exceptionOrNull() is CancellationException)
    }
    @Test fun voiceMessageBareChaptersRequireOneCompleteRecordingGroup() = runBlocking<Unit> {
        val tracks = listOf(track("voice/01.wav", 1), track("voice/02.wav", 2), track("main/01.wav", 3))
        val document = "１\nFirst\n\n２\nSecond"
        val result = read(mapOf("ボイスメッセージ台本.pdf" to document), tracks)
        assertEquals(setOf(1L, 2L), result.documents.single().assignments.map { it.trackId }.toSet())
        assertTrue(read(mapOf("ボイスメッセージ台本.pdf" to document), tracks + track("main/02.wav", 4)).documents.isEmpty())
        assertTrue(read(mapOf("ボイスメッセージ台本.pdf" to "１\nFirst\n\n３\nThird"), tracks).documents.isEmpty())
    }
}
