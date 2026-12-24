package code.name.monkey.retromusic.util

import org.junit.Assert.*
import org.junit.Test

class AudioQualityInfoTest {
    @Test fun invalidTagValuesUseDecoderMetadata() {
        val quality = AudioQualityInfo(bitrateKbps = 0, sampleRateHz = -1, durationMs = -1)
            .mergeFallback(AudioQualityInfo(bitrateKbps = 143, sampleRateHz = 48000, durationMs = 123000))
        assertEquals(143L, quality.bitrateKbps)
        assertEquals(48000, quality.sampleRateHz)
        assertEquals(123000L, quality.durationMs)
    }

    @Test fun missingMetadataIsNotPresentedAsZeroOrNull() {
        assertEquals("—", AudioQualityInfo().bitrateLabel())
        assertEquals("—", AudioQualityInfo(sampleRateHz = -1).sampleRateLabel())
        assertEquals("OPUS", AudioQualityInfo(format = "OPUS", bitrateKbps = 0, sampleRateHz = -1).summary())
    }

    @Test fun measuredBitrateIsNotReplacedByContainerEstimate() {
        val quality = AudioQualityInfo(bitrateKbps = 256, durationMs = 1000).estimateMissingBitrate(900000)
        assertEquals(256L, quality.bitrateKbps)
        assertFalse(quality.bitrateEstimated)
    }

    @Test fun fallbackBitrateIsMarkedAsAnEstimate() {
        val quality = AudioQualityInfo(durationMs = 2000).estimateMissingBitrate(32000)
        assertEquals(128L, quality.bitrateKbps)
        assertEquals("≈ 128 kb/s", quality.bitrateLabel())
    }

    @Test fun unknownDurationDoesNotEstimateOrDivideByZero() {
        assertNull(AudioQualityInfo(durationMs = 0).estimateMissingBitrate(32000).bitrateKbps)
        assertNull(AudioQualityInfo().estimateMissingBitrate(32000).bitrateKbps)
    }

    @Test fun validTagValuesKeepPriorityAndBitDepth() {
        val quality = AudioQualityInfo(format = "FLAC", bitrateKbps = 990, sampleRateHz = 44100, bitsPerSample = 24)
            .mergeFallback(AudioQualityInfo(format = "audio/flac", bitrateKbps = 1000, sampleRateHz = 48000))
        assertEquals(44100, quality.sampleRateHz)
        assertTrue(quality.summary().contains("24-bit"))
        assertTrue(quality.summary().contains("990 kb/s"))
    }
}
