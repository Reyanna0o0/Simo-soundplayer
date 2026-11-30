package io.github.reyanna.simo.playback

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackBackupBarrierTest {
    @Test fun snapshotWaitsForTheFinalCheckpointAndNestedOperationsKeepTheLock() = runBlocking {
        val gate = PlaybackBackupBarrier(); val events = mutableListOf<String>()
        gate.run(quiesce = { assertTrue(gate.isLocked); events += "paused-and-flushed" }) {
            assertTrue(gate.isLocked); events += "snapshot"
            gate.run(quiesce = {}, operation = { assertTrue(gate.isLocked) })
            assertTrue(gate.isLocked)
        }
        assertEquals(listOf("paused-and-flushed", "snapshot"), events)
        assertFalse(gate.isLocked)
    }
    @Test fun failureNeverLeavesPlaybackLockedOrRunsTheSnapshotBeforeFlush() = runBlocking {
        val gate = PlaybackBackupBarrier(); var snapshotStarted = false
        assertNotNull(runCatching { gate.run(quiesce = { error("flush failed") }, operation = { snapshotStarted = true }) }.exceptionOrNull())
        assertFalse(snapshotStarted); assertFalse(gate.isLocked)
        assertNotNull(runCatching { gate.run(quiesce = {}, operation = { error("write failed") }) }.exceptionOrNull())
        assertFalse(gate.isLocked)
    }
    @Test fun cancellationReleasesTheBarrier() = runBlocking {
        val gate = PlaybackBackupBarrier(); val entered = CompletableDeferred<Unit>()
        val job = launch { gate.run(quiesce = {}) { entered.complete(Unit); awaitCancellation() } }
        entered.await(); assertTrue(gate.isLocked)
        job.cancelAndJoin(); assertFalse(gate.isLocked)
    }
}
