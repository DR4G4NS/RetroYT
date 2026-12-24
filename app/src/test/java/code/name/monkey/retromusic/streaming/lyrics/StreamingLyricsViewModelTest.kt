package code.name.monkey.retromusic.streaming.lyrics

import androidx.lifecycle.ViewModelStore
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingLyricsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val track = StreamingTrack("dQw4w9WgXcQ", "Song", "Artist", 200_000, null)
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }
    private fun model(load: suspend (StreamingTrack) -> StreamingLyricsResult) =
        StreamingLyricsViewModel(object : StreamingLyricsRepository {
            override suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean) = load(track)
        }).also { store.put("lyrics", it) }

    @Test fun oldNonCooperativeResponseCannotReplaceTheCurrentTrack() = runTest(dispatcher) {
        val model = model {
            if (it.id == track.id) withContext(NonCancellable) { delay(1_000) }
            StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = it.title)
        }
        model.load(track)
        runCurrent()
        val next = track.copy(id = "00000000000", title = "Next Song")
        model.load(next)
        runCurrent()
        assertEquals("Next Song", model.state.value.lyrics?.plainText)
        advanceUntilIdle()
        assertEquals(next.id, model.state.value.trackId)
        assertEquals("Next Song", model.state.value.lyrics?.plainText)
    }

    @Test fun clearingTheSheetCancelsAndRejectsLateLyrics() = runTest(dispatcher) {
        val model = model { withContext(NonCancellable) { delay(1_000) }; StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = "Old") }
        model.load(track)
        runCurrent()
        model.clear()
        advanceUntilIdle()
        assertEquals(StreamingLyricsState(), model.state.value)
    }

    @Test fun repeatedPlayerTicksDoNotRefetchAndDurationChangeDoes() = runTest(dispatcher) {
        var requests = 0
        val model = model { requests++; StreamingLyricsResult(StreamingLyricsKind.INSTRUMENTAL) }
        model.load(track)
        advanceUntilIdle()
        repeat(20) { model.load(track.copy()) }
        advanceUntilIdle()
        assertEquals(1, requests)
        model.load(track.copy(durationMs = 210_000))
        advanceUntilIdle()
        assertEquals(2, requests)
        assertEquals(StreamingLyricsPhase.INSTRUMENTAL, model.state.value.phase)
    }

    @Test fun retryRecoversAfterAProviderFailure() = runTest(dispatcher) {
        var failed = true
        val model = model {
            if (failed) throw StreamingLyricsException(StreamingLyricsFailure.NETWORK)
            StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = "Available")
        }
        model.load(track)
        advanceUntilIdle()
        assertEquals(StreamingLyricsPhase.ERROR, model.state.value.phase)
        assertEquals(StreamingLyricsFailure.NETWORK, model.state.value.failure)
        failed = false
        model.retry()
        advanceUntilIdle()
        assertEquals(StreamingLyricsPhase.PLAIN, model.state.value.phase)
    }

    @Test fun localVideoLyricsNeverCallAnOnlineProviderOrReloadOnPlayerTicks() = runTest(dispatcher) {
        var localReads = 0
        val model = StreamingLyricsViewModel(object : StreamingLyricsRepository {
            override suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean): StreamingLyricsResult =
                throw AssertionError("A local video must not perform a network lyric lookup")
        }, object : StreamingLocalLyricsRepository {
            override suspend fun lyrics(mediaUri: String, durationMs: Long, forceRefresh: Boolean): StreamingLyricsResult {
                localReads++
                return parseOfflineLyrics("[00:01.00]Primera\n[00:03.00]Segunda", durationMs)
            }
        }).also { store.put("lyrics", it) }
        val uri = "content://media/external/video/media/42"
        model.loadLocal(uri, 190_000)
        advanceUntilIdle()
        repeat(20) { model.loadLocal(uri, 190_000) }
        advanceUntilIdle()
        assertEquals(1, localReads)
        assertEquals(uri, model.state.value.trackId)
        assertEquals(StreamingLyricsPhase.SYNCED, model.state.value.phase)
        model.clear()
        assertEquals(StreamingLyricsState(), model.state.value)
    }

    @Test fun anOldLocalVideoReadCannotOverwriteNewOnlineLyrics() = runTest(dispatcher) {
        val model = StreamingLyricsViewModel(object : StreamingLyricsRepository {
            override suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean) =
                StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = "Online")
        }, object : StreamingLocalLyricsRepository {
            override suspend fun lyrics(mediaUri: String, durationMs: Long, forceRefresh: Boolean): StreamingLyricsResult {
                withContext(NonCancellable) { delay(1_000) }
                return StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = "Old video")
            }
        }).also { store.put("lyrics", it) }
        model.loadLocal("content://media/external/video/media/42", 190_000)
        runCurrent()
        model.load(track)
        advanceUntilIdle()
        assertEquals(track.id, model.state.value.trackId)
        assertEquals("Online", model.state.value.lyrics?.plainText)
    }

    @Test fun localRetryUsesTheSameUriAndForcesARefresh() = runTest(dispatcher) {
        val requests = mutableListOf<Pair<String, Boolean>>()
        val model = StreamingLyricsViewModel(object : StreamingLyricsRepository {
            override suspend fun lyrics(track: StreamingTrack, forceRefresh: Boolean): StreamingLyricsResult =
                throw AssertionError("Local retry must stay offline")
        }, object : StreamingLocalLyricsRepository {
            override suspend fun lyrics(mediaUri: String, durationMs: Long, forceRefresh: Boolean): StreamingLyricsResult {
                requests += mediaUri to forceRefresh
                return if (forceRefresh) StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = "Available")
                    else StreamingLyricsResult(StreamingLyricsKind.UNAVAILABLE)
            }
        }).also { store.put("lyrics", it) }
        val uri = "content://media/external/video/media/42"
        model.loadLocal(uri, 190_000)
        advanceUntilIdle()
        assertEquals(StreamingLyricsPhase.UNAVAILABLE, model.state.value.phase)
        model.retry()
        advanceUntilIdle()
        assertEquals(listOf(uri to false, uri to true), requests)
        assertEquals(StreamingLyricsPhase.PLAIN, model.state.value.phase)
    }
}
