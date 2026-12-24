package code.name.monkey.retromusic.streaming

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() = runTest(dispatcher) {
        // Home shelves calculate on Default. Await cancellation before removing Main so a
        // returning computation cannot leak an Android dispatcher failure into the next test.
        val job = store["streaming"]?.viewModelScope?.coroutineContext?.get(Job)
        try {
            store.clear()
            job?.join()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun model(repository: StreamingRepository, library: StreamingLibraryRepository? = null): StreamingViewModel =
        StreamingViewModel(repository, localLibrary = library).also { store.put("streaming", it) }

    @Test fun `empty first pages advance to songs while a chain of empty cursors remains bounded`() = runTest(dispatcher) {
        val calls = mutableListOf<String?>()
        val repository = PagedRepository { _, cursor ->
            calls += cursor
            when (cursor) {
                null -> StreamingSearchResultsPage(emptyList(), "one")
                "one" -> StreamingSearchResultsPage(emptyList(), "two")
                else -> StreamingSearchResultsPage(listOf(track("Found")))
            }
        }
        val model = model(repository)
        model.search("song", immediate = true)
        runCurrent()
        assertEquals(listOf(null, "one", "two"), calls)
        assertEquals("Found", model.state.value.tracks.single().title)

        var requests = 0
        val empty = StreamingViewModel(PagedRepository { _, _ ->
            StreamingSearchResultsPage(emptyList(), "cursor_${++requests}")
        }).also { store.put("bounded", it) }
        empty.search("empty", immediate = true)
        runCurrent()
        assertEquals(5, requests)
        assertEquals(StreamingSearchPhase.EMPTY, empty.state.value.phase)
        assertEquals("cursor_5", empty.state.value.nextPageToken)
        empty.loadMore()
        empty.state.first { !it.loadingMore }
        assertEquals(10, requests)
        assertEquals("cursor_10", empty.state.value.nextPageToken)
    }

    @Test fun `failure after an empty first page retries that exact cursor`() = runTest(dispatcher) {
        val requests = mutableListOf<String?>()
        var fail = true
        val model = model(PagedRepository { _, cursor ->
            requests += cursor
            if (cursor == null) StreamingSearchResultsPage(emptyList(), "next")
            else if (fail) throw StreamingException(StreamingFailure.NETWORK)
            else StreamingSearchResultsPage(listOf(track("Recovered")))
        })
        model.search("song", immediate = true)
        runCurrent()
        assertEquals(StreamingSearchPhase.EMPTY, model.state.value.phase)
        assertEquals("next", model.state.value.nextPageToken)
        assertEquals(StreamingFailure.NETWORK, model.state.value.pageFailure)
        model.loadMore()
        model.state.first { !it.loadingMore }
        assertEquals("next", model.state.value.nextPageToken)
        fail = false
        model.retry()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(null, "next", "next", "next"), requests)
        assertEquals("Recovered", model.state.value.tracks.single().title)
    }

    @Test fun `expired cursor renewal retains all existing rows even if renewal fails`() = runTest(dispatcher) {
        val first = track("First")
        val second = first.copy(id = "00000000002", title = "Second")
        var invalidated = false
        var failRenewal = true
        val model = model(PagedRepository(onInvalidate = { invalidated = true }) { _, cursor ->
            when {
                cursor == "second" -> StreamingSearchResultsPage(listOf(second), "expired")
                cursor == "expired" -> throw StreamingSearchPageExpiredException()
                invalidated && failRenewal -> throw StreamingException(StreamingFailure.NETWORK)
                else -> StreamingSearchResultsPage(listOf(first), if (invalidated) "fresh" else "second")
            }
        })
        model.search("song", immediate = true)
        runCurrent()
        model.loadMore()
        model.state.first { !it.loadingMore }
        model.loadMore()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(first, second), model.state.value.tracks)
        assertTrue(model.state.value.refreshCursorOnRetry)
        assertEquals(StreamingFailure.NETWORK, model.state.value.pageFailure)
        failRenewal = false
        model.retry()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(first, second), model.state.value.tracks)
        assertEquals("fresh", model.state.value.nextPageToken)
        assertEquals(null, model.state.value.pageFailure)
    }

    @Test fun `video mode remains selected through pagination retries and clearing query`() = runTest(dispatcher) {
        val calls = mutableListOf<String?>()
        val repository = object : StreamingRepository {
            override suspend fun search(query: String): List<StreamingTrack> = error("Unexpected ordinary search")
            override suspend fun searchVideoPage(query: String, continuation: String?): StreamingSearchResultsPage {
                calls += continuation
                return StreamingSearchResultsPage(listOf(track("Video").copy(id = if (continuation == null)
                    "00000000001" else "00000000002")), if (continuation == null) "next" else null)
            }
            override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio = error("Unused")
            override fun invalidate(videoId: String) = Unit
        }
        val model = model(repository)
        model.setSearchVideos(true)
        model.search("music", immediate = true)
        runCurrent()
        model.loadMore()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(null, "next"), calls)
        assertEquals(2, model.state.value.tracks.size)
        model.search("")
        assertTrue(model.state.value.videoOnly)
        model.setSearchVideos(false)
        assertTrue(!model.state.value.videoOnly)
    }

    @Test fun `retry after previous local page failure preserves last page then returns to previous`() = runTest(dispatcher) {
        val backing = MemoryStreamingPlaylistPageStorage()
        var failReads = false
        val pages = object : StreamingPlaylistPageStorage by backing {
            override fun read(playlistId: String, page: Int): List<StreamingTrack> {
                if (failReads) throw java.io.IOException("Disk temporarily unavailable")
                return backing.read(playlistId, page)
            }
        }
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher, playlistPages = pages)
        val saved = library.beginRemoteImport("Paged", "PL_paged", "a".repeat(64))
        val tracks = (0 until 200).map { track("Song $it").copy(id = "%011d".format(it)) }
        val complete = library.appendRemoteImportPage(saved.id, tracks, null)
        val model = model(FakeRepository { emptyList() }, library)
        model.openLocalPlaylist(complete)
        runCurrent()
        model.moreLocalTracks()
        runCurrent()
        assertEquals(100, model.playlist.value.offset)
        assertEquals(null, model.playlist.value.nextOffset)
        failReads = true
        model.previousLocalTracks()
        runCurrent()
        assertEquals(100, model.playlist.value.offset)
        assertEquals(0, model.playlist.value.failedOffset)
        assertEquals(tracks.drop(100), model.playlist.value.tracks)
        failReads = false
        model.retryLocalTracks()
        runCurrent()
        assertEquals(0, model.playlist.value.offset)
        assertEquals(tracks.take(100), model.playlist.value.tracks)
        assertEquals(null, model.playlist.value.failedOffset)
    }

    @Test fun `typing sends only the last debounced query`() = runTest(dispatcher) {
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository)
        model.search("f")
        runCurrent()
        advanceTimeBy(100)
        model.search("focus")
        runCurrent()
        advanceTimeBy(349)
        runCurrent()
        assertTrue(repository.queries.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("focus"), repository.queries)
        assertEquals(StreamingSearchPhase.RESULTS, model.state.value.phase)
    }

    @Test fun `submit bypasses the debounce without issuing duplicate requests`() = runTest(dispatcher) {
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository)
        model.search("song")
        runCurrent()
        model.search("song", immediate = true)
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("song"), repository.queries)
    }

    @Test fun `an old noncooperative result never replaces the latest query`() = runTest(dispatcher) {
        val repository = FakeRepository { query ->
            if (query == "old") withContext(NonCancellable) { delay(1_000) }
            listOf(track(query))
        }
        val model = model(repository)
        model.search("old", immediate = true)
        runCurrent()
        model.search("new", immediate = true)
        runCurrent()
        assertEquals("new", model.state.value.tracks.single().title)
        advanceUntilIdle()
        assertEquals("new", model.state.value.query)
        assertEquals("new", model.state.value.tracks.single().title)
    }

    @Test fun `clearing the query cancels pending work and restores idle`() = runTest(dispatcher) {
        val repository = FakeRepository { delay(1_000); listOf(track(it)) }
        val model = model(repository)
        model.search("song", immediate = true)
        runCurrent()
        model.search("  ")
        advanceUntilIdle()
        assertEquals(StreamingSearchState(), model.state.value)
    }

    @Test fun `empty searches render a distinct empty state`() = runTest(dispatcher) {
        val model = model(FakeRepository { emptyList() })
        model.search("missing", immediate = true)
        runCurrent()
        assertEquals(StreamingSearchPhase.EMPTY, model.state.value.phase)
        assertEquals("missing", model.state.value.query)
    }

    @Test fun `network failures leave loading and retry recovers the same query`() = runTest(dispatcher) {
        var unavailable = true
        val repository = FakeRepository {
            if (unavailable) throw StreamingException(StreamingFailure.NETWORK)
            listOf(track(it))
        }
        val model = model(repository)
        model.search("song", immediate = true)
        runCurrent()
        assertEquals(StreamingSearchPhase.ERROR, model.state.value.phase)
        assertEquals(StreamingFailure.NETWORK, model.state.value.failure)
        unavailable = false
        model.retry()
        runCurrent()
        assertEquals(StreamingSearchPhase.RESULTS, model.state.value.phase)
        assertEquals(listOf("song", "song"), repository.queries)
    }

    @Test fun `unexpected provider failures become safe service errors`() = runTest(dispatcher) {
        val model = model(FakeRepository { throw IllegalStateException("provider internals") })
        model.search("song", immediate = true)
        runCurrent()
        assertEquals(StreamingSearchPhase.ERROR, model.state.value.phase)
        assertEquals(StreamingFailure.SERVICE, model.state.value.failure)
    }

    @Test fun `queries are trimmed and bounded before reaching the provider`() = runTest(dispatcher) {
        val repository = FakeRepository { emptyList() }
        val model = model(repository)
        model.search("  " + "a".repeat(250) + "  ", immediate = true)
        runCurrent()
        assertEquals("a".repeat(200), repository.queries.single())
    }

    @Test fun `continuation appends unique songs and keeps the first page on failure`() = runTest(dispatcher) {
        val first = track("First")
        val second = first.copy(id = "ijklmnopqrs", title = "Second")
        var fail = true
        val repository = PagedRepository { _, continuation ->
            if (continuation == null) StreamingSearchResultsPage(listOf(first), "next")
            else if (fail) throw StreamingException(StreamingFailure.NETWORK)
            else StreamingSearchResultsPage(listOf(first, second))
        }
        val model = model(repository)
        model.search("song", immediate = true)
        runCurrent()
        model.loadMore()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(first), model.state.value.tracks)
        assertEquals(StreamingFailure.NETWORK, model.state.value.pageFailure)
        assertEquals("next", model.state.value.nextPageToken)
        fail = false
        model.loadMore()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(first, second), model.state.value.tracks)
        assertEquals(null, model.state.value.nextPageToken)
        assertEquals(null, model.state.value.pageFailure)
    }

    @Test fun `a pending continuation never overwrites a different search`() = runTest(dispatcher) {
        val repository = PagedRepository { query, continuation ->
            if (continuation != null) withContext(NonCancellable) { delay(1_000) }
            StreamingSearchResultsPage(listOf(track(query)), if (continuation == null) "next" else null)
        }
        val model = model(repository)
        model.search("old", immediate = true)
        runCurrent()
        model.loadMore()
        runCurrent()
        model.search("new", immediate = true)
        advanceUntilIdle()
        assertEquals("new", model.state.value.query)
        assertEquals("new", model.state.value.tracks.single().title)
        assertTrue(!model.state.value.loadingMore)
    }

    @Test fun `expired continuation refreshes the initial cache and pagination recovers`() = runTest(dispatcher) {
        val first = track("First")
        val second = first.copy(id = "ijklmnopqrs", title = "Second")
        val requests = mutableListOf<String?>()
        var refreshed = false
        val repository = PagedRepository(onInvalidate = { query ->
            assertEquals("song", query)
            refreshed = true
        }) { _, continuation ->
            requests += continuation
            when (continuation) {
                null -> StreamingSearchResultsPage(listOf(first), if (refreshed) "fresh" else "expired")
                "expired" -> throw StreamingSearchPageExpiredException()
                "fresh" -> StreamingSearchResultsPage(listOf(second))
                else -> error("Unexpected continuation")
            }
        }
        val model = model(repository)
        model.search("song", immediate = true)
        runCurrent()
        model.loadMore()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(null, "expired", null), requests)
        assertEquals(StreamingSearchPhase.RESULTS, model.state.value.phase)
        assertEquals("fresh", model.state.value.nextPageToken)
        assertEquals(null, model.state.value.pageFailure)
        model.loadMore()
        model.state.first { !it.loadingMore }
        assertEquals(listOf(first, second), model.state.value.tracks)
        assertEquals(null, model.state.value.nextPageToken)
    }

    @Test fun `an expired old continuation never restarts a different search`() = runTest(dispatcher) {
        val invalidated = mutableListOf<String>()
        val repository = PagedRepository(onInvalidate = invalidated::add) { query, continuation ->
            if (continuation != null) {
                withContext(NonCancellable) { delay(1_000) }
                throw StreamingSearchPageExpiredException()
            }
            StreamingSearchResultsPage(listOf(track(query)), "next")
        }
        val model = model(repository)
        model.search("old", immediate = true)
        runCurrent()
        model.loadMore()
        runCurrent()
        model.search("new", immediate = true)
        advanceUntilIdle()
        assertEquals("new", model.state.value.query)
        assertTrue(invalidated.isEmpty())
    }

    @Test fun `home discovery is retained and does not replace search state`() = runTest(dispatcher) {
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository)
        model.loadHome("music")
        runCurrent()
        model.loadHome("music")
        model.search("artist", immediate = true)
        runCurrent()
        assertEquals(listOf("music", "music music video", "artist"), repository.queries)
        assertEquals(listOf("music"), repository.albumQueries)
        assertEquals("music", model.home.value.tracks.single().title)
        assertEquals("artist", model.state.value.query)
    }

    @Test fun `home refresh invalidates cached shelves and requests a new discovery mix`() = runTest(dispatcher) {
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        model.loadHome("music", force = true)
        model.home.first { it.loaded && !it.loading }
        assertTrue(repository.invalidated.containsAll(listOf("music", "music music video")))
        assertEquals(listOf("music", "music"), repository.albumQueries)
        assertTrue(repository.queries.contains("music live sessions"))
        assertEquals("music live sessions", model.home.value.tracks.single().title)
        assertTrue(!model.home.value.loading)
    }

    @Test fun `a failed video shelf preserves songs and finishes loading`() = runTest(dispatcher) {
        val repository = FakeRepository { query ->
            if (query.endsWith("music video")) throw StreamingException(StreamingFailure.NETWORK)
            listOf(track(query))
        }
        val model = model(repository)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        assertEquals("music", model.home.value.tracks.single().title)
        assertEquals(null, model.home.value.failure)
        assertEquals(StreamingFailure.NETWORK, model.home.value.videoFailure)
        assertTrue(model.home.value.loaded)
        assertTrue(!model.home.value.loading)
    }

    @Test fun `old noncooperative home shelves never replace refreshed recommendations`() = runTest(dispatcher) {
        val repository = FakeRepository { query ->
            if (query.startsWith("old")) withContext(NonCancellable) { delay(1_000) }
            listOf(track(query))
        }
        val model = model(repository)
        model.loadHome("old")
        runCurrent()
        model.loadHome("new")
        advanceUntilIdle()
        model.home.first { it.query == "new" && it.loaded && !it.loading }
        assertEquals("new", model.home.value.query)
        assertEquals("new", model.home.value.tracks.single().title)
    }

    @Test fun `home refreshes after listening history arrives without reopening the screen`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository, library)
        model.setHomeVisible(true)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        library.recordPlayback(track("Song").copy(artist = "New Artist"))
        runCurrent()
        advanceTimeBy(751)
        model.home.first { it.tracks.firstOrNull()?.title == "New Artist music" && !it.loading }
        assertTrue(repository.queries.contains("New Artist music"))
        assertTrue(model.home.value.personalized)
    }

    @Test fun `position checkpoints and search history do not refetch recommendation shelves`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        library.recordPlayback(track("Song"))
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository, library)
        model.setHomeVisible(true)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        advanceTimeBy(751)
        runCurrent()
        val requests = repository.queries.toList()
        library.savePlayback(StreamingPlaybackSnapshot(listOf(track("Song")), positionMs = 5_000))
        library.rememberSearch("different search")
        runCurrent()
        advanceTimeBy(751)
        runCurrent()
        assertEquals(requests, repository.queries)
    }

    @Test fun `hidden home defers discovery requests until the screen returns`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository, library)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        val requests = repository.queries.toList()
        library.recordPlayback(track("Song").copy(artist = "New Artist"))
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(requests, repository.queries)
        model.setHomeVisible(true)
        runCurrent()
        advanceTimeBy(751)
        model.home.first { it.tracks.firstOrNull()?.title == "New Artist music" && !it.loading }
    }

    @Test fun `personal recommendations appear before slow public shelves and survive their completion`() = runTest(dispatcher) {
        val public = CompletableDeferred<Unit>()
        val personal = track("Personal")
        val catalogue = personal.copy(id = "ijklmnopqrs", title = "Public")
        val repository = FakeRepository { public.await(); listOf(catalogue) }
        val model = StreamingViewModel(repository, personalHome = { listOf(personal) })
            .also { store.put("streaming", it) }
        model.loadHome("music")
        runCurrent()
        assertEquals(listOf(personal), model.home.value.tracks)
        assertTrue(model.home.value.loading)
        public.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(personal, catalogue), model.home.value.tracks)
        assertTrue(model.home.value.personalized)
    }

    @Test fun `slow secondary artist never hides a ready discovery page`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        library.toggleFavorite(track("Second").copy(id = "00000000001", artist = "Second"))
        library.recordPlayback(track("First").copy(artist = "First"))
        val repository = FakeRepository { query ->
            if (query == "Second music") delay(60_000)
            listOf(track(query))
        }
        val model = model(repository, library)
        model.loadHome("music")
        runCurrent()
        model.home.first { it.tracks.firstOrNull()?.title == "First music" }
        assertTrue(model.home.value.loading)
        advanceTimeBy(4_001)
        model.home.first { it.loaded && !it.loading }
        assertEquals("First music", model.home.value.tracks.single().title)
        assertEquals(null, model.home.value.failure)
    }

    @Test fun `failed primary artist can recover from another listening seed`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        library.toggleFavorite(track("Second").copy(id = "00000000001", artist = "Second"))
        library.recordPlayback(track("First").copy(artist = "First"))
        val repository = FakeRepository { query ->
            if (query == "First music") throw StreamingException(StreamingFailure.NETWORK)
            listOf(track(query))
        }
        val model = model(repository, library)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        assertEquals("Second music", model.home.value.tracks.single().title)
        assertEquals(null, model.home.value.failure)
    }

    @Test fun `personal feed failure preserves public recommendations`() = runTest(dispatcher) {
        val repository = FakeRepository { listOf(track(it)) }
        val model = StreamingViewModel(repository, personalHome = { throw java.io.IOException("unavailable") })
            .also { store.put("streaming", it) }
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        assertEquals("music", model.home.value.tracks.single().title)
        assertEquals(null, model.home.value.failure)
        assertTrue(!model.home.value.loading)
    }

    @Test fun `leaving home cancels pending feeds and ignores noncooperative personal results`() = runTest(dispatcher) {
        var request = 0
        val repository = FakeRepository { listOf(track(it)) }
        val model = StreamingViewModel(repository, personalHome = {
            if (++request == 1) withContext(NonCancellable) { delay(1_000); listOf(track("Old personal")) }
            else listOf(track("New personal"))
        }).also { store.put("streaming", it) }
        model.setHomeVisible(true)
        model.loadHome("music")
        runCurrent()
        model.setHomeVisible(false)
        model.setHomeVisible(true)
        model.loadHome("music")
        advanceUntilIdle()
        assertEquals("New personal", model.home.value.tracks.first().title)
    }

    @Test fun `home uses the Music catalogue while explicit searches still use all uploads`() = runTest(dispatcher) {
        val repository = FakeRepository { listOf(track(it)) }
        val model = model(repository)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        model.search("independent cover", immediate = true)
        runCurrent()
        assertEquals(listOf("music", "music music video"), repository.musicQueries)
        assertEquals("independent cover", repository.queries.last())
        assertEquals("independent cover", model.state.value.tracks.single().title)
    }

    @Test fun `history radio is visible before a slow artist search and survives its completion`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        library.recordPlayback(track("Seed"))
        val releasePublic = CompletableDeferred<Unit>()
        val discovery = track("A different artist").copy(id = "00000000001", artist = "Another artist")
        val public = track("Public").copy(id = "00000000002")
        val repository = FakeRepository { releasePublic.await(); listOf(public) }
        repository.radioResponse = { listOf(discovery) }
        val model = model(repository, library)
        model.loadHome("music")
        model.home.first { discovery in it.tracks }
        assertTrue(model.home.value.personalized)
        assertTrue(model.home.value.loading)
        releasePublic.complete(Unit)
        model.home.first { it.loaded && !it.loading }
        assertEquals(listOf(discovery, public), model.home.value.tracks)
    }

    @Test fun `a slow radio cannot hold up the available home catalogue`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        library.recordPlayback(track("Seed"))
        val repository = FakeRepository { listOf(track("Available").copy(id = "00000000001")) }
        repository.radioResponse = { delay(60_000); emptyList() }
        val model = model(repository, library)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        assertEquals("Available", model.home.value.tracks.single().title)
        advanceTimeBy(4_001)
        runCurrent()
        assertEquals(null, model.home.value.failure)
    }

    @Test fun `empty cold start recovers songs from one independent Music query`() = runTest(dispatcher) {
        val library = StreamingLibraryRepository(MemoryStorage(), dispatcher = dispatcher)
        val fallback = StreamingHomeQueries.from(StreamingLibrarySnapshot(), "music", 0).fallbackDiscoveryQuery!!
        val song = track("A popular song")
        val repository = FakeRepository { query -> if (query == fallback) listOf(song) else emptyList() }
        val model = model(repository, library)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading && it.quickPicks.isNotEmpty() }
        assertEquals(listOf(song), model.home.value.tracks)
        assertEquals(listOf(song), model.home.value.quickPicks)
        assertEquals(1, repository.musicQueries.count { it == fallback })
        assertEquals(3, repository.musicQueries.size)
        assertEquals(null, model.home.value.failure)
    }

    @Test fun `populated cold start and blocked requests never issue fallback traffic`() = runTest(dispatcher) {
        val populated = FakeRepository { listOf(track("Song")) }
        val model = model(populated)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        assertEquals(2, populated.musicQueries.size)
        val blocked = FakeRepository { throw StreamingException(StreamingFailure.BLOCKED) }
        val other = StreamingViewModel(blocked).also { store.put("blocked", it) }
        other.loadHome("music")
        other.home.first { it.loaded && !it.loading }
        assertEquals(2, blocked.musicQueries.size)
        assertEquals(StreamingFailure.BLOCKED, other.home.value.failure)
    }

    @Test fun `cold start fallback has a bounded deadline and offers retry on timeout`() = runTest(dispatcher) {
        val fallback = StreamingHomeQueries.from(StreamingLibrarySnapshot(), "music", 0).fallbackDiscoveryQuery!!
        val repository = FakeRepository { query ->
            if (query == fallback) delay(60_000)
            emptyList()
        }
        val model = model(repository)
        model.loadHome("music")
        model.home.first { it.loaded && !it.loading }
        assertEquals(StreamingFailure.NETWORK, model.home.value.failure)
        assertTrue(testScheduler.currentTime < 10_000)
        assertEquals(1, repository.musicQueries.count { it == fallback })
    }

    private class MemoryStorage : StreamingLibraryStorage {
        private var encoded: String? = null
        override fun read(): String? = encoded
        override fun write(encoded: String) { this.encoded = encoded }
    }

    private fun track(title: String) = StreamingTrack("abcdefghijk", title, "Artist", 100_000L, null)

    private class FakeRepository(private val response: suspend (String) -> List<StreamingTrack>) : StreamingRepository {
        val queries = mutableListOf<String>()
        val musicQueries = mutableListOf<String>()
        var radioResponse: suspend (String) -> List<StreamingTrack> = { emptyList() }
        val invalidated = mutableListOf<String>()
        val albumQueries = mutableListOf<String>()
        override suspend fun search(query: String): List<StreamingTrack> {
            queries += query
            return response(query)
        }
        override suspend fun searchMusicPage(query: String, continuation: String?): StreamingSearchResultsPage {
            musicQueries += query
            return StreamingSearchResultsPage(search(query))
        }
        override suspend fun relatedTracksPage(seedId: String, continuation: String?) =
            StreamingSearchResultsPage(radioResponse(seedId))
        override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio = error("Not used by search")
        override fun invalidate(videoId: String) = Unit
        override fun invalidateSearch(query: String) { invalidated += query }
        override suspend fun searchAlbums(query: String): List<StreamingAlbum> {
            albumQueries += query
            return emptyList()
        }
    }

    private class PagedRepository(
        private val onInvalidate: (String) -> Unit = {},
        private val response: suspend (String, String?) -> StreamingSearchResultsPage
    ) : StreamingRepository {
        override suspend fun search(query: String) = response(query, null).tracks
        override suspend fun searchPage(query: String, continuation: String?) = response(query, continuation)
        override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio = error("Not used by search")
        override fun invalidate(videoId: String) = Unit
        override fun invalidateSearch(query: String) = onInvalidate(query)
    }
}
