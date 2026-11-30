package io.github.reyanna.simo.ui

import android.app.Application
import android.net.Uri
import io.github.reyanna.simo.core.SubtitleFormat
import io.github.reyanna.simo.data.SubtitleCue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SubtitleDocumentExportTest {
    @Test fun preparedExportKeepsTheChosenSnapshotAndRemovesOnlyItsStagingFile() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val cues = mutableListOf(SubtitleCue(startMs = 0, endMs = 1000, text = "原文", translatedText = "译文"))
        val first = SubtitleExportFiles.prepareDocument(context, "版本/一", cues, SubtitleFormat.SRT)
        val other = SubtitleExportFiles.prepareDocument(context, "保留", cues, SubtitleFormat.TEXT)
        cues[0] = cues[0].copy(text = "后来切换到的字幕", translatedText = null)
        val destination = File(context.cacheDir, "export-document-result.srt").apply { writeText("") }
        try {
            SubtitleExportFiles.finishDocument(context, first.path, Uri.fromFile(destination))
            val result = destination.readText()
            assertTrue(result, result.contains("原文\n译文")); assertFalse(result.contains("后来切换"))
            assertFalse(first.exists()); assertFalse(first.parentFile!!.exists()); assertTrue(other.exists())
        } finally { SubtitleExportFiles.finishDocument(context, other.path, null); destination.delete() }
    }
    @Test fun cancellingThePickerRemovesItsSnapshotWithoutWritingAFile() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val staged = SubtitleExportFiles.prepareDocument(context, "取消", listOf(SubtitleCue(text = "保留原句")), SubtitleFormat.TEXT)
        SubtitleExportFiles.finishDocument(context, staged.path, null)
        assertFalse(staged.exists()); assertFalse(staged.parentFile!!.exists())
    }
    @Test fun aMissingPendingSnapshotFailsExplicitlyAndDoesNotTruncateTheDestination() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val staged = SubtitleExportFiles.prepareDocument(context, "失效", listOf(SubtitleCue(text = "原句")), SubtitleFormat.TEXT)
        staged.delete()
        val destination = File(context.cacheDir, "export-document-existing.txt").apply { writeText("原文件") }
        try {
            val failure = runCatching { SubtitleExportFiles.finishDocument(context, staged.path, Uri.fromFile(destination)) }.exceptionOrNull()
            assertEquals("导出内容已失效，请重新选择。", failure?.message)
            assertEquals("原文件", destination.readText()); assertFalse(staged.parentFile!!.exists())
        } finally { destination.delete() }
    }
}
