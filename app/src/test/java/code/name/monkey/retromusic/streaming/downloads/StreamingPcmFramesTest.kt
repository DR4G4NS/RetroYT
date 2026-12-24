package code.name.monkey.retromusic.streaming.downloads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

class StreamingPcmFramesTest {
    @Test fun arbitraryCodecSlicesPreserveEverySampleAndPadOnlyTheLastFrame() {
        for ((format, width) in listOf(2 to 2, 3 to 1, 4 to 4, 21 to 3, 22 to 4)) {
            for (channels in 1..2) {
                val input = ByteArray(4097 * channels * width) { (it * 31).toByte() }
                val result = ByteArrayOutputStream()
                var blocks = 0
                val assembler = StreamingPcmFrames(1152, channels) { block, encoding ->
                    assertEquals(format, encoding)
                    val bytes = ByteArray(1152 * channels * width)
                    // JNI reads without advancing the consumer buffer.
                    block.duplicate().get(bytes)
                    result.write(bytes)
                    blocks++
                }
                var position = 0
                for ((index, frames) in listOf(1, 1024, 7, 2304, 761).withIndex()) {
                    val count = frames * channels * width
                    val codec = if (index % 2 == 0) ByteBuffer.allocateDirect(count + 18)
                        else ByteBuffer.allocate(count + 18)
                    codec.position(9)
                    codec.put(input, position, count)
                    codec.flip()
                    codec.position(9)
                    assembler.write(codec, format)
                    assertEquals(count + 9, codec.position())
                    assertEquals(count + 9, codec.limit())
                    position += count
                }
                assembler.finish()
                assembler.finish()
                assertEquals(4, blocks)
                val output = result.toByteArray()
                assertArrayEquals(input, output.copyOfRange(0, input.size))
                val silence = if (format == 3) 0x80.toByte() else 0.toByte()
                assertTrue(output.copyOfRange(input.size, output.size).all { it == silence })
            }
        }
    }

    @Test fun exactFrameAndEmptyInputDoNotIntroduceAnExtraPaddedFrame() {
        var blocks = 0
        val assembler = StreamingPcmFrames(576, 1) { _, _ -> blocks++ }
        assembler.write(ByteBuffer.allocateDirect(576 * 2), 2)
        assembler.finish()
        assertEquals(1, blocks)
        val empty = StreamingPcmFrames(576, 1) { _, _ -> blocks++ }
        empty.finish()
        assertEquals(1, blocks)
    }

    @Test fun incompleteSampleAndMidBlockFormatChangeAreRejectedBeforeConsumingInput() {
        val assembler = StreamingPcmFrames(576, 2) { _, _ -> }
        val partialSample = ByteBuffer.allocate(3)
        try { assembler.write(partialSample, 2); throw AssertionError("Partial stereo sample accepted") }
        catch (_: IOException) { assertEquals(0, partialSample.position()) }
        assembler.write(ByteBuffer.allocate(4), 2)
        val changed = ByteBuffer.allocate(8)
        try { assembler.write(changed, 4); throw AssertionError("Mixed sample encodings accepted") }
        catch (_: IOException) { assertEquals(0, changed.position()) }
        assembler.finish()
        try { assembler.write(ByteBuffer.allocate(4), 2); throw AssertionError("Write after finish accepted") }
        catch (_: IllegalStateException) { }
    }

    @Test fun olderOrUnknownEngineSettingsRetainFidelity() {
        assertEquals(StreamingMp3Engine.FIDELITY, StreamingMp3Engine.fromName(null))
        assertEquals(StreamingMp3Engine.FIDELITY, StreamingMp3Engine.fromName("future"))
        assertEquals(StreamingMp3Engine.FAST, StreamingMp3Engine.fromName("FAST"))
    }
}
