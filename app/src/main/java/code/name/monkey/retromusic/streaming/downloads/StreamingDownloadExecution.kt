package code.name.monkey.retromusic.streaming.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Foreground denial changes notification delivery, not the download's result. */
internal class StreamingDownloadExecution {
    var foregroundAllowed = true
        private set

    suspend fun updateNotification(foreground: suspend () -> Unit, background: () -> Unit) {
        if (foregroundAllowed) {
            try {
                foreground()
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                foregroundAllowed = false
            } catch (_: SecurityException) {
                foregroundAllowed = false
            }
            currentCoroutineContext().ensureActive()
        }
        background()
    }

    // Stay below JobScheduler's ordinary execution window even when promotion is
    // unavailable. Transfer cancellation preserves its validated source checkpoint.
    suspend fun <T : Any> runSlice(action: suspend () -> T): T? = withTimeoutOrNull(RUN_WINDOW_MS) { action() }

    // Encoding starts in a fresh worker slice. A promoted long-running worker gets
    // its own budget; foreground denial keeps the ordinary scheduler window bounded.
    suspend fun <T : Any> runConversion(action: suspend () -> T): T? =
        withTimeoutOrNull(if (foregroundAllowed) CONVERSION_WINDOW_MS else RUN_WINDOW_MS) { action() }

    companion object {
        const val RUN_WINDOW_MS = 8 * 60 * 1000L
        const val CONVERSION_WINDOW_MS = 30 * 60 * 1000L
        private const val MAX_RUN_ATTEMPTS = 8

        fun canRetryCheckpoint(attempt: Int) = attempt in 0 until MAX_RUN_ATTEMPTS - 1
        fun canRetryNetwork(attempt: Int) = attempt in 0 until 3
    }
}
