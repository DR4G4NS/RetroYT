package code.name.monkey.retromusic.streaming.downloads

import androidx.annotation.Keep
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer

/** Optional fast encoder, compiled from public LGPL source with a complete EOF flush. */
@Keep
internal object StreamingNativeShine {
    val available: Boolean by lazy {
        try { System.loadLibrary("retroyt_shine"); true }
        catch (_: UnsatisfiedLinkError) { false }
        catch (_: SecurityException) { false }
    }
    external fun open(sampleRate: Int, channels: Int, bitrate: Int): Long
    external fun frames(handle: Long): Int
    external fun encode(handle: Long, pcm: ByteBuffer, offset: Int, encoding: Int, output: ByteArray): Int
    external fun finish(handle: Long, output: ByteArray): Int
    external fun close(handle: Long)
}

internal class NativeShinePcmEncoder private constructor(private var handle: Long,
                                                       channels: Int, private val output: OutputStream) : StreamingPcmEncoder {
    private val encoded = ByteArray(16_384)
    private val frames = StreamingPcmFrames(StreamingNativeShine.frames(handle), channels) { pcm, format ->
        writeEncoded(StreamingNativeShine.encode(handle, pcm, pcm.position(), format, encoded))
    }
    private var finished = false

    override fun write(pcm: ByteBuffer, encoding: Int) {
        check(handle != 0L && !finished)
        frames.write(pcm, encoding)
    }

    override fun finish() {
        if (finished) return
        check(handle != 0L)
        frames.finish()
        writeEncoded(StreamingNativeShine.finish(handle, encoded))
        finished = true
    }

    private fun writeEncoded(count: Int) {
        if (count < 0 || count > encoded.size) throw IOException("MP3 encoding failed")
        output.write(encoded, 0, count)
    }

    override fun close() {
        val owned = handle
        handle = 0L
        finished = true
        if (owned != 0L) StreamingNativeShine.close(owned)
    }

    companion object {
        /** Unsupported Shine configurations consume no PCM and publish no output. */
        fun create(sampleRate: Int, channels: Int, bitrate: Int, output: OutputStream): NativeShinePcmEncoder? {
            if (!StreamingNativeShine.available) return null
            val handle = StreamingNativeShine.open(sampleRate, channels, bitrate)
            if (handle == 0L) return null
            return try { NativeShinePcmEncoder(handle, channels, output) }
            catch (failure: Throwable) { StreamingNativeShine.close(handle); throw failure }
        }
    }
}
