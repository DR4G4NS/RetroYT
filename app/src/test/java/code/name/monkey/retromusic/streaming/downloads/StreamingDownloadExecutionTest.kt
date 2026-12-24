package code.name.monkey.retromusic.streaming.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingDownloadExecutionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun foregroundDenialContinuesAndLaterProgressUsesNormalNotifications() = runTest {
        val execution = StreamingDownloadExecution()
        var promotions = 0
        var notifications = 0
        repeat(3) {
            execution.updateNotification({ promotions++; throw IllegalStateException("Background restriction") }) {
                notifications++
            }
        }
        assertEquals(1, promotions)
        assertEquals(3, notifications)
        assertFalse(execution.foregroundAllowed)
    }

    @Test fun successfulPromotionKeepsForegroundProgress() = runTest {
        val execution = StreamingDownloadExecution()
        var promotions = 0
        var notifications = 0
        repeat(2) { execution.updateNotification({ promotions++ }) { notifications++ } }
        assertEquals(2, promotions)
        assertEquals(0, notifications)
        assertTrue(execution.foregroundAllowed)
    }

    @Test fun foregroundPermissionDenialCanFinishAsScheduledWork() = runTest {
        val execution = StreamingDownloadExecution()
        var continued = false
        execution.updateNotification({ throw SecurityException("Foreground prerequisite revoked") }) { continued = true }
        assertTrue(continued)
        assertFalse(execution.foregroundAllowed)
    }

    @Test fun cancellationIsNotSwallowedAsForegroundDenial() = runTest {
        val execution = StreamingDownloadExecution()
        var notified = false
        try {
            execution.updateNotification({ throw CancellationException("Cancelled by user") }) { notified = true }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertFalse(notified)
        assertTrue(execution.foregroundAllowed)
    }

    @Test fun unrelatedForegroundErrorsStillPropagate() = runTest {
        val execution = StreamingDownloadExecution()
        var notified = false
        try {
            execution.updateNotification({ throw IOException("Database unavailable") }) { notified = true }
            fail("Expected original error")
        } catch (_: IOException) { }
        assertFalse(notified)
        assertTrue(execution.foregroundAllowed)
    }

    @Test fun deadlineStopsWorkClosesResourcesAndKeepsItsCheckpoint() = runTest {
        val checkpoint = temporary.newFile("source.partial")
        val execution = StreamingDownloadExecution()
        var closed = false
        val outcome = execution.runSlice {
            try {
                checkpoint.writeText("validated partial bytes")
                delay(StreamingDownloadExecution.RUN_WINDOW_MS + 1)
                checkpoint.appendText("unreachable")
                "complete"
            } finally { closed = true }
        }
        assertNull(outcome)
        assertTrue(closed)
        assertEquals("validated partial bytes", checkpoint.readText())
        assertEquals(8 * 60 * 1000L, testScheduler.currentTime)
    }

    @Test fun externalCancellationDoesNotBecomeACheckpointRetry() = runTest {
        val execution = StreamingDownloadExecution()
        var returned = false
        var closed = false
        val worker = launch {
            execution.runSlice { try { awaitCancellation() } finally { closed = true } }
            returned = true
        }
        runCurrent()
        worker.cancelAndJoin()
        assertTrue(closed)
        assertFalse(returned)
    }

    @Test fun nestedOperationTimeoutIsNotConfusedWithTheRunDeadline() = runTest {
        val execution = StreamingDownloadExecution()
        try {
            execution.runSlice { withTimeout(10) { delay(100); "complete" } }
            fail("Expected nested timeout")
        } catch (_: TimeoutCancellationException) { }
        assertEquals(10L, testScheduler.currentTime)
    }

    @Test fun automaticNetworkAndCheckpointRetriesAreFinite() {
        assertEquals(7, (0..1000).count { StreamingDownloadExecution.canRetryCheckpoint(it) })
        assertEquals(3, (0..1000).count { StreamingDownloadExecution.canRetryNetwork(it) })
        assertFalse(StreamingDownloadExecution.canRetryCheckpoint(-1))
        assertFalse(StreamingDownloadExecution.canRetryNetwork(-1))
    }

    @Test fun conversionHasItsOwnBudgetAfterALongTransfer() = runTest {
        val execution = StreamingDownloadExecution()
        assertEquals("source", execution.runSlice { delay(7 * 60 * 1000L); "source" })
        assertEquals("encoded", execution.runConversion { delay(9 * 60 * 1000L); "encoded" })
        assertEquals(16 * 60 * 1000L, testScheduler.currentTime)
    }

    @Test fun conversionWithoutForegroundRemainsWithinSchedulerBudget() = runTest {
        val execution = StreamingDownloadExecution()
        execution.updateNotification({ throw IllegalStateException("denied") }) { }
        assertNull(execution.runConversion { delay(9 * 60 * 1000L); "encoded" })
        assertEquals(StreamingDownloadExecution.RUN_WINDOW_MS, testScheduler.currentTime)
    }
}
