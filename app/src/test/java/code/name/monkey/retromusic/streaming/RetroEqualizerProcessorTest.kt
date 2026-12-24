package code.name.monkey.retromusic.streaming

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RetroEqualizerProcessorTest {
    private val rate = 48000
    private var curve = EqualizerCurve()
    private val processor = RetroEqualizerProcessor { curve }

    private fun configure(channels: Int = 1, sampleRate: Int = rate) {
        processor.configure(AudioProcessor.AudioFormat(sampleRate, channels, C.ENCODING_PCM_16BIT))
        processor.flush()
    }

    private fun output(samples: ShortArray): ShortArray {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach { input.putShort(it) }
        input.flip()
        processor.queueInput(input)
        val result = processor.output
        return ShortArray(result.remaining() / 2) { result.short }
    }

    @Test fun disabledAndFlatAreBitExact() {
        configure(2)
        val samples = shortArrayOf(-32768, 32767, -1, 0, 2300, -1234)
        assertArrayEquals(samples, output(samples))
        curve = curve.copy(enabled = true)
        assertArrayEquals(samples, output(samples))
    }

    @Test fun eachBandBoostsAndCutsItsOwnFrequencyInDecibels() {
        for ((band, hz) in equalizerFrequencies.withIndex()) {
            val input = ShortArray(rate / 2) { (1800 * sin(2 * PI * hz * it / rate)).roundToInt().toShort() }
            fun energy(samples: ShortArray) = (rate / 4 until samples.size).sumOf {
                samples[it].toDouble() * samples[it]
            }
            configure()
            for (db in listOf(9, -9)) {
                curve = EqualizerCurve(true, List(5) { if (it == band) db else 0 })
                assertEquals("response at $hz Hz", db.toDouble(), 10 * log10(energy(output(input)) / energy(input)), 0.12)
            }
        }
    }

    @Test fun changesApplyLiveAndLeaveTheSilentChannelSilent() {
        configure(2)
        val input = ShortArray(4800) { if (it % 2 == 0) (6000 * sin(2 * PI * 910 * (it / 2) / rate)).toInt().toShort() else 0 }
        assertArrayEquals(input, output(input))
        curve = EqualizerCurve(true, listOf(0, 0, 12, 0, 0))
        val filtered = output(input)
        check(filtered.indices.all { it % 2 == 0 || filtered[it].toInt() == 0 })
        check(filtered.indices.any { filtered[it] != input[it] })
        curve = curve.copy(enabled = false)
        output(input)
        assertArrayEquals(input, output(input))
    }

    @Test fun frequenciesAboveNyquistAreIgnoredAfterAFormatChange() {
        curve = EqualizerCurve(true, listOf(0, 0, 0, 0, 12))
        configure()
        output(shortArrayOf(200, 500, 400))
        configure(sampleRate = 16000)
        val input = shortArrayOf(-1234, 2345, 1080, 200)
        assertArrayEquals(input, output(input))
    }
}
