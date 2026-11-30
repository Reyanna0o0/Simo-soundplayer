package io.github.reyanna.simo.ui

import org.junit.Assert.*
import org.junit.Test

class MediaSelectionSessionTest {
    @Test fun presentationDismissalDoesNotDiscardPendingResult() {
        val session = MediaSelectionSession<String>()
        val request = session.begin("avatar")!!
        // Android's Activity result may be delivered after its native picker is no longer visible.
        assertEquals("avatar", session.complete(request)); assertNull(session.complete(request))
    }
    @Test fun cancelsLateResultsWithoutTouchingNewTarget() {
        val session = MediaSelectionSession<String>()
        val first = session.begin("cover")!!; session.cancel(first)
        val second = session.begin("avatar")!!
        assertNull(session.complete(first)); session.cancel(first)
        assertEquals("avatar", session.complete(second))
    }
    @Test fun duplicatePresentationCannotReplaceOriginalTarget() {
        val session = MediaSelectionSession<String>()
        val first = session.begin("work:1")!!
        assertNull(session.begin("work:2")); assertTrue(session.isCurrent(first))
        assertEquals("work:1", session.complete(first))
    }
}
