package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeStreamingLyricsRepositoryTest {
    private val dispatcher = StandardTestDispatcher()
    private val track = StreamingTrack("dQw4w9WgXcQ", "Artist — Song (Official Video)", "Uploader", 200_000, null)
    private val unavailable = StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)

    @Test fun exactVideoFallbackRecoversLyricsAndCachesOnlySuccessfulText() = runTest(dispatcher) {
        var calls = 0
        val repository = YouTubeStreamingLyricsRepository(Primary { unavailable }, { videoId ->
            assertEquals(track.id, videoId)
            calls++
            if (calls == 1) null else "First verse\nSecond verse"
        }, dispatcher)
        assertEquals(StreamingLyricsKind.UNAVAILABLE, repository.lyrics(track).kind)
        val result = repository.lyrics(track)
        assertEquals(StreamingLyricsKind.PLAIN, result.kind)
        assertTrue(result.lines.isEmpty())
        assertEquals(result, repository.lyrics(track))
        assertEquals(2, calls)
        repository.lyrics(track, forceRefresh = true)
        assertEquals(3, calls)
    }

    @Test fun verifiedSynchronizedLyricsDoNotRequestAnotherProvider() = runTest(dispatcher) {
        val synced = StreamingLyricsResult(StreamingLyricsKind.SYNCED, listOf(StreamingLyricLine(10_000, "Verse")))
        val repository = YouTubeStreamingLyricsRepository(Primary { synced }, { fail("Unexpected native lookup"); null }, dispatcher)
        assertEquals(synced, repository.lyrics(track))
    }

    @Test fun nativeLyricsCanRecoverAnUnavailableAnonymousProvider() = runTest(dispatcher) {
        val repository = YouTubeStreamingLyricsRepository(Primary { throw IOException("LRCLIB unavailable") },
            { "Native lyrics" }, dispatcher)
        assertEquals("Native lyrics", repository.lyrics(track).plainText)
    }

    @Test fun nativeMissPreservesThePrimaryNetworkFailure() = runTest(dispatcher) {
        val failure = StreamingLyricsException(StreamingLyricsFailure.NETWORK)
        val repository = YouTubeStreamingLyricsRepository(Primary { throw failure }, { null }, dispatcher)
        try { repository.lyrics(track); fail("Expected network error") }
        catch (actual: StreamingLyricsException) { assertSame(failure, actual) }
    }

    @Test fun changingTrackCancelsTheNativeRequest() = runTest(dispatcher) {
        var completed = false
        val repository = YouTubeStreamingLyricsRepository(Primary { unavailable }, {
            delay(5_000)
            completed = true
            "Lyrics"
        }, dispatcher)
        val request = async { repository.lyrics(track) }
        runCurrent()
        request.cancel()
        try { request.await(); fail("Expected cancellation") }
        catch (_: CancellationException) { }
        assertFalse(completed)
    }

    private class Primary(private val result: suspend () -> StreamingLyricsResult) : StreamingLyricsRepository {
        override suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean): StreamingLyricsResult = result()
    }
}
