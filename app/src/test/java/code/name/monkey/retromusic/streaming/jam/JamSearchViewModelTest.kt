package code.name.monkey.retromusic.streaming.jam

import androidx.lifecycle.ViewModelStore
import code.name.monkey.retromusic.streaming.ResolvedStreamingAudio
import code.name.monkey.retromusic.streaming.StreamingRepository
import code.name.monkey.retromusic.streaming.StreamingSearchResultsPage
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class JamSearchViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { store.clear(); Dispatchers.resetMain() }

    @Test fun retryKeepsRowsAndUsesTheFailedContinuation() = runTest(dispatcher) {
        var fail = true
        val requests = mutableListOf<String?>()
        val first = StreamingTrack("abcdefghijk", "First", "Artist", 1_000, null)
        val second = first.copy(id = "lmnopqrstuv", title = "Second")
        val model = JamSearchViewModel(repository { token ->
            requests += token
            if (token == null) StreamingSearchResultsPage(listOf(first), "page-2")
            else if (fail) throw IOException("temporary")
            else StreamingSearchResultsPage(listOf(second))
        }).also { store.put("search", it) }
        model.search("music", immediate = true)
        model.state.first { !it.loading }
        model.more()
        model.state.first { it.failed }
        assertEquals(listOf(first), model.state.value.tracks)
        fail = false
        model.retry()
        assertEquals(listOf(first), model.state.value.tracks)
        model.state.first { !it.loading }
        assertEquals(listOf(null, "page-2", "page-2"), requests)
        assertEquals(listOf(first, second), model.state.value.tracks)
    }

    @Test fun firstPageFailureCanBeRetriedWithoutChangingTheQuery() = runTest(dispatcher) {
        var attempts = 0
        val model = JamSearchViewModel(repository {
            if (++attempts == 1) throw IOException("temporary")
            StreamingSearchResultsPage(emptyList())
        }).also { store.put("search", it) }
        model.search("music", immediate = true)
        model.state.first { it.failed }
        model.retry()
        model.state.first { !it.loading }
        assertEquals(2, attempts)
        assertEquals("music", model.state.value.query)
        assertTrue(!model.state.value.failed)
    }

    private fun repository(page: suspend (String?) -> StreamingSearchResultsPage) = object : StreamingRepository {
        override suspend fun search(query: String) = page(null).tracks
        override suspend fun searchPage(query: String, continuation: String?) = page(continuation)
        override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio = error("Not needed")
        override fun invalidate(videoId: String) = Unit
    }
}
