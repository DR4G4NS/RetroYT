package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ParsingException

class StreamingSearchPaginationTest {
    private val song = StreamingTrack("abcdefghijk", "Song", "Artist", 120_000, null)

    @Test fun explicitVideoCacheAndPaginationDoNotReuseSongCatalogueResults() = runBlocking {
        val video = song.copy(id = "00000000002", title = "Music video")
        val requests = mutableListOf<String>()
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = listOf(song)
            override fun searchPage(query: String, continuation: String?) = StreamingSearchResultsPage(listOf(song), "songs")
            override fun searchVideoPage(query: String, continuation: String?): StreamingSearchResultsPage {
                requests += "video:$continuation"
                return StreamingSearchResultsPage(listOf(video), if (continuation == null) "videos" else null)
            }
            override fun resolve(videoId: String): ResolvedStreamingAudio = error("Unused")
        }
        val repository = NewPipeStreamingRepository(extractor, now = { 100 })
        assertEquals(listOf(song), repository.searchPage("Artist").tracks)
        assertEquals(listOf(video), repository.searchVideoPage("Artist").tracks)
        assertEquals(listOf(video), repository.searchVideoPage("Artist").tracks)
        assertEquals(listOf(song), repository.searchPage("Artist").tracks)
        repository.searchVideoPage("Artist", "videos")
        assertEquals(listOf("video:null", "video:videos"), requests)
    }

    @Test fun matchingSongKeepsBothCataloguesAvailableForPagination() {
        val result = StreamingCatalogueSearch { _, filter ->
            StreamingSearchPage(listOf(song), nextPageToken =
                if (filter == StreamingSearchFilter.SONGS) "songs-next" else "videos-next")
        }.searchPage("Song Artist")
        assertEquals(listOf(song), result.tracks)
        assertEquals("songs-next", result.nextPageToken)
        assertEquals(listOf("songs-next", "videos-next"), result.continuations)
    }

    @Test fun videoOnlyMatchContinuesTheMatchingCatalogue() {
        val video = song.copy(id = "00000000001", title = "Song live")
        val result = StreamingCatalogueSearch { _, filter ->
            if (filter == StreamingSearchFilter.SONGS)
                StreamingSearchPage(listOf(song), nextPageToken = "songs-next")
            else StreamingSearchPage(listOf(video), nextPageToken = "videos-next")
        }.searchPage("Song live Artist")
        assertEquals(video, result.tracks.first())
        assertEquals("videos-next", result.nextPageToken)
        assertEquals(listOf("videos-next", "songs-next"), result.continuations)
    }

    @Test fun musicParserFailureRetainsTheVideoContinuation() {
        val result = StreamingCatalogueSearch { _, filter ->
            if (filter == StreamingSearchFilter.SONGS) throw ParsingException("Music layout changed")
            StreamingSearchPage(listOf(song), nextPageToken = "videos-next")
        }.searchPage("Song Artist")
        assertEquals(listOf(song), result.tracks)
        assertEquals(listOf("videos-next"), result.continuations)
    }

    @Test fun handlesCannotBeReusedForAnotherQueryAndExpireWithoutExtendingTheirLifetime() {
        var time = 10L
        val store = StreamingSearchContinuationStore<String>(ttlMs = 100, now = { time })
        val handle = store.put("Artist", "provider-page")
        assertNull(store.get(handle, "Other artist"))
        assertEquals("provider-page", store.get(handle, "Artist"))
        time = 110L
        assertNull(store.get(handle, "Artist"))
    }

    @Test fun combiningProviderPagesDoesNotDiscardRowsBeforeTheirContinuation() {
        val songs = (0 until 40).map { song.copy(id = "%011d".format(it)) }
        val videos = (40 until 80).map { song.copy(id = "%011d".format(it)) }
        val result = StreamingCatalogueSearch { _, filter ->
            if (filter == StreamingSearchFilter.SONGS)
                StreamingSearchPage(songs, nextPageToken = "songs-next")
            else StreamingSearchPage(videos, nextPageToken = "videos-next")
        }.searchPage("Unmatched title")
        assertEquals(songs + videos, result.tracks)
        assertEquals(listOf("songs-next", "videos-next"), result.continuations)
    }

    @Test fun recentHandlesRemainAvailableWithinTheBoundedStore() {
        val store = StreamingSearchContinuationStore<Int>(capacity = 2)
        val first = store.put("query", 1)
        val second = store.put("query", 2)
        assertEquals(1, store.get(first, "query"))
        val third = store.put("query", 3)
        assertNull(store.get(second, "query"))
        assertEquals(1, store.get(first, "query"))
        assertEquals(3, store.get(third, "query"))
        store.clear()
        assertNull(store.get(third, "query"))
    }

    @Test fun cachedInitialResultsNeverReplaceTheRequestedContinuation() = runBlocking {
        val requests = mutableListOf<String?>()
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = listOf(song)
            override fun searchPage(query: String, continuation: String?): StreamingSearchResultsPage {
                requests += continuation
                return if (continuation == null) StreamingSearchResultsPage(listOf(song), "next")
                    else StreamingSearchResultsPage(listOf(song.copy(id = "00000000002")))
            }
            override fun resolve(videoId: String) = throw AssertionError("Search should not load audio")
        }
        val repository = NewPipeStreamingRepository(extractor, now = { 100L })
        assertEquals("next", repository.searchPage("Artist").nextPageToken)
        assertEquals(listOf(song), repository.search("Artist"))
        assertEquals("00000000002", repository.searchPage("Artist", "next").tracks.single().id)
        assertEquals(listOf(null, "next"), requests)
    }

    @Test fun ordinarySearchCacheCannotSupplyVlogsToTheStrictMusicRadio() = runBlocking {
        val vlog = song.copy(title = "I bought a new car", artist = "TheFatRat")
        val cover = song.copy(id = "00000000002", title = "Windfall Metal Cover", artist = "Independent musician")
        val calls = mutableListOf<String>()
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = listOf(vlog)
            override fun searchPage(query: String, continuation: String?): StreamingSearchResultsPage {
                calls += "browse:$continuation"
                return StreamingSearchResultsPage(listOf(vlog), "ordinary-next")
            }
            override fun searchMusicPage(query: String, continuation: String?): StreamingSearchResultsPage {
                calls += "music:$continuation"
                return StreamingSearchResultsPage(listOf(cover), "music-next")
            }
            override fun resolve(videoId: String) = throw AssertionError("Radio must not resolve audio")
        }
        val repository = NewPipeStreamingRepository(extractor, now = { 100L })
        assertEquals(listOf(vlog), repository.searchPage("TheFatRat music").tracks)
        assertEquals(listOf(cover), repository.searchMusicPage("TheFatRat music").tracks)
        assertEquals(listOf(vlog), repository.searchPage("TheFatRat music").tracks)
        assertEquals(listOf(cover), repository.searchMusicPage("TheFatRat music").tracks)
        assertEquals(listOf("browse:null", "music:null"), calls)
        repository.searchMusicPage("TheFatRat music", "music-next")
        assertEquals("music:music-next", calls.last())
        repository.invalidateSearch("TheFatRat music")
        repository.searchMusicPage("TheFatRat music")
        repository.searchPage("TheFatRat music")
        assertEquals(5, calls.size)
    }

    @Test fun anExtractorWithoutAMusicCatalogueFailsClosedForRadio() = runBlocking {
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = listOf(song.copy(title = "I bought a new car"))
            override fun resolve(videoId: String) = throw AssertionError("Unexpected audio request")
        }
        assertTrue(NewPipeStreamingRepository(extractor, now = { 100L })
            .searchMusicPage("Artist music").tracks.isEmpty())
    }
}
