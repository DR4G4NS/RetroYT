package code.name.monkey.retromusic.streaming.downloads

import org.jaudiotagger.audio.AudioFileIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class Mp3PcmEncoderTest {
    @Test fun encodesPlayableMpegLayerThreeAtRequested320Kbps() {
        val file = File.createTempFile("retro-encoder", ".mp3")
        try {
            file.outputStream().use { output ->
                Mp3PcmEncoder(44_100, 2, 320, output).use { encoder ->
                    repeat(20) {
                        val pcm = ByteBuffer.allocate(4_410 * 4).order(ByteOrder.LITTLE_ENDIAN)
                        repeat(4_410) { frame ->
                            val sample = (sin(2 * PI * 440 * frame / 44_100) * 12_000).toInt().toShort()
                            pcm.putShort(sample).putShort(sample)
                        }
                        pcm.flip()
                        encoder.write(pcm)
                    }
                    encoder.finish()
                }
            }
            val header = AudioFileIO.read(file).audioHeader
            assertEquals(320L, header.bitRateAsNumber)
            assertEquals(44_100, header.sampleRateAsNumber)
            assertTrue(header.trackLength in 2..3)
            assertTrue(file.length() in 75_000L..95_000L)
        } finally { file.delete() }
    }

    @Test fun monoFloatPcmAndLowBitrateProduceValidMp3() {
        val file = File.createTempFile("retro-encoder", ".mp3")
        try {
            file.outputStream().use { output ->
                Mp3PcmEncoder(48_000, 1, 64, output).use { encoder ->
                    val pcm = ByteBuffer.allocate(48_000 * 4).order(ByteOrder.LITTLE_ENDIAN)
                    repeat(48_000) { frame -> pcm.putFloat((sin(2 * PI * 220 * frame / 48_000) * 0.2).toFloat()) }
                    pcm.flip()
                    encoder.write(pcm, 4)
                    encoder.finish()
                }
            }
            val header = AudioFileIO.read(file).audioHeader
            assertEquals(64L, header.bitRateAsNumber)
            assertTrue(header.trackLength in 1..2)
        } finally { file.delete() }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnavailableBitrateInsteadOfMislabelingOutput() {
        Mp3PcmEncoder(44_100, 2, 123, java.io.ByteArrayOutputStream())
    }

    @Test fun highRatePcmIsResampledToAValidMp3Rate() {
        assertEquals(48_000, Mp3PcmEncoder.outputSampleRate(96_000, 320))
        assertEncodedRate(96_000, 320, 48_000)
    }

    @Test fun lowRatePcmAt320UsesMpegOneWithoutOverflowingTheOutputBuffer() {
        assertEquals(44_100, Mp3PcmEncoder.outputSampleRate(8_000, 320))
        assertEncodedRate(8_000, 320, 44_100)
    }

    @Test fun anUnusualDecodedRateSelectsTheNearestSupportedRate() {
        assertEquals(32_000, Mp3PcmEncoder.outputSampleRate(37_000, 128))
        assertEquals(24_000, Mp3PcmEncoder.outputSampleRate(24_000, 64))
    }

    private fun assertEncodedRate(inputRate: Int, bitrate: Int, expectedRate: Int) {
        val file = File.createTempFile("retro-resampled", ".mp3")
        try {
            file.outputStream().use { output ->
                Mp3PcmEncoder(inputRate, 1, bitrate, output).use { encoder ->
                    // Full 4096-frame chunks reproduce the low-rate output-buffer regression.
                    repeat((inputRate + 4_095) / 4_096) { chunk ->
                        val count = minOf(4_096, inputRate - chunk * 4_096)
                        val pcm = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
                        repeat(count) { frame ->
                            val sample = (sin(2 * PI * 440 * (chunk * 4_096 + frame) / inputRate) * 12_000).toInt().toShort()
                            pcm.putShort(sample)
                        }
                        pcm.flip()
                        encoder.write(pcm)
                    }
                    encoder.finish()
                }
            }
            val header = AudioFileIO.read(file).audioHeader
            assertEquals(bitrate.toLong(), header.bitRateAsNumber)
            assertEquals(expectedRate, header.sampleRateAsNumber)
            assertTrue(header.trackLength in 1..2)
        } finally { file.delete() }
    }
}
