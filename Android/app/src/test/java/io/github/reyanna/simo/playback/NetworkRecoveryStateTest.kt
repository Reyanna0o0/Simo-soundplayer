package io.github.reyanna.simo.playback

import org.junit.Assert.*
import org.junit.Test

class NetworkRecoveryStateTest {
    @Test fun reconnectRetainsFailedClockButManualPauseWins() {
        val state = NetworkRecoveryState()
        state.failed("a", 12_345, true)
        assertEquals(NetworkRecoveryState.Plan(12_345, true), state.plan("a", 0, false))
        state.cancelPlaybackIntent()
        assertEquals(NetworkRecoveryState.Plan(12_345, false), state.plan("a", 0, false))
    }
    @Test fun seekAfterFailureAndNewQueueDoNotRestoreStalePosition() {
        val state = NetworkRecoveryState()
        state.failed("a", 12_345, true); state.seek("b", 99_999)
        assertEquals(12_345L, state.plan("a", 0, false).positionMs)
        state.seek("a", 67_890)
        assertEquals(67_890L, state.plan("a", 0, false).positionMs)
        assertEquals(NetworkRecoveryState.Plan(4_000, false), state.plan("b", 4_000, false))
        state.clear()
        assertEquals(NetworkRecoveryState.Plan(3_000, true), state.plan("a", 3_000, true))
    }
}
