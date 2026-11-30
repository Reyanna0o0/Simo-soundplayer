package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

object StatsAggregator {
    fun aggregate(rows: List<ListeningBucket>, today: LocalDate = LocalDate.now()): StatisticsSnapshot {
        val valid = rows.filter { it.seconds > 0 && it.hour in 0..23 }
        val days = valid.groupBy { it.dateKey }.mapValues { (_, values) -> values.sumOf { it.seconds } }.toSortedMap()
        var best = 0; var run = 0; var previous: LocalDate? = null
        for (key in days.keys) { val date = LocalDate.parse(key); run = if (previous?.plusDays(1) == date) run + 1 else 1; best = maxOf(best, run); previous = date }
        var current = 0; var cursor = if (days.containsKey(today.toString())) today else today.minusDays(1)
        while (days.containsKey(cursor.toString())) { current++; cursor = cursor.minusDays(1) }
        fun rank(entries: List<Triple<String, String, Long>>) = entries.groupBy { it.first }.map { (id, values) -> RankingEntry(id, values.last().second, values.sumOf { it.third }) }
            .sortedWith(compareByDescending<RankingEntry> { it.seconds }.thenBy { it.title }.thenBy { it.id })
        return StatisticsSnapshot(valid.sumOf { it.seconds }, valid.filter { it.workId > 0 }.map { it.workId }.distinct().size, days.size, best, current,
            List(24) { hour -> valid.filter { it.hour == hour }.sumOf { it.seconds } }, days,
            rank(valid.filter { it.workId > 0 }.map { Triple(it.workId.toString(), it.title ?: "", it.seconds) }),
            rank(valid.filter { it.creatorId != null }.map { Triple(it.creatorId.toString(), it.creatorName ?: "", it.seconds) }),
            rank(valid.filter { !it.circleName.isNullOrBlank() }.map { Triple(it.circleName!!, it.circleName, it.seconds) }),
            rank(valid.flatMap { b -> b.seiyuuNames.distinct().map { Triple(it, it, b.seconds) } }))
    }
}

data class ListeningCheckpoint(val buckets: List<ListeningBucket>, val session: ListeningSessionDelta?)

/** Counts audible elapsed wall time using a monotonic clock, not media position or speed.
 * Call checkpoint before changing track, focus, output gate or buffering state.
 */
class ListeningRecorder {
    private data class Session(val metadata: ListeningSessionDelta, val bucket: ListeningBucket, val wallMs: Long, val uptimeMs: Long)
    private var session: Session? = null
    private val fractions = mutableMapOf<Long, Long>()
    val isRunning get() = session != null
    fun start(work: WorkRecord?, item: QueueItem, wallMs: Long, uptimeMs: Long, zoneId: String = ZoneId.systemDefault().id,
              creatorName: String? = null, sessionId: String = UUID.randomUUID().toString()) {
        if (session != null) return
        val zone = ZoneId.of(zoneId); val date = Instant.ofEpochMilli(wallMs).atZone(zone)
        val detail = ListeningSessionDelta(sessionId, wallMs, date.toLocalDate().toString(), zoneId, item.workId.coerceAtLeast(0),
            item.trackId, item.workTitle, item.trackTitle, item.isSavedClip, 0, work?.libraryKind, work?.creatorId, creatorName)
        session = Session(detail, ListeningBucket(detail.startDateKey, date.hour, detail.workId, 0, item.workTitle, work?.circleName,
            work?.seiyuuNames.orEmpty(), work?.libraryKind, work?.creatorId, creatorName), wallMs, uptimeMs)
    }
    fun checkpoint(wallMs: Long, uptimeMs: Long, continuing: Boolean): ListeningCheckpoint {
        val s = session ?: return ListeningCheckpoint(emptyList(), null)
        session = if (continuing) s.copy(wallMs = wallMs, uptimeMs = uptimeMs) else null
        val elapsed = (uptimeMs - s.uptimeMs).coerceAtLeast(0)
        if (elapsed == 0L) return ListeningCheckpoint(emptyList(), null)
        val zone = ZoneId.of(s.metadata.startTimeZoneId)
        val endMs = Math.addExact(s.wallMs, elapsed)
        var cursor = s.wallMs; var seconds = 0L
        val buckets = mutableListOf<ListeningBucket>()
        while (cursor < endMs) {
            val instant = Instant.ofEpochMilli(cursor).atZone(zone)
            val next = instant.withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli()
            val until = minOf(endMs, next.coerceAtLeast(cursor + 1))
            val totalMs = (fractions[s.metadata.workId] ?: 0L) + until - cursor
            val whole = totalMs / 1000; fractions[s.metadata.workId] = totalMs % 1000
            if (whole > 0) { buckets += s.bucket.copy(dateKey = instant.toLocalDate().toString(), hour = instant.hour, seconds = whole); seconds += whole }
            cursor = until
        }
        return ListeningCheckpoint(buckets, if (seconds > 0) s.metadata.copy(seconds = seconds) else null)
    }
}
