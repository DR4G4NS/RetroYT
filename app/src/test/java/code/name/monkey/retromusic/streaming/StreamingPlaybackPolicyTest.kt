package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class StreamingPlaybackPolicyTest {
    private val id = "dQw4w9WgXcQ"
    private val source = "https://rr1.googlevideo.com/videoplayback?itag=251&lmt=1700000000000000&clen=24000"

    @Test fun signatureRefreshReusesExactlyTheSameRendition() {
        assertEquals(key("$source&sig=old&expire=1"), key("$source&sig=new&expire=2"))
        assertEquals(key(source), key("https://rr2.googlevideo.com/videoplayback?clen=24000&lmt=1700000000000000&itag=251"))
    }

    @Test fun differentBytesNeverShareCacheOrResumedOffsets() {
        assertNotEquals(key(source), key(source.replace("itag=251", "itag=250")))
        assertNotEquals(key(source), key(source.replace("clen=24000", "clen=24001")))
        assertNotEquals(key(source), key(source.replace("lmt=1700000000000000", "lmt=1700000000000001")))
        assertNotEquals(key(source), streamingRenditionKey(id, "video", source, "audio/webm"))
        assertNotEquals(key(source), streamingRenditionKey("abcdefghijk", "audio", source, "audio/webm"))
        assertNotEquals(key(source), streamingRenditionKey(id, "audio", source, "audio/mp4"))
    }

    @Test fun incompleteSourceIdentityDoesNotGuessAtEquivalentSignedUrls() {
        val incomplete = "https://rr1.googlevideo.com/videoplayback?itag=251"
        assertNotEquals(key("$incomplete&sig=old"), key("$incomplete&sig=new"))
    }

    @Test fun saverAndMobileDoNotSpeculativelyBufferAnUnmeteredAmount() {
        assertEquals(90_000, streamingBufferProfile(false, false).forwardMs)
        assertEquals(45_000, streamingBufferProfile(true, false).forwardMs)
        assertEquals(30_000, streamingBufferProfile(true, true).forwardMs)
        assertEquals(30_000, streamingBufferProfile(false, true).forwardMs)
        assertEquals(4_000, streamingBufferProfile(true, true).rebufferMs)
    }

    @Test fun shortKnownAudioRequestsTheEntireRemainingRenditionIncludingSeeks() {
        val sourceLength = 1_161_727L
        val url = source.replace("clen=24000", "clen=$sourceLength")
        assertEquals(sourceLength, streamingAudioRequestLength(url, 0, -1))
        assertEquals(sourceLength - 128_000, streamingAudioRequestLength(url, 128_000, -1))
        assertEquals(1L, streamingAudioRequestLength(url, sourceLength - 1, -1))
        assertEquals(-1L, streamingAudioRequestLength(url, sourceLength, -1))
        assertEquals(-1L, streamingAudioRequestLength(url, Long.MAX_VALUE, -1))
    }

    @Test fun rangeLimitNeverTruncatesALargerRenditionIntoAnEightMegabytePrefix() {
        val limit = 8L * 1024 * 1024
        val url = source.replace("clen=24000", "clen=${limit + 1}")
        assertEquals(-1L, streamingAudioRequestLength(url, 0, -1))
        assertEquals(limit, streamingAudioRequestLength(url, 1, -1))
        assertEquals(limit, streamingAudioRequestLength(source.replace("clen=24000", "clen=$limit"), 0, -1))
        assertEquals(-1L, streamingAudioRequestLength(source.replace("clen=24000", "clen=${10L * 1024 * 1024 * 1024 + 1}"),
            10L * 1024 * 1024 * 1024, -1))
    }

    @Test fun explicitRangesAreNotExpandedOrChangedByTheKnownSourceLength() {
        assertEquals(1024L, streamingAudioRequestLength(source, 0, 1024))
        assertEquals(512L, streamingAudioRequestLength(source, 23_488, 512))
        assertEquals(50_000L, streamingAudioRequestLength(source, 0, 50_000))
    }

    @Test fun untrustedMissingAmbiguousAndMalformedLengthsCannotDefineDecoderEof() {
        for (url in listOf(
            source.replace("&clen=24000", ""), source + "&clen=24000", source + "&%63len=24000",
            source.replace("clen=24000", "clen=0"), source.replace("clen=24000", "clen=-1"),
            source.replace("clen=24000", "clen=24000.0"), source.replace("clen=24000", "clen=9223372036854775808"),
            source.replace("rr1.googlevideo.com", "example.com"), "not a URL"
        )) assertEquals(url, -1L, streamingAudioRequestLength(url, 0, -1))
        assertEquals(-1L, streamingAudioRequestLength(source, -1, -1))
        assertEquals(24_000L, streamingAudioRequestLength(source.replace("clen=24000", "%63len=%32%34%30%30%30"), 0, -1))
    }

    @Test fun retriesBackOffAndEndRatherThanLoopForever() {
        assertEquals(listOf(500L, 1000L, 2000L, 4000L, 8000L, 8000L),
            (1..6).map(::streamingRetryDelayMs))
        assertNull(streamingRetryDelayMs(0))
        assertNull(streamingRetryDelayMs(7))
    }

    @Test fun catalogueNetworkFailuresWrappedByMedia3CanRecoverOnConnectivityReturn() {
        assertTrue(isStreamingNetworkFailure(IOException("Loader", StreamingException(StreamingFailure.NETWORK))))
        assertTrue(isStreamingNetworkFailure(IOException("Loader", UnknownHostException("offline"))))
        assertFalse(isStreamingNetworkFailure(IOException("Loader", StreamingException(StreamingFailure.BLOCKED))))
        assertFalse(isStreamingNetworkFailure(IOException("Loader", StreamingException(StreamingFailure.UNAVAILABLE))))
        assertFalse(isStreamingNetworkFailure(IOException("Corrupt container")))
    }

    @Test fun startupAndUserSelectedQualityDoNotGetInferredDowngrades() {
        assertNull(streamingRebufferQuality(StreamingQuality.AUTO, StreamingQuality.MAXIMUM, false, 20_000, 3))
        assertNull(streamingRebufferQuality(StreamingQuality.MAXIMUM, StreamingQuality.MAXIMUM, true, 20_000, 3))
        assertNull(streamingRebufferQuality(StreamingQuality.DATA_SAVER, StreamingQuality.DATA_SAVER, true, 20_000, 3))
    }

    @Test fun sustainedAndRepeatedRealRebufferCanReduceAutoWithoutRaisingSaver() {
        assertNull(streamingRebufferQuality(StreamingQuality.AUTO, StreamingQuality.MAXIMUM, true, 7_999, 1))
        assertEquals(StreamingQuality.HIGH,
            streamingRebufferQuality(StreamingQuality.AUTO, StreamingQuality.MAXIMUM, true, 8_000, 1))
        assertEquals(StreamingQuality.DATA_SAVER,
            streamingRebufferQuality(StreamingQuality.AUTO, StreamingQuality.HIGH, true, 4_000, 2))
        assertNull(streamingRebufferQuality(StreamingQuality.AUTO, StreamingQuality.DATA_SAVER, true, 20_000, 5))
        assertEquals(StreamingQuality.DATA_SAVER, capStreamingQuality(StreamingQuality.DATA_SAVER, StreamingQuality.HIGH))
        assertEquals(StreamingQuality.HIGH, capStreamingQuality(StreamingQuality.MAXIMUM, StreamingQuality.HIGH))
    }

    private fun key(url: String) = streamingRenditionKey(id, "audio", url, "audio/webm")
}
