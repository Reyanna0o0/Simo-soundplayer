package io.github.reyanna.simo.playback

import io.github.reyanna.simo.data.MediaRef
import io.github.reyanna.simo.data.QueueItem
import org.junit.Assert.*
import org.junit.Test

class AudioSourceReplacementTest {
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
