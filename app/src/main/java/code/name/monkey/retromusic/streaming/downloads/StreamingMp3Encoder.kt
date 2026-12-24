package code.name.monkey.retromusic.streaming.downloads

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Android decodes native audio; the selected engine encodes real MPEG Layer III. */
object StreamingMp3Encoder {
    // A song conversion may use a core fully. Bound concurrent conversions so
    // multiple requested files do not crowd out playback/UI on smaller phones.
    private val conversions = Semaphore(1)
    suspend fun encode(
        source: File,
        target: File,
        bitrateKbps: Int,
        progress: suspend (Long, Long) -> Unit = { _, _ -> },
        useNative: Boolean = true,
        engine: StreamingMp3Engine = StreamingMp3Engine.FIDELITY
    ) = conversions.withPermit { withContext(Dispatchers.IO) {
        require(bitrateKbps in Mp3PcmEncoder.BITRATES)
        require(source.canonicalPath != target.canonicalPath)
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: StreamingPcmEncoder? = null
        var succeeded = false
        try {
            extractor.setDataSource(source.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No decodable audio track")
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: throw IOException("Missing audio format")
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION))
                inputFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L) else 0L
            val estimatedBytes = (durationUs / 8_000L) * bitrateKbps
            if (target.parentFile!!.usableSpace < estimatedBytes + 16L * 1024 * 1024) {
                throw StreamingDownloadPermanentException("Not enough storage space", "storage")
            }
            // Request signed 16-bit PCM; still handle float if a device codec chooses it.
            inputFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var outputFormat = inputFormat
            var decodedPositionUs = 0L
            var lastProgressAt = 0L
            var lastOutputAt = System.nanoTime()
            target.outputStream().buffered(64 * 1024).use { output ->
                while (!outputEnded) {
                    coroutineContext.ensureActive()
                    if (!inputEnded) {
                        // Never wait for decoder input while decoded output is available.
                        val index = codec.dequeueInputBuffer(0L)
                        if (index >= 0) {
                            val input = codec.getInputBuffer(index) ?: throw IOException("Missing decoder input")
                            input.clear()
                            val count = extractor.readSampleData(input, 0)
                            if (count < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                codec.queueInputBuffer(index, 0, count, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }
                    when (val index = codec.dequeueOutputBuffer(info, 10_000L)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val next = codec.outputFormat
                            if (encoder != null && (next.getInteger(MediaFormat.KEY_SAMPLE_RATE) !=
                                    outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) ||
                                    next.getInteger(MediaFormat.KEY_CHANNEL_COUNT) !=
                                    outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))) {
                                throw IOException("Audio format changed during MP3 conversion")
                            }
                            outputFormat = next
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (System.nanoTime() - lastOutputAt > 30_000_000_000L)
                                throw IOException("Audio decoder stopped responding")
                        }
                        else -> if (index >= 0) {
                            try {
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    if (encoder == null) {
                                        val rate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                        val channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                        encoder = if (useNative && engine == StreamingMp3Engine.FAST)
                                            NativeShinePcmEncoder.create(rate, channels, bitrateKbps, output) else null
                                        if (encoder == null) {
                                            encoder = if (useNative && StreamingNativeLame.available)
                                                NativeMp3PcmEncoder(rate, channels, bitrateKbps, output)
                                            else Mp3PcmEncoder(rate, channels, bitrateKbps, output)
                                        }
                                    }
                                    val pcm = codec.getOutputBuffer(index) ?: throw IOException("Missing decoded audio")
                                    pcm.position(info.offset)
                                    pcm.limit(info.offset + info.size)
                                    val pcmEncoding = if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING))
                                        outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                                    encoder!!.write(pcm.slice().order(ByteOrder.LITTLE_ENDIAN), pcmEncoding)
                                }
                                outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                lastOutputAt = System.nanoTime()
                                decodedPositionUs = maxOf(decodedPositionUs, info.presentationTimeUs.coerceAtLeast(0L))
                                val now = System.nanoTime()
                                // A fast native conversion advances media time much faster than
                                // wall time. Avoid hundreds of SQLite/UI progress writes per song.
                                if (now - lastProgressAt >= 400_000_000L || outputEnded) {
                                    lastProgressAt = now
                                    progress(if (outputEnded && durationUs > 0) durationUs else decodedPositionUs, durationUs)
                                }
                            } finally {
                                codec.releaseOutputBuffer(index, false)
                            }
                        }
                    }
                }
                val completed = encoder ?: throw IOException("Decoder returned no PCM audio")
                coroutineContext.ensureActive()
                completed.finish()
                output.flush()
            }
            succeeded = true
        } finally {
            encoder?.close()
            decoder?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
            extractor.release()
            if (!succeeded) target.delete()
        }
    } }
}

/** Only the LAME core is used; the desktop javax.sound wrappers are never loaded on Android. */
internal class Mp3PcmEncoder(
    sampleRate: Int,
    private val channels: Int,
    bitrateKbps: Int,
    private val output: OutputStream
) : StreamingPcmEncoder {
    private val lame = Lame()
    private val flags: de.sciss.jump3r.mp3.LameGlobalFlags
    private val outputSampleRate = outputSampleRate(sampleRate, bitrateKbps)
    private val left = IntArray(CHUNK_FRAMES)
    private val right = IntArray(CHUNK_FRAMES)
    // LAME's recommended bound is based on output frames. Low-rate PCM upsampled
    // for MPEG-1 can produce substantially more than 16 KiB in a single chunk.
    private val encoded = ByteArray(maxOf(16_384,
        ceil(1.25 * CHUNK_FRAMES * maxOf(1.0, outputSampleRate.toDouble() / sampleRate)).toInt() + 7_200))
    private var finished = false

    init {
        require(channels in 1..2) { "MP3 supports mono or stereo" }
        require(sampleRate in 8_000..192_000)
        require(bitrateKbps in BITRATES)
        val gain = GainAnalysis()
        val bits = BitStream()
        val presets = Presets()
        val quantizePrivate = QuantizePVT()
        val quantize = Quantize()
        val vbr = VBRTag()
        val version = Version()
        val id3 = ID3Tag()
        val reservoir = Reservoir()
        val takehiro = Takehiro()
        val mpeg = MPGLib()
        val mpegInterface = Interface()
        val common = Common()
        lame.setModules(gain, bits, presets, quantizePrivate, quantize, vbr, version, id3, mpeg)
        bits.setModules(gain, mpeg, version, vbr)
        id3.setModules(bits, version)
        presets.setModules(lame)
        quantize.setModules(bits, reservoir, quantizePrivate, takehiro)
        quantizePrivate.setModules(takehiro, reservoir, lame.enc.psy)
        reservoir.setModules(bits)
        takehiro.setModules(quantizePrivate)
        vbr.setModules(lame, bits, version)
        mpeg.setModules(mpegInterface, common)
        mpegInterface.setModules(vbr, common)
        flags = lame.lame_init().apply {
            num_channels = channels
            in_samplerate = sampleRate
            // MPEG-1 is required above 160 kbps. LAME performs any needed resampling.
            out_samplerate = outputSampleRate
            mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
            brate = bitrateKbps
            VBR = VbrMode.vbr_off
            quality = 2
            bWriteVbrTag = false
            write_id3tag_automatic = false
            findReplayGain = false
        }
        id3.id3tag_init(flags)
        val result = lame.lame_init_params(flags)
        if (result < 0) {
            lame.lame_close(flags)
            throw IOException("Cannot initialize MP3 encoder: $result")
        }
    }

    override fun write(pcm: ByteBuffer, encoding: Int) {
        check(!finished)
        val bytesPerSample = when (encoding) {
            PCM_16BIT -> 2
            PCM_FLOAT, PCM_32BIT -> 4
            PCM_24BIT -> 3
            PCM_8BIT -> 1
            else -> throw IOException("Unsupported decoded PCM format: $encoding")
        }
        if (pcm.remaining() % (channels * bytesPerSample) != 0) throw IOException("Incomplete PCM frame")
        while (pcm.hasRemaining()) {
            val frames = (pcm.remaining() / (channels * bytesPerSample)).coerceAtMost(CHUNK_FRAMES)
            for (frame in 0 until frames) {
                left[frame] = readSample(pcm, encoding)
                right[frame] = if (channels == 2) readSample(pcm, encoding) else left[frame]
            }
            writeEncoded(lame.lame_encode_buffer_int(flags, left, right, frames, encoded, 0, encoded.size))
        }
    }

    private fun readSample(pcm: ByteBuffer, encoding: Int): Int = when (encoding) {
        PCM_16BIT -> pcm.short.toInt() shl 16
        PCM_8BIT -> ((pcm.get().toInt() and 0xff) - 128) shl 24
        PCM_24BIT -> ((pcm.get().toInt() and 0xff) shl 8) or
            ((pcm.get().toInt() and 0xff) shl 16) or (pcm.get().toInt() shl 24)
        PCM_32BIT -> pcm.int
        PCM_FLOAT -> pcm.float.let { sample ->
            if (!sample.isFinite()) 0 else (sample.coerceIn(-1f, 1f).toDouble() * Int.MAX_VALUE).toInt()
        }
        else -> throw IOException("Unsupported PCM format")
    }

    private fun writeEncoded(count: Int) {
        if (count < 0) throw IOException("MP3 encoding failed: $count")
        output.write(encoded, 0, count)
    }

    override fun finish() {
        if (finished) return
        writeEncoded(lame.lame_encode_flush(flags, encoded, 0, encoded.size))
        finished = true
    }

    override fun close() {
        if (!finished) finished = true
        lame.lame_close(flags)
    }

    companion object {
        val BITRATES = setOf(64, 96, 128, 192, 256, 320)
        private const val CHUNK_FRAMES = 4_096
        private const val PCM_16BIT = 2
        private const val PCM_8BIT = 3
        private const val PCM_FLOAT = 4
        private const val PCM_24BIT = 21
        private const val PCM_32BIT = 22

        private val SAMPLE_RATES = intArrayOf(8_000, 11_025, 12_000, 16_000, 22_050,
            24_000, 32_000, 44_100, 48_000)

        internal fun outputSampleRate(inputSampleRate: Int, bitrateKbps: Int): Int {
            require(inputSampleRate in 8_000..192_000)
            require(bitrateKbps in BITRATES)
            if (inputSampleRate < 32_000 && bitrateKbps > 160) return 44_100
            val rates = if (bitrateKbps > 160) SAMPLE_RATES.filter { it >= 32_000 }
                else SAMPLE_RATES.toList()
            return rates.minBy { kotlin.math.abs(it - inputSampleRate) }
        }
    }
}
