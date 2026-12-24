package code.name.monkey.retromusic.streaming.downloads

import androidx.annotation.Keep
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.ceil

/** JNI entry points are kept by R8; the encoder is built from the included LGPL source. */
@Keep
internal object StreamingNativeLame {
    val available: Boolean by lazy {
        try { System.loadLibrary("retroyt_lame"); true }
        catch (_: UnsatisfiedLinkError) { false }
        catch (_: SecurityException) { false }
    }
    external fun open(sampleRate: Int, outputRate: Int, channels: Int, bitrate: Int): Long
    external fun encode(handle: Long, pcm: ByteBuffer, offset: Int, frames: Int, encoding: Int, output: ByteArray): Int
    external fun finish(handle: Long, output: ByteArray): Int
    external fun close(handle: Long)
}

internal interface StreamingPcmEncoder : Closeable {
    fun write(pcm: ByteBuffer, encoding: Int = 2)
    fun finish()
}

/** Decoded buffers go straight to C, avoiding Java per-sample unpacking and LAME hot loops. */
internal class NativeMp3PcmEncoder(sampleRate: Int, private val channels: Int, bitrate: Int,
                                  private val output: OutputStream) : StreamingPcmEncoder {
    private val encoded = ByteArray(maxOf(16_384, ceil(1.25 * CHUNK_FRAMES * maxOf(1.0,
        Mp3PcmEncoder.outputSampleRate(sampleRate, bitrate).toDouble() / sampleRate)).toInt() + 7_200))
    private val direct = ByteBuffer.allocateDirect(CHUNK_FRAMES * channels * 4)
    private var handle = StreamingNativeLame.open(sampleRate, Mp3PcmEncoder.outputSampleRate(sampleRate, bitrate), channels, bitrate)
    private var finished = false

    override fun write(pcm: ByteBuffer, encoding: Int) {
        check(handle != 0L && !finished)
        val width = when (encoding) {
            2 -> 2; 3 -> 1; 21 -> 3; 4, 22 -> 4
            else -> throw IOException("Unsupported decoded PCM format: $encoding")
        }
        if (pcm.remaining() % (channels * width) != 0) throw IOException("Incomplete PCM frame")
        while (pcm.hasRemaining()) {
            val frames = minOf(CHUNK_FRAMES, pcm.remaining() / (channels * width))
            val bytes = frames * channels * width
            val offset: Int
            val buffer: ByteBuffer
            if (pcm.isDirect) {
                buffer = pcm
                offset = pcm.position()
                pcm.position(offset + bytes)
            } else {
                val limit = pcm.limit()
                pcm.limit(pcm.position() + bytes)
                direct.clear()
                direct.put(pcm)
                pcm.limit(limit)
                buffer = direct
                offset = 0
            }
            val count = StreamingNativeLame.encode(handle, buffer, offset, frames, encoding, encoded)
            if (count < 0) throw IOException("MP3 encoding failed")
            output.write(encoded, 0, count)
        }
    }

    override fun finish() {
        if (finished) return
        check(handle != 0L)
        val count = StreamingNativeLame.finish(handle, encoded)
        if (count < 0) throw IOException("Cannot finish MP3 encoding")
        output.write(encoded, 0, count)
        finished = true
    }

    override fun close() {
        val owned = handle
        handle = 0L
        finished = true
        if (owned != 0L) StreamingNativeLame.close(owned)
    }

    companion object { private const val CHUNK_FRAMES = 4_096 }
}
