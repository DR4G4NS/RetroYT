package code.name.monkey.retromusic.streaming

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import code.name.monkey.retromusic.BuildConfig

/** An occurrence, never a provider identifier or a signed URL, correlates UI, loader and renderer. */
internal object StreamingTiming {
    private val active = ThreadLocal<String>()
    private data class Request(val start: Long, var pendingTap: Boolean)
    private val requests = object : LinkedHashMap<String, Request>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Request>?) = size > 64
    }

    fun enabled() = BuildConfig.DEBUG || Log.isLoggable("RetroStreamingTiming", Log.DEBUG)
    fun begin(entry: String?, origin: String, start: Long = android.os.SystemClock.elapsedRealtime()) {
        if (entry == null || !enabled()) return
        synchronized(requests) { requests[entry] = Request(start, pendingTap = origin == "tap") }
        event(entry, "request origin=$origin")
    }
    fun resume(entry: String?, origin: String) {
        if (entry == null || !enabled()) return
        // A queue tap was logged before the controller connected. Retain that timestamp
        // through its initial play command, including a slow cold service connection.
        synchronized(requests) {
            val request = requests[entry]
            if (request?.pendingTap == true) {
                request.pendingTap = false
                return
            }
        }
        begin(entry, origin)
    }

    fun event(entry: String?, message: String) {
        if (entry == null || !enabled()) return
        val start = synchronized(requests) { requests[entry]?.start }
        val request = start?.let { "request=$it since_ms=${android.os.SystemClock.elapsedRealtime() - it}" } ?: "unrequested"
        Log.d("RetroStreamingTiming", "entry=$entry $request $message")
    }
    fun <T> forEntry(entry: String, block: () -> T): T {
        val previous = active.get()
        active.set(entry)
        return try { block() } finally { if (previous == null) active.remove() else active.set(previous) }
    }
    fun acquired(started: Long, acquired: Long) {
        val entry = active.get() ?: return
        event(entry, "resolver_wait_ms=${(acquired - started) / 1_000_000}")
    }
    fun extracted(started: Long) {
        event(active.get(), "extract_ms=${(System.nanoTime() - started) / 1_000_000}")
    }
}

@OptIn(UnstableApi::class)
internal class StreamingAnalytics : AnalyticsListener {
    private val window = Timeline.Window()
    private fun report(time: AnalyticsListener.EventTime, message: String) {
        if (time.windowIndex !in 0 until time.timeline.windowCount) return
        val extras = time.timeline.getWindow(time.windowIndex, window).mediaItem.mediaMetadata.extras
        StreamingTiming.event(extras?.getString(STREAMING_QUEUE_ENTRY_ID), message)
    }
    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) =
        report(eventTime, "audio_advancing")
    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) =
        report(eventTime, "first_frame")
    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
        report(eventTime, "dropped_frames=$droppedFrames interval_ms=$elapsedMs")
    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
        initializedTimestampMs: Long, initializationDurationMs: Long) = report(eventTime, "audio_decoder_ms=$initializationDurationMs")
    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
        initializedTimestampMs: Long, initializationDurationMs: Long) = report(eventTime, "video_decoder_ms=$initializationDurationMs")
}
