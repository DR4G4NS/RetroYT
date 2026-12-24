package code.name.monkey.retromusic.streaming

import android.media.MediaCodecList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.VideoStream

internal fun selectAudioStream(
    streams: List<AudioStream>,
    quality: StreamingQuality = StreamingQuality.MAXIMUM
): AudioStream? {
    val original = originalAudioStreams(streams)
    val known = original.filter { it.bitrateKbps() > 0 }
    if (known.isEmpty()) return original.firstOrNull()
    // Saver means the actual smallest rendition, including sources below the 48 kbps target.
    if (quality == StreamingQuality.DATA_SAVER) return known.minByOrNull { it.bitrateKbps() }
    val target = quality.targetBitrateKbps ?: return known.maxByOrNull { it.bitrateKbps() }
    return known.filter { it.bitrateKbps() <= target }.maxByOrNull { it.bitrateKbps() }
        ?: known.minByOrNull { it.bitrateKbps() }
}

internal fun originalAudioStreams(streams: List<AudioStream>): List<AudioStream> {
    val candidates = streams.filter {
        it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
            StreamingUrls.isAudioUrl(it.content) && it.format?.mimeType?.startsWith("audio/") == true
    }
    return candidates.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
        .ifEmpty { candidates }
}

internal fun selectVideoStream(streams: List<VideoStream>, quality: StreamingQuality,
    maxHeight: Int = Int.MAX_VALUE, supported: (VideoStream) -> Boolean = { true }): VideoStream? {
    val candidates = streams.filter(::isSupportedVideoStream).filter { it.videoHeight() > 0 && supported(it) }
    val target = if (quality == StreamingQuality.DATA_SAVER) candidates.minOfOrNull { it.videoHeight() }
        else minOf(maxHeight, quality.maxVideoHeight ?: Int.MAX_VALUE)
    val withinTarget = if (target == null) candidates else
        candidates.filter { it.videoHeight() <= target }.ifEmpty {
            candidates.minByOrNull { it.videoHeight() }?.let(::listOf).orEmpty()
        }
    return withinTarget.maxWithOrNull(compareBy<VideoStream> { it.videoHeight() }
        .thenBy { !it.isVideoOnly }.thenBy { it.format?.mimeType == "video/mp4" }.thenBy { it.bitrate })
}

private val streamingDecoders by lazy {
    runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder } }
        .getOrDefault(emptyList())
}

internal fun canDecodeStreamingVideo(stream: VideoStream): Boolean {
    val mime = when (stream.codec?.lowercase()?.substringBefore('.')) {
        "avc1", "avc3", "h264" -> "video/avc"
        "av01" -> "video/av01"
        "vp09", "vp9" -> "video/x-vnd.on2.vp9"
        "hev1", "hvc1" -> "video/hevc"
        else -> return true
    }
    val height = stream.videoHeight()
    val width = stream.width.takeIf { it > 0 } ?: return true
    if (streamingDecoders.isEmpty()) return true
    return streamingDecoders.any { decoder ->
        decoder.supportedTypes.any { it.equals(mime, ignoreCase = true) } && runCatching {
            val caps = decoder.getCapabilitiesForType(mime).videoCapabilities
            if (stream.fps > 0) caps.areSizeAndRateSupported(width, height, stream.fps.toDouble())
            else caps.isSizeSupported(width, height)
        }.getOrDefault(false)
    }
}

internal fun isSupportedVideoStream(stream: VideoStream): Boolean = stream.isUrl &&
    stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
    StreamingUrls.isAudioUrl(stream.content) && stream.format?.mimeType?.startsWith("video/") == true

internal fun VideoStream.videoHeight(): Int = height.takeIf { it > 0 } ?:
    Regex("^(\\d+)").find(resolution)?.groupValues?.get(1)?.toIntOrNull() ?: 0

internal fun AudioStream.bitrateKbps(): Int = when {
    averageBitrate > 0 -> averageBitrate
    bitrate > 0 -> (bitrate / 1000).coerceAtLeast(1)
    else -> 0
}
