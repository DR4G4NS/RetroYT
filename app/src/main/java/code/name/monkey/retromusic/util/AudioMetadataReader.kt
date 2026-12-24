package code.name.monkey.retromusic.util

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.annotation.WorkerThread
import code.name.monkey.retromusic.model.Song
import org.jaudiotagger.audio.AudioFileIO
import java.io.File
import java.util.Locale

/** Shared, bounded metadata cache for the details dialog and every local player style. */
object AudioMetadataReader {
    data class FileInfo(
        val name: String,
        val path: String?,
        val sizeBytes: Long?,
        val modifiedAt: Long?,
        val quality: AudioQualityInfo,
    )

    private data class CacheKey(val path: String, val size: Long, val modifiedAt: Long)
    private val cache = object : LinkedHashMap<CacheKey, FileInfo>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, FileInfo>?): Boolean = size > 32
    }

    @WorkerThread
    fun read(song: Song): FileInfo {
        val file = File(song.data)
        if (!file.isFile) return FileInfo(song.title, null, null, null,
            AudioQualityInfo(durationMs = song.duration.takeIf { it > 0L }))
        val key = CacheKey(file.absolutePath, file.length(), file.lastModified())
        synchronized(cache) { cache[key]?.let { return it } }
        var quality = readTags(file)
        if (quality.bitrateKbps == null || quality.sampleRateHz == null || quality.durationMs == null) {
            quality = quality.mergeFallback(readPlatform(file))
        }
        quality = quality.mergeFallback(AudioQualityInfo(
            format = file.extension.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
            durationMs = song.duration.takeIf { it > 0L },
        )).estimateMissingBitrate(key.size)
        val result = FileInfo(file.name, file.absolutePath, key.size, key.modifiedAt, quality)
        synchronized(cache) { cache[key] = result }
        return result
    }

    private fun readTags(file: File): AudioQualityInfo = try {
        val header = AudioFileIO.read(file).audioHeader
        AudioQualityInfo(
            format = header.format?.takeIf { it.isNotBlank() },
            durationMs = (header.preciseTrackLength * 1000.0)
                .takeIf { it.isFinite() && it > 0.0 }?.toLong(),
            bitrateKbps = header.bitRate?.toLongOrNull()?.takeIf { it > 0L },
            sampleRateHz = header.sampleRate?.toIntOrNull()?.takeIf { it > 0 },
            bitsPerSample = header.bitsPerSample.takeIf { header.isLossless && it > 0 },
        )
    } catch (_: Exception) {
        AudioQualityInfo()
    }

    private fun readPlatform(file: File): AudioQualityInfo {
        var info = AudioQualityInfo()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("audio/")) continue
                info = AudioQualityInfo(
                    durationMs = if (format.containsKey(MediaFormat.KEY_DURATION))
                        format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0L }?.div(1000L) else null,
                    bitrateKbps = if (format.containsKey(MediaFormat.KEY_BIT_RATE))
                        format.getInteger(MediaFormat.KEY_BIT_RATE).takeIf { it > 0 }?.toLong()?.div(1000L) else null,
                    sampleRateHz = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } else null,
                )
                break
            }
        } catch (_: Exception) {
            // Unsupported/partially indexed files still have tags or MediaStore fallback metadata.
        } finally {
            extractor.release()
        }
        if (info.bitrateKbps != null && info.durationMs != null && info.sampleRateHz != null) return info
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            info = info.mergeFallback(AudioQualityInfo(
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0L },
                bitrateKbps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toLongOrNull()?.takeIf { it > 0L }?.div(1000L),
                sampleRateHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                        ?.toIntOrNull()?.takeIf { it > 0 } else null,
            ))
        } catch (_: Exception) {
            // Unknown properties are rendered as unknown rather than invented quality values.
        } finally {
            retriever.release()
        }
        return info
    }
}
