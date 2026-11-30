package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.*
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ListeningStatisticsTest {
    private val item = QueueItem(MediaRef.Track(1), 1, "Work", "Track")
    private val work = WorkRecord(id = 1, title = "Work", sourceId = 1)
    @Test fun fractionsSurviveShortPauseAndResume() {
        val recorder = ListeningRecorder()
        val start = Instant.parse("2026-11-28T12:00:00Z").toEpochMilli()
        recorder.start(work, item, start, 0, "UTC")
        assertNull(recorder.checkpoint(start + 600, 600, false).session)
        recorder.start(work, item, start + 1000, 1000, "UTC")
        val checkpoint = recorder.checkpoint(start + 1500, 1500, false)
        assertEquals(1L, checkpoint.session!!.seconds); assertEquals(1L, checkpoint.buckets.sumOf { it.seconds })
    }
    @Test fun midnightUsesElapsedClockAndSplitsBuckets() {
        val start = Instant.parse("2026-11-28T23:59:59Z").toEpochMilli()
        val recorder = ListeningRecorder(); recorder.start(work, item, start, 0, "UTC")
        val checkpoint = recorder.checkpoint(start + 3_600_000, 3000, false)
        assertEquals(3L, checkpoint.session!!.seconds)
        assertEquals(listOf("2026-11-28", "2026-11-29"), checkpoint.buckets.map { it.dateKey })
        assertEquals(listOf(1L, 2L), checkpoint.buckets.map { it.seconds })
    }
    @Test fun stoppedRecorderDoesNotCountBufferingOrPausedTime() {
        val recorder = ListeningRecorder(); recorder.start(work, item, 0, 0, "UTC")
        assertEquals(2L, recorder.checkpoint(2000, 2000, false).session!!.seconds)
        assertNull(recorder.checkpoint(999999, 999999, false).session)
    }
    @Test fun statisticsDeduplicateWorkAndPerformersButKeepFullAttributedTime() {
        val rows = listOf(
            ListeningBucket("2026-11-26", 23, 1, 30, "A", "Circle", listOf("Actor", "Actor")),
            ListeningBucket("2026-11-27", 0, 1, 40, "A", "Circle", listOf("Actor")),
            ListeningBucket("2026-11-28", 3, 2, 50, "B", "Circle", listOf("Actor")))
        val stats = StatsAggregator.aggregate(rows, LocalDate.parse("2026-11-28"))
        assertEquals(120L, stats.totalSeconds); assertEquals(2, stats.workCount); assertEquals(3, stats.longestStreak)
        assertEquals(3, stats.currentStreak); assertEquals(40L, stats.averagePerListeningDaySeconds)
        assertEquals(120L, stats.performerRankings.single().seconds); assertEquals(70L, stats.workRankings.first().seconds)
    }
    @Test fun currentStreakAllowsYesterdayButNotTwoDaysAgo() {
        val rows = listOf(ListeningBucket("2026-11-26", 1, 1, 5, "A", null))
        assertEquals(1, StatsAggregator.aggregate(rows, LocalDate.parse("2026-11-27")).currentStreak)
        assertEquals(0, StatsAggregator.aggregate(rows, LocalDate.parse("2026-11-28")).currentStreak)
    }
}
