package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.extractor.stream.AudioStream

class StreamingMediaQualityTest {
    private val id = "dQw4w9WgXcQ"
    private val source = "https://rr1.googlevideo.com/videoplayback?expire=2000"

    @Test fun minimumSelectsSmallestRealAudioEvenWhenSeveralFitSaverTarget() {
        fun audio(bitrate: Int) = AudioStream.Builder().setId("audio-$bitrate")
            .setContent(source, true).setMediaFormat(MediaFormat.WEBMA).setAverageBitrate(bitrate).build()
        val low = audio(24)
        val streams = listOf(audio(160), audio(48), low, audio(128), audio(70))
        assertSame(low, selectAudioStream(streams, StreamingQuality.DATA_SAVER))
        assertEquals(128, selectAudioStream(streams, StreamingQuality.HIGH)?.averageBitrate)
        assertEquals(160, selectAudioStream(streams, StreamingQuality.MAXIMUM)?.averageBitrate)
    }

    @Test fun minimumVideoSelects144WhenBoth144And240AreAvailable() {
        val low = video("144p", true)
        val streams = listOf(video("720p", false), video("240p", false), low)
        assertSame(low, selectVideoStream(streams, StreamingQuality.DATA_SAVER))
        assertEquals("720p", selectVideoStream(streams, StreamingQuality.HIGH)?.resolution)
    }

    @Test fun autoFollowsMobilePreferenceAndSaverOverridesExplicitMaximum() {
        assertEquals(StreamingQuality.MAXIMUM, effectiveStreamingQuality(
            StreamingQuality.AUTO, StreamingQuality.DATA_SAVER, false, false))
        assertEquals(StreamingQuality.DATA_SAVER, effectiveStreamingQuality(
            StreamingQuality.AUTO, StreamingQuality.DATA_SAVER, true, false))
        assertEquals(StreamingQuality.HIGH, effectiveStreamingQuality(
            StreamingQuality.AUTO, StreamingQuality.HIGH, true, false))
        assertEquals(StreamingQuality.DATA_SAVER, effectiveStreamingQuality(
            StreamingQuality.MAXIMUM, StreamingQuality.MAXIMUM, false, true))
        assertEquals(StreamingQuality.MAXIMUM, effectiveStreamingQuality(
            StreamingQuality.MAXIMUM, StreamingQuality.DATA_SAVER, true, false))
    }

    @Test fun healthyMobileAutoStartsHighAndExistingQualityChoicesSurvive() {
        assertEquals(StreamingQuality.HIGH, streamingStoredMobileQuality(null))
        assertEquals(StreamingQuality.HIGH, effectiveStreamingQuality(StreamingQuality.AUTO,
            streamingStoredMobileQuality(null), true, false))
        for (saved in listOf(StreamingQuality.DATA_SAVER, StreamingQuality.HIGH, StreamingQuality.MAXIMUM)) {
            val mobile = streamingStoredMobileQuality(saved.name)
            assertEquals(saved, mobile)
            assertEquals(saved, effectiveStreamingQuality(StreamingQuality.AUTO, mobile, true, false))
            assertEquals(StreamingQuality.DATA_SAVER,
                effectiveStreamingQuality(StreamingQuality.AUTO, mobile, true, true))
        }
    }

    @Test fun invalidLegacyMobilePreferencesRecoverToAValidHighTier() {
        assertEquals(StreamingQuality.HIGH, streamingStoredMobileQuality("unsupported"))
        assertEquals(StreamingQuality.HIGH, streamingStoredMobileQuality(StreamingQuality.AUTO.name))
    }

    @Test fun videoSelectsRealHighestSourceAndCapsSaverResolution() {
        val low = video("240p", false)
        val high = video("720p", false)
        val highest = video("1080p", true)
        assertSame(highest, selectVideoStream(listOf(low, high, highest), StreamingQuality.MAXIMUM))
        assertSame(high, selectVideoStream(listOf(low, high, highest), StreamingQuality.HIGH))
        assertSame(low, selectVideoStream(listOf(low, high, highest), StreamingQuality.DATA_SAVER))
        assertSame(high, selectVideoStream(listOf(high, highest), StreamingQuality.DATA_SAVER))
    }

    @Test fun combinedVideoWinsAtSameResolutionAndUntrustedSourceIsRejected() {
        val combined = video("720p", false)
        val separate = video("720p", true)
        assertSame(combined, selectVideoStream(listOf(separate, combined), StreamingQuality.MAXIMUM))
        assertNull(selectVideoStream(listOf(video("1080p", false, "https://example.com/video.mp4")),
            StreamingQuality.MAXIMUM))
    }

    @Test fun repositoryChecksBothVideoAndSeparateAudioHosts() {
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = emptyList<StreamingTrack>()
            override fun resolve(videoId: String) = ResolvedStreamingAudio(source, "audio/mp4")
            override fun resolveVideo(videoId: String, quality: StreamingQuality) =
                ResolvedStreamingVideo(source, "video/mp4", "https://example.com/audio.m4a", "audio/mp4", 1080)
        }
        try {
            NewPipeStreamingRepository(extractor) { 1_000_000L }
                .resolveVideoBlocking(id, StreamingQuality.MAXIMUM)
            fail("Untrusted separate audio must not reach the player")
        } catch (error: StreamingException) {
            assertEquals(StreamingFailure.UNSUPPORTED, error.failure)
        }
    }

    @Test fun radioDeduplicatesSeedAndDownloadOptionsDoNotExposeUntrustedUrls() = runBlocking {
        val seed = StreamingTrack(id, "Seed", "Artist", 0, null)
        val next = seed.copy(id = "abcdefghijk", title = "Next")
        val valid = StreamingDownloadFormat("audio-140", source, "audio/mp4", "m4a", 128)
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = emptyList<StreamingTrack>()
            override fun resolve(videoId: String) = ResolvedStreamingAudio(source, "audio/mp4")
            override fun relatedTracksPage(seedId: String, continuation: String?) =
                StreamingSearchResultsPage(listOf(seed, next, next))
            override fun downloadFormats(videoId: String) = listOf(valid,
                valid.copy(id = "bad", url = "https://example.com/file.m4a"))
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        assertEquals(listOf(next), repository.relatedTracksPage(id).tracks)
        assertEquals(listOf(valid), repository.downloadFormats(id))
    }

    private fun video(resolution: String, only: Boolean, url: String = source) = VideoStream.Builder()
        .setId("$resolution-$only").setContent(url, true).setMediaFormat(MediaFormat.MPEG_4)
        .setResolution(resolution).setIsVideoOnly(only).build()
}
