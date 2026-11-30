package io.github.reyanna.simo.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackPoliciesTest {
    @Test fun manualPauseSurvivesDelayedInterruptionEnd() {
        val policy = PlaybackInterruptionState()
        policy.requestPlayback("a"); policy.begin("a", true); policy.cancelPlaybackIntent()
        assertFalse(policy.end("a", true, true))
    }
    @Test fun backgroundEndCannotResumeAfterForegrounding() {
        val policy = PlaybackInterruptionState()
        policy.requestPlayback("a"); policy.begin("a", true)
        assertFalse(policy.end("a", true, false)); assertFalse(policy.end("a", true, true))
    }
    @Test fun matchingForegroundIntentMayResume() {
        val policy = PlaybackInterruptionState()
        policy.requestPlayback("a"); policy.begin("a", true)
        assertTrue(policy.end("a", true, true)); assertFalse(policy.end("a", true, true))
    }
    @Test fun newItemCancelsOldInterruption() {
        val policy = PlaybackInterruptionState()
        policy.requestPlayback("a"); policy.begin("a", true); policy.requestPlayback("b")
        assertFalse(policy.end("a", true, true)); assertFalse(policy.end("b", true, true))
    }
    @Test fun speakerPermissionIsPerContinuousPlaybackAndRoute() {
        val policy = SpeakerProtectionPolicy()
        policy.updateRoute(SpeakerProtectionPolicy.Route.SPEAKER, "speaker", 0)
        policy.beginPlayback("audio", 0)
        policy.volumeChanged(.2f, .5f, "speaker", 749); assertTrue(policy.isMuted)
        policy.volumeChanged(.2f, .5f, "speaker", 750); assertFalse(policy.isMuted)
        policy.beginPlayback("video", 800); policy.endPlayback("audio"); assertFalse(policy.isMuted)
        policy.endPlayback("video"); assertTrue(policy.isMuted)
        policy.beginPlayback("audio", 900); assertTrue(policy.isMuted)
        policy.updateRoute(SpeakerProtectionPolicy.Route.OTHER, "headphones", 1000); assertFalse(policy.isMuted)
        policy.updateRoute(SpeakerProtectionPolicy.Route.SPEAKER, "speaker", 1100); assertTrue(policy.isMuted)
    }
    @Test fun noPreauthorizationFromPausedOrUnchangedVolume() {
        val policy = SpeakerProtectionPolicy()
        policy.updateRoute(SpeakerProtectionPolicy.Route.SPEAKER, "speaker", 0)
        policy.allowCurrentSpeakerPlayback(); policy.volumeChanged(.2f, .8f, "speaker", 1000)
        policy.beginPlayback("audio", 1100); assertTrue(policy.isMuted)
        policy.volumeChanged(1f, 1f, "speaker", 2000); assertTrue(policy.isMuted)
        policy.volumeChanged(.2f, .8f, "old-route", 2000); assertTrue(policy.isMuted)
        policy.allowCurrentSpeakerPlayback(); assertFalse(policy.isMuted)
    }
    @Test fun sleepTimerTargetsOccurrenceAndCancelsUnreachableTarget() {
        val timer = SleepTimer.EndOfQueueItem("second-occurrence")
        assertFalse(timer.shouldStop(0, "first-occurrence"))
        assertTrue(timer.shouldStop(0, "second-occurrence"))
        assertEquals(SleepTimer.Off, timer.retainingValidTarget(listOf("second-occurrence", "third"), 1))
        assertEquals(1L, SleepTimer.Deadline(1500).remainingSeconds(501))
        assertTrue(SleepTimer.Deadline(1500).shouldStop(1500))
    }
    @Test fun tuningAndResumeBoundaryMatchReference() {
        assertEquals(-31.76665f, AudioMath.cents432, .0001f)
        assertEquals(.5f, AudioMath.pitchRatio(-1200f), .00001f)
        assertEquals(0L, ResumePolicy.resumePosition(4999, 120000))
        assertEquals(5000L, ResumePolicy.resumePosition(5000, 120000))
        assertEquals(0L, ResumePolicy.resumePosition(110000, 120000))
        assertTrue(ResumePolicy.shouldMarkListened(108000, 120000))
    }
}
