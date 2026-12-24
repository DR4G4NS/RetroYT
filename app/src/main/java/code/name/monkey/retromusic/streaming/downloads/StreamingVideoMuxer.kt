package code.name.monkey.retromusic.streaming.downloads

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Copy AVC/AAC samples into MP4, keeping the source quality and timestamps intact. */
internal object StreamingVideoMuxer {
    suspend fun mux(video: File, audio: File, target: File, progress: suspend (Long, Long) -> Unit) =
        withContext(Dispatchers.IO) {
            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            var started = false
            var finished = false
            try {
                val spaceNeeded = video.length() + audio.length() + 16L * 1024 * 1024
                if (target.parentFile!!.usableSpace < spaceNeeded) {
                    throw StreamingDownloadPermanentException("Insufficient storage for merged video", "storage")
                }
                videoExtractor.setDataSource(video.absolutePath)
                audioExtractor.setDataSource(audio.absolutePath)
                fun select(extractor: MediaExtractor, prefix: String): MediaFormat {
                    val index = (0 until extractor.trackCount).firstOrNull {
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
                    } ?: throw IOException("Missing $prefix track")
                    extractor.selectTrack(index)
                    return extractor.getTrackFormat(index)
                }
                val videoFormat = select(videoExtractor, "video/")
                val audioFormat = select(audioExtractor, "audio/")
                val output = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = output
                val videoTrack = output.addTrack(videoFormat)
                val audioTrack = output.addTrack(audioFormat)
                output.start()
                started = true
                val configuredSize = listOf(videoFormat, audioFormat).map {
                    if (it.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) it.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
                }.maxOrNull() ?: 0
                val buffer = ByteBuffer.allocateDirect(configuredSize.coerceIn(2 * 1024 * 1024, 32 * 1024 * 1024))
                val info = MediaCodec.BufferInfo()
                val duration = if (videoFormat.containsKey(MediaFormat.KEY_DURATION))
                    videoFormat.getLong(MediaFormat.KEY_DURATION) else 0L
                // AAC priming samples can have negative presentation times. They are
                // still samples; only the track index/read result identifies EOF.
                var videoDone = videoExtractor.sampleTrackIndex < 0
                var audioDone = audioExtractor.sampleTrackIndex < 0
                var videoSamples = 0L
                var audioSamples = 0L
                var lastUpdate = 0L
                while (!videoDone || !audioDone) {
                    currentCoroutineContext().ensureActive()
                    val useVideo = !videoDone && (audioDone || videoExtractor.sampleTime <= audioExtractor.sampleTime)
                    val extractor = if (useVideo) videoExtractor else audioExtractor
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) {
                        if (useVideo) videoDone = true else audioDone = true
                        continue
                    }
                    if (size > buffer.capacity()) throw IOException("Video sample exceeds the muxing buffer")
                    val timeUs = extractor.sampleTime
                    if (useVideo && timeUs < 0) throw IOException("Negative video sample timestamp")
                    // MediaMuxer requires nonnegative timestamps. Drop only AAC's
                    // preroll; leave the remaining audio/video timestamps in sync.
                    if (size > 0 && timeUs >= 0) {
                        info.set(0, size, timeUs,
                            if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                                MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        output.writeSampleData(if (useVideo) videoTrack else audioTrack, buffer, info)
                        if (useVideo) videoSamples++ else audioSamples++
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastUpdate >= 600) { progress(timeUs.coerceAtLeast(0), duration); lastUpdate = now }
                    if (!extractor.advance()) {
                        if (useVideo) videoDone = true else audioDone = true
                    }
                }
                if (videoSamples == 0L || audioSamples == 0L) throw IOException("Merged video has an empty media track")
                output.stop()
                started = false
                output.release()
                muxer = null
                currentCoroutineContext().ensureActive()
                validate(target, buffer)
                finished = true
            } finally {
                try {
                    if (started) runCatching { muxer?.stop() }
                    runCatching { muxer?.release() }
                    runCatching { videoExtractor.release() }
                    runCatching { audioExtractor.release() }
                } finally {
                    if (!finished) runCatching { target.delete() }
                }
            }
        }

    /** A successful stop alone can leave an MP4 containing an empty sample table. */
    private fun validate(file: File, buffer: ByteBuffer) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (prefix in listOf("video/", "audio/")) {
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
                } ?: throw IOException("Merged video is missing its $prefix track")
                extractor.selectTrack(track)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                buffer.clear()
                if (extractor.sampleTrackIndex != track || extractor.readSampleData(buffer, 0) <= 0) {
                    throw IOException("Merged video has an unreadable $prefix sample table")
                }
                extractor.unselectTrack(track)
            }
        } finally {
            extractor.release()
        }
    }
}
