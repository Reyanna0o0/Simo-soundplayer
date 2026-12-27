package io.github.reyanna.simo.catalog

import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.*
import io.github.reyanna.simo.importing.*
import org.junit.Assert.*
import org.junit.Test

class UnifiedPolicyTest {
    @Test fun skippedTracksUseTheirOwnLastSeekEvenBeforeDiskWrite() {
        val clock = TrackProgress()
        val one = QueueItem(MediaRef.Track(1),1,"Work","A",durationMs=120000,savedPositionMs=24000)
        val two = one.copy(mediaRef=MediaRef.Track(2),networkSourceId="SMB",savedPositionMs=0)
        assertEquals(24000L,clock.resume(one))
        clock.record(one,44000,one.durationMs)
        clock.record(two,73000,two.durationMs)
        assertEquals(44000L,clock.resume(one.copy(occurrenceId="again")))
        assertEquals(73000L,clock.resume(two))
        clock.record(one,0,120000)
        assertEquals(0L,clock.resume(one))
        clock.record(two,110000,120000)
        assertEquals(0L,clock.resume(two))
        assertNull(adjacentIndex(0,2,-1,false))
        assertEquals(1,adjacentIndex(0,2,-1,true))
        assertEquals(0,adjacentIndex(1,2,-1,false))
        assertNull(adjacentIndex(0,1,-1,true))
    }
    @Test fun stalledClockNeverRetriesWhileBufferingOrPausedAndRetriesOnlyOnce() {
        val guard=PlaybackClockGuard()
        val wait=PlaybackClockGuard.Action.WAIT
        assertEquals(wait,guard.check("A",46000,0,true,false))
        assertEquals(wait,guard.check("A",46000,60000,true,false))
        assertEquals(wait,guard.check("A",46000,61000,true,true))
        assertEquals(PlaybackClockGuard.Action.RETRY,guard.check("A",46000,65000,true,true))
        assertEquals(wait,guard.check("A",46000,70000,true,false))
        assertEquals(PlaybackClockGuard.Action.STOP,guard.check("A",46000,75000,true,true))
        assertEquals(wait,guard.check("A",46000,99000,false,true))
        assertEquals(wait,guard.check("B",46000,199000,true,true))
    }

    private class Reader(val fail:NetworkFailure?=null,etag:String="v1"): NetworkReadSession {
        override val metadata=NetworkMetadata(ResourceRevision(999999L,etag))
        var closed=false
        val offsets=mutableListOf<Long>()
        override fun readRange(offset:Long,length:Int):ByteArray {
            offsets+=offset
            if (fail!=null) throw NetworkAccessException(fail)
            return ByteArray(length) { ((it+offset)%127).toByte() }
        }
        override fun close() { closed=true }
    }
    @Test fun oneReconnectRestartsAtSameOffsetWithSmallerFirstRead() {
        val old=Reader(NetworkFailure.TIMEOUT)
        val fresh=Reader()
        PlaybackRanges(old,{fresh},{ }).use {
            assertEquals(128*1024,it.next(3456L,500000).size)
            assertEquals(listOf(3456L),old.offsets)
            assertEquals(old.offsets,fresh.offsets)
            assertEquals(256*1024,it.next(3456L+128*1024,500000).size)
            assertEquals(57,it.next(999942,57).size)
        }
        assertTrue(old.closed && fresh.closed)
    }
    @Test fun noRetryForCancellationAuthOrChangedRevision() {
        for (failure in listOf(NetworkFailure.CHANGED,NetworkFailure.CANCELLED,NetworkFailure.AUTHENTICATION,NetworkFailure.PERMISSION)) {
            PlaybackRanges(Reader(failure),{error("unexpected reopen")},{ }).use {
                assertEquals(failure,assertThrows(NetworkAccessException::class.java) { it.next(81,41) }.reason)
            }
        }
        val changed=Reader(etag="v2")
        PlaybackRanges(Reader(NetworkFailure.UNAVAILABLE),{changed},{ }).use {
            assertEquals(NetworkFailure.CHANGED,assertThrows(NetworkAccessException::class.java) { it.next(200,31) }.reason)
        }
        assertTrue(changed.offsets.isEmpty())
    }
    @Test fun stableDirectoryOrderAndMergedFavoriteCounts() {
        val moved=mergingDirectoryOrder(listOf("A","B","C"),listOf("C","A"))
        assertEquals(listOf("C","B","A"),moved)
        assertEquals(listOf("C","B","A","Z"),directoryOrder(listOf("B","Z","A","C"),moved))
        val work=WorkRecord(id=1,title="A",sourceId=1,favorite=true)
        val row=CatalogItem("a",null,null,listOf(work,work.copy(id=2)),emptyList())
        val other=row.copy(key="b",works=listOf(work.copy(id=3)))
        val library=LibrarySnapshot(favoriteMembership=mapOf(1L to setOf(2L),2L to setOf(2L,3L),3L to setOf(2L)))
        val groups=catalogFavorites(listOf(row,other),library)
        assertEquals(listOf(row,other),groups[2L])
        assertEquals(listOf(row),groups[3L])
        assertEquals(1,catalogFavorites(listOf(row),library).getValue(2L).size)
    }
    @Test fun versionFoldersOutrankDisplayGroupsAndAmbiguousVttStaysVisible() {
        val files=listOf("work/WAV/SEあり/01.wav","work/MP3/SEなし/01.mp3")
        val tracks=files.mapIndexed { i,path -> TrackRecord(id=i+1L,workId=1,fileName=path.substringAfterLast('/'),
            filePath="network-track:$i",fileType=path.substringAfterLast('.'),relativePath=path,categoryOverride=if(i==0)"main" else "edited") }
        assertEquals(listOf(tracks.first()),AutomaticPDFScripts.scope(tracks,"work/台本/SEあり/01.txt","work"))
        val selected=AutomaticSidecars.matches(files,listOf("work/WAV/SEあり/01.wav.ja.vtt","work/MP3/SEなし/01.vtt"))
        assertEquals(files.toSet(),selected.keys)
        val pair = listOf("work/WAV/SEあり/01.ja-JP.webvtt","work/WAV/SEあり/01.zh_Hans.webvtt")
        val matched = AutomaticSidecars.matches(files, pair).getValue(files.first())
        assertNotNull(AutomaticSidecars.pair(matched,pair).secondary)
        assertTrue(AutomaticSidecars.matches(files,listOf("work/字幕/01.vtt")).isEmpty())
    }
}
