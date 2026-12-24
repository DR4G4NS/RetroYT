package code.name.monkey.retromusic.service

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class PlaybackRequestGateTest {
    @Test fun streamingTakeoverOrPauseDiscardsAnAlreadyPendingReadyCallback() {
        val gate = PlaybackRequestGate()
        val preparingLocal = gate.begin()
        var resumedLocal = false
        val ready = { if (gate.isCurrent(preparingLocal)) resumedLocal = true }
        gate.begin() // Explicit pause or Streaming takes ownership before STATE_READY.
        ready()
        assertFalse(resumedLocal)
        assertFalse(gate.isCurrent(preparingLocal))
    }

    @Test fun supersededQueuedPreparationCannotReplaceTheNewerTrack() {
        val gate = PlaybackRequestGate()
        val first = gate.begin() // Captured before launching asynchronous local preparation.
        val second = gate.begin()
        var selected = "none"
        if (gate.isCurrent(second)) selected = "new track"
        if (gate.isCurrent(first)) selected = "old track"
        assertEquals("new track", selected)
    }

    @Test fun restorationCanKeepItsRequestUntilANewerUserIntentCancelsSeekAndPlay() {
        val gate = PlaybackRequestGate()
        val playCommand = gate.begin()
        val restore = gate.current()
        assertEquals(playCommand, restore)
        assertTrue(gate.isCurrent(restore))
        gate.begin() // Pause/new queue while disk restoration is pending.
        assertFalse(gate.isCurrent(playCommand))
        assertFalse(gate.isCurrent(restore))
        val resume = gate.begin()
        assertTrue(gate.isCurrent(resume))
    }

    @Test fun requestsFromDifferentPlaybackThreadsRemainUniquelyOrdered() {
        val gate = PlaybackRequestGate()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val requests = executor.invokeAll(List(100) { Callable { gate.begin() } }).map { it.get() }
            assertEquals(100, requests.toSet().size)
            assertEquals(1, requests.count(gate::isCurrent))
            assertTrue(gate.isCurrent(requests.max()))
        } finally {
            executor.shutdownNow()
        }
    }
}
