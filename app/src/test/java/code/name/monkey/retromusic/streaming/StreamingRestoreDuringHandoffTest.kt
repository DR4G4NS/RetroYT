package code.name.monkey.retromusic.streaming

import android.app.Application
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StreamingRestoreDuringHandoffTest {
    @Test fun localSourceSwitchWhileLibraryIsLoadingDoesNotMarkItsSavedQueueAsCleared() {
        // Do not start the foreground service or network: exercise the actual handoff
        // boundary with the empty ExoPlayer that exists before library.load() completes.
        val service = StreamingPlaybackService()
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            StreamingPlaybackService::class.java.getDeclaredField("player").apply {
                isAccessible = true
                set(service, player)
            }
            val gate = StreamingPlaybackService::class.java.getDeclaredField("restoreGate").run {
                isAccessible = true
                get(service) as StreamingQueueRestoreGate
            }
            val loadingGeneration = gate.generation
            gate.resumeBeforeLoad()
            StreamingPlaybackService::class.java.getDeclaredMethod("relinquishMediaSession").apply {
                isAccessible = true
                invoke(service)
            }
            assertEquals(loadingGeneration, gate.generation)
            assertTrue(gate.mayRestore(loadingGeneration, hasQueue = false))
            val snapshot = StreamingPlaybackService::class.java.getDeclaredMethod("snapshot").run {
                isAccessible = true
                invoke(service)
            }
            assertNull("An uninitialized queue must never overwrite the saved library", snapshot)
        } finally { player.release() }
    }
}
