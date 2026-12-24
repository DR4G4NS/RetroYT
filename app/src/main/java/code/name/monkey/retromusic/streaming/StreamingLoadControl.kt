package code.name.monkey.retromusic.streaming

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

@OptIn(UnstableApi::class)
internal class StreamingLoadControl(private val fullyBuffered: () -> Boolean = { false },
    private val profile: () -> StreamingBufferProfile) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    20_000, 90_000, 800, 4_000, 16 * 1024 * 1024, true, 0, false
) {
    // This service gives each player its own LoadControl. Track the actual decision after
    // applying the playout-time and byte caps, including non-unit playback speeds.
    private var loadingCurrent = false

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        // A mobile/saver cap bounds speculative data use without shortening the rebuffer reserve.
        val bufferedMs = Util.getPlayoutDurationForMediaDuration(
            parameters.bufferedDurationUs, parameters.playbackSpeed) / 1000
        val policy = profile()
        val loading = super.shouldContinueLoading(parameters)
        loadingCurrent = loading && bufferedMs < policy.forwardMs &&
            (!policy.video || bufferedMs < policy.rebufferMs ||
                allocator.totalBytesAllocated < 16 * 1024 * 1024)
        return loadingCurrent
    }

    override fun shouldContinuePreloading(timeline: androidx.media3.common.Timeline,
        mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId, bufferedDurationUs: Long): Boolean =
        fullyBuffered() || !loadingCurrent

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val policy = profile()
        val neededMs = if (parameters.rebuffering) policy.rebufferMs else policy.startMs
        return Util.getPlayoutDurationForMediaDuration(parameters.bufferedDurationUs,
            parameters.playbackSpeed) >= neededMs * 1000L
    }
}

@OptIn(UnstableApi::class)
internal class StreamingLoadErrorPolicy : DefaultLoadErrorHandlingPolicy(6) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        // Keep Media3's parser/range/cleartext failures terminal. Connectivity and signed-URL
        // refreshes get a bounded exponential recovery instead of a tight retry loop.
        if (super.getRetryDelayMsFor(loadErrorInfo) == C.TIME_UNSET) return C.TIME_UNSET
        val causes = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.take(12).toList()
        if (causes.any { it is StreamingRenditionChanged || it is StreamingUrlExpired }) return C.TIME_UNSET
        val failure = causes.filterIsInstance<StreamingException>().firstOrNull()
        if (failure != null && failure.failure != StreamingFailure.NETWORK &&
            failure.failure != StreamingFailure.SERVICE) return C.TIME_UNSET
        return streamingRetryDelayMs(loadErrorInfo.errorCount) ?: C.TIME_UNSET
    }
}
