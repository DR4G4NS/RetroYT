package code.name.monkey.retromusic.streaming

import androidx.lifecycle.ViewModelStore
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingAlbumTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val firstAlbum = StreamingAlbum("OLAK5uy_first_album", "Album", "Artist", null)
    private val secondAlbum = firstAlbum.copy(id = "OLAK5uy_second_album", title = "Another album")
    private val tracks = listOf(
        StreamingTrack("zyxwvutsrqp", "Opening", "Artist", 180_000, null),
        StreamingTrack("abcdefghijk", "Middle", "Artist", 190_000, null),
        StreamingTrack("lmnopqrstuv", "Closing", "Artist", 200_000, null)
    )

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    private fun model(response: suspend (StreamingAlbum) -> StreamingAlbumTracks): StreamingViewModel {
        val repository = object : StreamingRepository {
            override suspend fun search(query: String) = emptyList<StreamingTrack>()
            override suspend fun albumTracks(album: StreamingAlbum) = response(album)
            override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio = error("Not used")
            override fun invalidate(videoId: String) = Unit
        }
        return StreamingViewModel(repository).also { store.put("album", it) }
    }

    @Test fun `opening an album preserves provider order and selected queue offset`() = runTest(dispatcher) {
        val model = model { StreamingAlbumTracks(tracks) }
        model.openAlbum(firstAlbum)
        runCurrent()
        assertEquals(tracks, model.album.value.tracks)
        val selected = streamingQueueWindow(model.album.value.tracks, 1, StreamingLibraryLimits.QUEUE)!!
        assertEquals(tracks, selected.items)
        assertEquals(1, selected.selectedIndex)
        assertFalse(model.album.value.loading)
    }

    @Test fun `a slow previous album cannot overwrite the newly opened album`() = runTest(dispatcher) {
        val model = model {
            if (it.id == firstAlbum.id) withContext(NonCancellable) { delay(1_000) }
            StreamingAlbumTracks(listOf(tracks.first().copy(title = it.title)))
        }
        model.openAlbum(firstAlbum)
        runCurrent()
        model.openAlbum(secondAlbum)
        advanceUntilIdle()
        assertEquals(secondAlbum, model.album.value.selected)
        assertEquals(secondAlbum.title, model.album.value.tracks.single().title)
    }

    @Test fun `closing an album cancels its load and stale results stay closed`() = runTest(dispatcher) {
        val model = model { withContext(NonCancellable) { delay(1_000) }; StreamingAlbumTracks(tracks) }
        model.openAlbum(firstAlbum)
        runCurrent()
        model.closeAlbum()
        advanceUntilIdle()
        assertEquals(StreamingAlbumViewState(), model.album.value)
    }

    @Test fun `album failure leaves a retryable state and retry preserves track order`() = runTest(dispatcher) {
        var failing = true
        val model = model {
            if (failing) throw StreamingException(StreamingFailure.NETWORK)
            StreamingAlbumTracks(tracks)
        }
        model.openAlbum(firstAlbum)
        runCurrent()
        assertEquals(StreamingFailure.NETWORK, model.album.value.failure)
        assertFalse(model.album.value.loading)
        failing = false
        model.openAlbum(firstAlbum, force = true)
        runCurrent()
        assertEquals(tracks, model.album.value.tracks)
        assertNull(model.album.value.failure)
    }

    @Test fun `native albums require a bounded playlist identifier and safe metadata`() {
        assertTrue(firstAlbum.validated() != null)
        assertNull(firstAlbum.copy(id = "../../other").validated())
        assertNull(firstAlbum.copy(thumbnailUrl = "http://example.com/art.jpg").validated())
        assertNull(firstAlbum.copy(title = " ").validated())
    }
}
