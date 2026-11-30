package io.github.reyanna.simo.importing

import io.github.reyanna.simo.data.*
import org.junit.Assert.*
import org.junit.Test

class MediaImportRulesTest {
    private fun file(path: String, size: Long = 100_000) = ImportCandidate(path.substringAfterLast('/'), path, "content://fixture/$path", size, path.substringAfterLast('.'))
    private fun preview(vararg paths: String) = ImportPreview("test", "作品", LibraryKind.COLLECTION, paths.map { file(it) })
    @Test fun automaticGroupingKeepsBonusAndReadmeInsideOneWork() {
        assertEquals(setOf(""), MediaImportRules.groups(preview("本編SEあり/Tr1.wav", "【300DL特典】後日談/Tr2.wav"), ImportGrouping.AUTOMATIC).keys)
        assertEquals(setOf(""), MediaImportRules.groups(preview("Readme.txt", "wav/01.wav", "mp3/01.mp3"), ImportGrouping.AUTOMATIC).keys)
        assertEquals(setOf("作品A", "作品B"), MediaImportRules.groups(preview("作品A/Tr1.wav", "作品B/Tr1.wav"), ImportGrouping.AUTOMATIC).keys)
    }
    @Test fun individualMediaNeverAdoptsAnotherRecordingsScripts() {
        val files = preview("voice.mp3", "voice.en.mp3", "voice.srt", "voice.en.srt", "other.txt", "cover.jpg", "unrelated/voice.srt").candidates
        val first = MediaImportRules.companions(files[0], files).map { it.relativePath }
        assertEquals(listOf("voice.mp3", "voice.srt", "cover.jpg"), first)
        assertEquals(listOf("voice.en.mp3", "voice.en.srt", "cover.jpg"), MediaImportRules.companions(files[1], files).map { it.relativePath })
    }
    @Test fun contentEditionsAndFormatsRemainIndependent() {
        val files = listOf(file("SEなし/01.wav"), file("SEあり/01.wav"), file("SEあり/01.mp3"))
        assertEquals(files.map { it.relativePath }.toSet(), MediaImportRules.chosenVariants(files).map { it.relativePath }.toSet())
    }
    @Test fun build41ContentIdentityFixturesPreserveEveryEdition() {
        val fixtures = listOf(
            listOf("E通常版/01_本編.wav", "2SEなし/01_本編.wav", "3特典/特典.wav"),
            listOf("01/01.wav", "02/01.wav", "中文版/01.wav", "日本語版/01.wav", "通常版/前半/01.wav", "通常版/後半/01.wav"),
            listOf("A/01.wav", "a/01.wav", "01A.wav", "01a.wav"),
            listOf("01.wav", "【SEなし】01.wav", "【通常版】01.wav", "SEあり_01.wav"),
            listOf("01_A.wav", "01 A.wav", "01-A.wav"),
            listOf("1通常版/wav/01.wav", "1通常版/mp3/01.mp3", "2SEなし/wav/01.wav", "2SEなし/mp3/01.mp3")
        )
        fixtures.forEach { paths ->
            val forward = MediaImportRules.chosenVariants(paths.map { file(it) }).map { it.relativePath }
            assertEquals(paths.toSet(), forward.toSet())
            assertEquals(forward, MediaImportRules.chosenVariants(paths.reversed().map { file(it) }).map { it.relativePath })
        }
    }
    @Test fun onlyEncodingMirrorsInsideSameContentCanBeMerged() {
        val paths = listOf("A/WAV/01.wav", "A/MP3/01.mp3", "a/WAV/01.wav", "a/MP3/01.mp3")
        assertEquals(setOf("A/WAV/01.wav", "a/WAV/01.wav"), MediaImportRules.chosenVariants(paths.map { file(it) }, separateFormats = false).map { it.relativePath }.toSet())
        val nested = listOf("wav/前半/01.wav", "mp3/前半/01.mp3", "wav/後半/01.wav", "mp3/後半/01.mp3")
        assertEquals(2, MediaImportRules.chosenVariants(nested.map { file(it) }, separateFormats = false).size)
        assertNotEquals(MediaImportRules.logicalTrackKey(file("chapter/01.wav")), MediaImportRules.logicalTrackKey(file("Chapter/01.wav")))
    }
    @Test fun namingOnlyInfersConventionalOrExplicitCredits() {
        val meta = MediaImportRules.metadata("[社団A] 星の夜 [CV：甲、乙] RJ123456")
        assertEquals("星の夜", meta.title); assertEquals("RJ00123456", meta.code); assertEquals("社団A", meta.circle); assertEquals(listOf("甲", "乙"), meta.performers)
        val bonus = MediaImportRules.metadata("【早期購入特典】星の夜")
        assertNull(bonus.circle); assertTrue(bonus.performers.isEmpty())
        assertEquals("BJ123", MediaImportRules.code("BJ123 星の夜"))
        assertNull(MediaImportRules.code("fooRJ123456"))
    }
    @Test fun categoriesApplyMostSpecificTermsBeforeBonusOrMain() {
        assertEquals("voiceMessage", MediaImportRules.category("早期購入特典/ボイスメッセージ.wav"))
        assertEquals("talk", MediaImportRules.category("お気に入り特典/フリートーク.wav"))
        assertEquals("bonus", MediaImportRules.category("特典/本編後日談2.wav"))
        assertEquals("main", MediaImportRules.category("本編SEあり/Tr1.wav"))
        assertEquals("soundEffect", MediaImportRules.category("SE/door.wav"))
    }
    @Test fun naturalOrderAndTrackTitleAreIndependentOfDisplayDigits() {
        assertEquals(listOf("Tr2.wav", "Tr02.wav", "Tr10.wav"), listOf("Tr10.wav", "Tr02.wav", "Tr2.wav").sortedWith(MediaImportRules::naturalCompare))
        assertEquals("タイトル", MediaImportRules.title("01. タイトル.wav"))
        assertEquals("第3話「タイトル」", MediaImportRules.title("第3話「タイトル」.wav"))
    }
}
