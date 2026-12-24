package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingLyricsRepositoryTest {
    private val dispatcher = StandardTestDispatcher()
    private val track = StreamingTrack("dQw4w9WgXcQ", "Song", "Artist", 200_000, null)
    private val synced = LrcLibRecord(1, "Song", "Artist", 200.0, false, "First\nSecond", "[00:10.00]First\n[00:20.00]Second")

    @Test fun concurrentObserversShareOneLookupAndPositiveCache() = runTest(dispatcher) {
        val provider = Provider { delay(100); synced }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        val first = async { repository.lyrics(track) }
        val second = async { repository.lyrics(track) }
        runCurrent()
        assertEquals(1, provider.gets)
        advanceUntilIdle()
        assertEquals(first.await(), second.await())
        assertEquals(StreamingLyricsKind.SYNCED, repository.lyrics(track).kind)
        assertEquals(1, provider.gets)
        assertEquals(0, provider.searches)
    }

    @Test fun concurrentForcedRefreshesAlsoShareTheNewResponse() = runTest(dispatcher) {
        val provider = Provider { delay(100); synced }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        repository.lyrics(track)
        val first = async { repository.lyrics(track, true) }
        val second = async { repository.lyrics(track, true) }
        advanceUntilIdle()
        assertEquals(first.await(), second.await())
        assertEquals(2, provider.gets)
    }

    @Test fun emptyResultsHaveBriefTtlAndExplicitRetryBypassesIt() = runTest(dispatcher) {
        var now = 1_000L
        val provider = Provider { null }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher, now = { now })
        assertEquals(StreamingLyricsKind.UNAVAILABLE, repository.lyrics(track).kind)
        repository.lyrics(track)
        assertEquals(1, provider.gets)
        now += 45_000
        repository.lyrics(track)
        assertEquals(2, provider.gets)
        repository.lyrics(track, true)
        assertEquals(3, provider.gets)
    }

    @Test fun searchCanUpgradePlainLyricsToTheCorrectSynchronizedVersion() = runTest(dispatcher) {
        val provider = Provider { synced.copy(syncedLyrics = null) }
        provider.results = listOf(synced.copy(artist = "Wrong Artist"), synced)
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        assertEquals(StreamingLyricsKind.SYNCED, repository.lyrics(track).kind)
        assertEquals(1, provider.searches)
    }

    @Test fun failedOptionalSearchStillReturnsAvailablePlainLyrics() = runTest(dispatcher) {
        val provider = Provider { synced.copy(syncedLyrics = null) }
        provider.searchFailure = IOException("offline")
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        assertEquals(StreamingLyricsKind.PLAIN, repository.lyrics(track).kind)
    }

    @Test fun titleOnlyFallbackRecoversIndexMissesAndStillRejectsTheWrongArtist() = runTest(dispatcher) {
        val provider = Provider { null }
        provider.titleResults = listOf(synced.copy(id = 2, artist = "Unrelated Artist"), synced)
        val result = LrcLibStreamingLyricsRepository(provider, dispatcher).lyrics(track)
        assertEquals(StreamingLyricsKind.SYNCED, result.kind)
        assertEquals(1L, result.providerId)
        assertEquals(1, provider.titleSearches)
    }

    @Test fun titleOnlyFallbackDoesNotAcceptASimilarlyNamedSongOrVersion() = runTest(dispatcher) {
        val provider = Provider { null }
        provider.titleResults = listOf(synced.copy(title = "Song (Live)"), synced.copy(title = "Another Song"))
        assertEquals(StreamingLyricsKind.UNAVAILABLE,
            LrcLibStreamingLyricsRepository(provider, dispatcher).lyrics(track).kind)
    }

    @Test fun failedAlternateIdentityLookupPreservesPreviouslyMatchedPlainLyrics() = runTest(dispatcher) {
        val noisyTrack = track.copy(title = "Artist - Song", artist = "Uploader")
        var requests = 0
        val provider = Provider {
            if (++requests == 2) throw IOException("alternate lookup offline")
            synced.copy(title = "Artist - Song", artist = "Uploader", syncedLyrics = null)
        }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        val result = repository.lyrics(noisyTrack)
        assertEquals(StreamingLyricsKind.PLAIN, result.kind)
        assertEquals("First\nSecond", result.plainText)
        assertEquals(2, provider.gets)
        assertEquals(1, provider.searches)
    }

    @Test fun cancellationDuringAlternateLookupIsNotHiddenByPreviouslyMatchedPlainLyrics() = runTest(dispatcher) {
        var requests = 0
        val provider = Provider {
            if (++requests == 2) {
                currentCoroutineContext()[Job]!!.cancel()
                throw IOException("cancelled HTTP call")
            }
            synced.copy(title = "Artist - Song", artist = "Uploader", syncedLyrics = null)
        }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        val request = async { repository.lyrics(track.copy(title = "Artist - Song", artist = "Uploader")) }
        runCurrent()
        assertTrue(request.isCancelled)
        try { request.await(); fail("Expected cancellation") }
        catch (_: CancellationException) { }
        assertEquals(2, provider.gets)
    }

    @Test fun networkFailuresAreNotNegativeCached() = runTest(dispatcher) {
        var failing = true
        val provider = Provider { if (failing) throw IOException("offline"); synced }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        try { repository.lyrics(track); fail("Expected failure") }
        catch (failure: StreamingLyricsException) { assertEquals(StreamingLyricsFailure.NETWORK, failure.failure) }
        failing = false
        assertEquals(StreamingLyricsKind.SYNCED, repository.lyrics(track).kind)
        assertEquals(2, provider.gets)
    }

    @Test fun cancellingTheOwnerLetsAnotherObserverContinueInItsOwnScope() = runTest(dispatcher) {
        val provider = Provider { delay(100); synced }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher)
        val owner = launch { repository.lyrics(track) }
        runCurrent()
        val observer = async { repository.lyrics(track) }
        runCurrent()
        owner.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(StreamingLyricsKind.SYNCED, observer.await().kind)
        assertEquals(2, provider.gets)
    }

    @Test fun timeoutIsRecoverableAndDoesNotCancelTheCaller() = runTest(dispatcher) {
        val provider = Provider { delay(10_000); synced }
        val repository = LrcLibStreamingLyricsRepository(provider, dispatcher, timeoutMs = 100)
        try { repository.lyrics(track); fail("Expected timeout") }
        catch (failure: StreamingLyricsException) { assertEquals(StreamingLyricsFailure.NETWORK, failure.failure) }
        assertFalse(coroutineContext[kotlinx.coroutines.Job]!!.isCancelled)
    }

    private class Provider(private val load: suspend () -> LrcLibRecord?) : StreamingLyricsProvider {
        var gets = 0
        var searches = 0
        var results = emptyList<LrcLibRecord>()
        var titleResults = emptyList<LrcLibRecord>()
        var titleSearches = 0
        var searchFailure: IOException? = null
        override suspend fun get(identity: LyricsIdentity): LrcLibRecord? { gets++; return load() }
        override suspend fun search(identity: LyricsIdentity): List<LrcLibRecord> {
            searches++
            searchFailure?.let { throw it }
            return results
        }
        override suspend fun searchTitle(identity: LyricsIdentity): List<LrcLibRecord> {
            titleSearches++
            return titleResults
        }
    }
}
