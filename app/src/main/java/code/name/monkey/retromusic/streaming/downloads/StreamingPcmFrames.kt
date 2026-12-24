package code.name.monkey.retromusic.streaming.downloads

import java.io.IOException
import java.nio.ByteBuffer

/** Adapts arbitrary codec buffers to one bounded encoder frame, without losing tail samples. */
internal class StreamingPcmFrames(private val frames: Int, private val channels: Int,
                                  private val consume: (ByteBuffer, Int) -> Unit) {
    private val pending: ByteBuffer
    private var encoding = 2
    private var finished = false

    init {
        require(frames in 1..1152 && channels in 1..2)
        pending = ByteBuffer.allocateDirect(frames * channels * 4)
    }

    fun write(pcm: ByteBuffer, format: Int) {
        check(!finished)
        val width = width(format)
        if (pcm.remaining() % (channels * width) != 0) throw IOException("Incomplete PCM frame")
        if (pending.position() != 0 && encoding != format) throw IOException("Decoded PCM format changed")
        encoding = format
        val size = frames * channels * width
        while (pcm.hasRemaining()) {
            if (pending.position() == 0 && pcm.isDirect && pcm.remaining() >= size) {
                // Full direct codec frames go to JNI without another sample copy.
                consume(pcm, format)
                pcm.position(pcm.position() + size)
            } else {
                val limit = pcm.limit()
                pcm.limit(pcm.position() + minOf(pcm.remaining(), size - pending.position()))
                try { pending.put(pcm) } finally { pcm.limit(limit) }
                if (pending.position() == size) {
                    pending.flip()
                    consume(pending, format)
                    pending.clear()
                }
            }
        }
    }

    fun finish() {
        if (finished) return
        if (pending.position() > 0) {
            val size = frames * channels * width(encoding)
            val silence = if (encoding == 3) 0x80.toByte() else 0.toByte()
            while (pending.position() < size) pending.put(silence)
            pending.flip()
            consume(pending, encoding)
            pending.clear()
        }
        finished = true
    }

    private fun width(format: Int) = when (format) {
        2 -> 2; 3 -> 1; 21 -> 3; 4, 22 -> 4
        else -> throw IOException("Unsupported decoded PCM format: $format")
    }
}
