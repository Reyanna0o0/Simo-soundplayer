package io.github.reyanna.simo.ui

import org.junit.Assert.*
import org.junit.Test

class SimoPageNavigationTest {
    @Test fun closingScriptImportReturnsToTheStillOpenSubtitleManager() {
        val pages = SimoPageNavigation(listOf("subtitles"))
        pages.open("subtitleManager"); pages.open("scriptImport")
        pages.dismiss("scriptImport")
        assertEquals("subtitleManager", pages.current)
        assertEquals("subtitles", pages.baseRoute)
        assertEquals(listOf("subtitleManager"), pages.overlays)
        pages.dismiss("subtitleManager")
        assertEquals(listOf("subtitles"), pages.routes)
    }
    @Test fun delayedDismissalFromAnOlderSheetCannotCloseTheNewEditor() {
        val pages = SimoPageNavigation(listOf("work"))
        pages.open("editWork"); pages.open("workCallProfile")
        pages.dismiss("editWork")
        assertEquals(listOf("work", "editWork", "workCallProfile"), pages.routes)
        pages.dismiss("workCallProfile")
        assertEquals("editWork", pages.current)
    }
    @Test fun NavigatingToAnotherBaseDiscardsThePriorModalChain() {
        val pages = SimoPageNavigation(listOf("subtitles", "subtitleManager", "scriptImport"))
        pages.open("root")
        pages.dismiss("scriptImport")
        assertEquals(listOf("root"), pages.routes)
    }
    @Test fun reopeningAnExistingRouteReturnsToItsOriginalLayer() {
        val pages = SimoPageNavigation(listOf("subtitles"))
        pages.open("subtitleManager"); pages.open("scriptImport"); pages.open("subtitleManager")
        assertEquals(listOf("subtitles", "subtitleManager"), pages.routes)
        pages.open("subtitleManager")
        assertEquals(1, pages.overlays.size)
    }
}
