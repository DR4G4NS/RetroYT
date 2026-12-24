package code.name.monkey.retromusic.streaming

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingQueueRestoreGateTest {
    @Test fun launchingAppRestoresPausedButAnExplicitEarlyResumeCanPlay() {
        val gate = StreamingQueueRestoreGate()
        val loading = gate.generation
        assertTrue(gate.mayRestore(loading, hasQueue = false))
        assertFalse(gate.shouldPlayAfterRestore(loading, playWhenReady = false))
        gate.resumeBeforeLoad()
        assertTrue(gate.shouldPlayAfterRestore(loading, playWhenReady = true))
        gate.restored()
        assertFalse(gate.shouldPlayAfterRestore(loading, playWhenReady = true))
    }

    @Test fun pauseStopOrLocalPlaybackCancelsEarlyResumeWithoutDiscardingTheSavedQueue() {
        val gate = StreamingQueueRestoreGate()
        val loading = gate.generation
        gate.resumeBeforeLoad()
        gate.paused() // STOP can leave ExoPlayer.playWhenReady=true.
        assertTrue(gate.mayRestore(loading, hasQueue = false))
        assertFalse(gate.shouldPlayAfterRestore(loading, playWhenReady = true))
    }

    @Test fun clearAndReplacementDuringLoadCannotResurrectOldItemsOrPlayback() {
        val gate = StreamingQueueRestoreGate()
        val loading = gate.generation
        gate.resumeBeforeLoad()
        gate.queueChanged() // Clear must win even though the resulting queue remains empty.
        assertFalse(gate.mayRestore(loading, hasQueue = false))
        assertFalse(gate.shouldPlayAfterRestore(loading, playWhenReady = true))
        assertFalse(gate.mayRestore(gate.generation, hasQueue = true))
    }
}
