package code.name.monkey.retromusic.streaming

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private const val EQ_LOG_TAG = "RetroEqualizer"
internal val equalizerFrequencies = listOf(60, 230, 910, 3600, 14000)
internal const val MAX_BAND_DB = 12

internal data class EqualizerCurve(
    val enabled: Boolean = false,
    val gains: List<Int> = List(equalizerFrequencies.size) { 0 }
)

internal class RetroEqualizer(context: Context) {
    private val prefs = context.getSharedPreferences("retroyt_equalizer", Context.MODE_PRIVATE)
    @Volatile var curve = EqualizerCurve(prefs.getBoolean("enabled", false),
        equalizerFrequencies.map { prefs.getInt("gain_$it", 0).coerceIn(-MAX_BAND_DB, MAX_BAND_DB) })
        private set

    fun update(next: EqualizerCurve) {
        if (curve == next) return
        val editor = prefs.edit().putBoolean("enabled", next.enabled)
        equalizerFrequencies.forEachIndexed { i, hz ->
            if (next.gains[i] != curve.gains[i]) editor.putInt("gain_$hz", next.gains[i])
        }
        curve = next
        editor.apply()
    }
}

@UnstableApi
internal class RetroEqualizerRenderers(context: Context, private val settings: RetroEqualizer) :
    DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
                                enableAudioTrackPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(RetroEqualizerProcessor { settings.curve }))
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .build()
}

/** Five peaking filters (RBJ audio EQ cookbook), with separate delay lines per channel. */
private class Peak(frequency: Int, gain: Int, rate: Int, channels: Int) {
    private val omega = 2 * PI * frequency / rate
    private val alpha = sin(omega) / (2 * 0.85)
    private val amplitude = 10.0.pow(gain / 40.0)
    private val a0 = 1 + alpha / amplitude
    private val b0 = (1 + alpha * amplitude) / a0
    private val b1 = -2 * cos(omega) / a0
    private val b2 = (1 - alpha * amplitude) / a0
    private val a2 = (1 - alpha / amplitude) / a0
    private val z1 = DoubleArray(channels)
    private val z2 = DoubleArray(channels)

    fun sample(input: Double, channel: Int): Double {
        val output = b0 * input + z1[channel]
        z1[channel] = b1 * (input - output) + z2[channel]
        z2[channel] = b2 * input - a2 * output
        return output
    }
}

@UnstableApi
internal class RetroEqualizerProcessor(private val currentCurve: () -> EqualizerCurve) : BaseAudioProcessor() {
    private var applied: EqualizerCurve? = null
    private var filters = emptyArray<Peak>()
    private var previous = emptyArray<Peak>()
    private var fadeFrames = 0
    private var fadeRemaining = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush() {
        applied = null
        filters = emptyArray()
        previous = emptyArray()
        fadeRemaining = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val channels = inputAudioFormat.channelCount
        val curve = currentCurve()
        if (curve !== applied) {
            previous = filters
            val rate = inputAudioFormat.sampleRate
            filters = if (curve.enabled) equalizerFrequencies.mapIndexedNotNull { i, frequency ->
                val gain = curve.gains[i]
                if (gain == 0 || frequency * 2 >= rate) null else Peak(frequency, gain, rate, channels)
            }.toTypedArray() else emptyArray()
            fadeFrames = (rate / 200).coerceAtLeast(1)
            fadeRemaining = if (applied == null || (previous.isEmpty() && filters.isEmpty())) 0 else fadeFrames
            applied = curve
            if (Log.isLoggable(EQ_LOG_TAG, Log.DEBUG)) {
                Log.d(EQ_LOG_TAG, "PCM rate=$rate channels=$channels activeBands=${filters.size} gains=${curve.gains}")
            }
        }
        val output = replaceOutputBuffer(inputBuffer.remaining())
        if (filters.isEmpty() && fadeRemaining == 0) {
            output.put(inputBuffer)
        } else {
            while (inputBuffer.hasRemaining()) {
                val mix = if (fadeRemaining == 0) 1.0 else 1.0 - fadeRemaining.toDouble() / fadeFrames
                for (channel in 0 until channels) {
                    val input = inputBuffer.short.toDouble()
                    var result = input
                    for (filter in filters) result = filter.sample(result, channel)
                    if (fadeRemaining > 0) {
                        var old = input
                        for (filter in previous) old = filter.sample(old, channel)
                        result = old + (result - old) * mix
                    }
                    output.putShort(result.roundToInt().coerceIn(-32768, 32767).toShort())
                }
                if (fadeRemaining > 0) {
                    fadeRemaining--
                    if (fadeRemaining == 0) previous = emptyArray()
                }
            }
        }
        output.flip()
    }
}
