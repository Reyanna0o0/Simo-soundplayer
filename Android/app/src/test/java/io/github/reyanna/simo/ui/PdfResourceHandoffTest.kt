package io.github.reyanna.simo.ui

import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PdfResourceHandoffTest {
    @Test fun cancellationAtTheIoReturnBoundaryClosesTheRegisteredResourceExactlyOnce() = runTest {
        val closed = mutableListOf<String>()
        val handoff = PdfResourceHandoff<String> { closed += it }
        var received = false
        val io = StandardTestDispatcher(testScheduler)
        val job = launch {
            val caller = currentCoroutineContext().job
            try {
                withContext(io) { handoff.own("renderer + copied PDF"); caller.cancel(); "result" }
                received = true
            } finally { handoff.close() }
        }
        runCurrent(); job.join()
        assertFalse(received); assertEquals(listOf("renderer + copied PDF"), closed)
        handoff.close(); assertEquals(1, closed.size)
    }
    @Test fun cancellingBeforeAcquisitionDoesNotCloseANonexistentResource() = runTest {
        var closed = false
        val handoff = PdfResourceHandoff<String> { closed = true }
        handoff.close(); assertFalse(closed)
    }
}
