package code.name.monkey.retromusic.streaming

/** Keeps an asynchronous disk restore subordinate to newer queue and playback commands. */
internal class StreamingQueueRestoreGate {
    var generation: Long = 0L
        private set
    private var pendingResume = false

    fun queueChanged() {
        generation++
        pendingResume = false
    }

    fun resumeBeforeLoad() {
        pendingResume = true
    }

    fun paused() {
        pendingResume = false
    }

    fun mayRestore(startGeneration: Long, hasQueue: Boolean): Boolean =
        generation == startGeneration && !hasQueue

    fun shouldPlayAfterRestore(startGeneration: Long, playWhenReady: Boolean): Boolean =
        generation == startGeneration && pendingResume && playWhenReady

    fun restored() {
        pendingResume = false
    }
}
