package io.github.reyanna.simo.playback

import io.github.reyanna.simo.data.MediaRef
import io.github.reyanna.simo.data.QueueItem
import org.junit.Assert.*
import org.junit.Test

class AudioSourceReplacementTest {
    @Test fun videoRelinkUpdatesItsOccurrencesWithoutReplacingSameNumberedAudioOrClip() {
        val video = QueueItem(MediaRef.Attachment(7), 3, "作品", "视频", "content://old/video", "mp4", occurrenceId = "first")
        val items = listOf(video, video.copy(occurrenceId = "second"),
            video.copy(mediaRef = MediaRef.Track(7), fileType = "wav"), video.copy(mediaRef = MediaRef.Clip(7)), video.copy(workId = 4))
        val replacement = video.copy(uri = "content://new/video", occurrenceId = "unused")
        val updated = items.replacingLinkedFileSource(replacement)
        assertEquals(items.map { it.occurrenceId },updated.map { it.occurrenceId })
        assertEquals(listOf("content://new/video","content://new/video"),updated.take(2).map { it.uri })
        (2..4).forEach { assertSame(items[it],updated[it]) }
    }
    @Test fun replacementPreservesEveryOccurrenceAndLeavesClipsAndOtherWorksUntouched() {
        val original = QueueItem(MediaRef.Track(7), 3, "作品", "原标题", "file:///old.wav", "wav", occurrenceId = "first")
        val second = original.copy(occurrenceId = "second")
        val clip = original.copy(mediaRef = MediaRef.Clip(7), occurrenceId = "clip")
        val otherWork = original.copy(workId = 4, occurrenceId = "otherWork")
        val video = original.copy(fileType = "mp4", occurrenceId = "video")
        val replacement = original.copy(uri = "file:///new.flac", fileType = "flac", trackTitle = "自定义标题",
            durationMs = 20_000, networkSourceId = null, occurrenceId = "must-not-enter-queue")
        val old = listOf(clip, original, otherWork, second, video)
        val updated = old.replacingAudioSource(replacement)
        assertEquals(old.map { it.occurrenceId }, updated.map { it.occurrenceId })
        assertEquals(replacement.copy(occurrenceId = "first"), updated[1])
        assertEquals(replacement.copy(occurrenceId = "second"), updated[3])
        listOf(0, 2, 4).forEach { assertSame(old[it], updated[it]) }
    }
}
