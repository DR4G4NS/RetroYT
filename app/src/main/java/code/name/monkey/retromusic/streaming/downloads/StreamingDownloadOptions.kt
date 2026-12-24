package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.streaming.StreamingDownloadFormat

/** One useful MP4 choice per resolution/frame rate; original audio stays independently selectable. */
internal fun selectStreamingDownloadFormats(formats: List<StreamingDownloadFormat>): List<StreamingDownloadFormat> {
    val audio = formats.filter { !it.hasVideo }
    val video = formats.filter { it.hasVideo && it.mimeType == "video/mp4" }
        .groupBy { Triple(it.mimeType, it.height, it.fps.coerceAtLeast(0)) }
        .values.map { candidates ->
            val best = candidates.maxBy { it.bitrateKbps }
            val progressive = candidates.filter { it.hasAudio && it.audioUrl == null }
                .maxByOrNull { it.bitrateKbps }
            // Avoid a second transfer/mux when the complete source is within 10% of the
            // highest bitrate. Unknown quality prefers a complete, playable source.
            if (progressive != null && (best.bitrateKbps <= 0 ||
                    progressive.bitrateKbps.toLong() * 100 >= best.bitrateKbps.toLong() * 90)) progressive
            else best
        }.sortedWith(compareBy<StreamingDownloadFormat> { it.height }.thenBy { it.fps })
    return audio + video
}
