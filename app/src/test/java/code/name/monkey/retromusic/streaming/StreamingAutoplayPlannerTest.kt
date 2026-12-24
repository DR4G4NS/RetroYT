package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.util.Random
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

class StreamingAutoplayPlannerTest {
    @Test fun providerRadioKeepsItsSequenceWithoutFallingBackToArtistSearch() = runBlocking {
        val ranked = listOf(track(5), track(10), track(2))
        val result = StreamingAutoplayPlanner.discoverCandidates(ranked, track(0),
            setOf(track(0).id), emptySet(), 10, preserveProviderOrder = true) { _, _ ->
            error("A usable provider radio must not be replaced by an artist search")
        }
        assertEquals(ranked, result)
    }

    @Test fun accountRankingPreservesTransitionsAcrossConsecutiveSongsByOneArtist() {
        val seed = track(0)
        val first = track(5)
        val second = track(10)
        val third = track(2)
        val result = StreamingAutoplayPlanner.freshCandidates(
            listOf(seed, first, first, second, third, track(3)), setOf(seed.id), setOf(track(3).id), 10,
            seed = seed, preserveProviderOrder = true)
        assertEquals(listOf(first, second, third), result)
    }

    private fun track(index: Int) = StreamingTrack(
        index.toString().padStart(11, '0'), "Song $index", "Artist ${index % 5}", 100_000, null)

    @Test fun consumedSongsStayExcludedAfterTheyLeaveTheBoundedQueue() {
        val candidates = List(30) { track(it) } + track(20) + StreamingTrack("invalid", "", "", 0, null)
        val result = StreamingAutoplayPlanner.freshCandidates(candidates,
            queuedIds = setOf(track(10).id), recentIds = (0 until 10).map { track(it).id }.toSet(), maximum = 50)
        assertEquals((11 until 30).map { track(it).id }, result.map { it.id })
    }

    @Test fun severalRecommendationBatchesGrowTheRadioInsteadOfReplayingItsFirstBatch() {
        val recent = linkedSetOf<String>()
        val queued = mutableListOf(track(0))
        repeat(8) { batch ->
            // The provider keeps returning old recommendations alongside new material.
            val recommendations = List(12) { track(it) } + List(12) { track(batch * 12 + it + 12) }
            val next = StreamingAutoplayPlanner.freshCandidates(recommendations,
                queued.map { it.id }.toSet(), recent, 12)
            assertTrue(next.isNotEmpty())
            assertTrue(next.none { it.id in recent || it.id in queued.map { old -> old.id } })
            queued.addAll(next)
            recent.addAll(queued.take(12).map { it.id })
            while (queued.size > 12) queued.removeAt(0)
        }
        assertEquals(12, queued.size)
        assertTrue(recent.size > queued.size)
    }

    @Test fun nextSeedRotatesAcrossUnvisitedRecommendations() {
        val visited = mutableSetOf<String>()
        val tracks = List(10) { track(it) }
        val random = Random(33)
        repeat(tracks.size) {
            val next = StreamingAutoplayPlanner.nextSeed(tracks + tracks, visited, random)
            assertNotNull(next)
            assertTrue(visited.add(next!!.id))
        }
        assertNull(StreamingAutoplayPlanner.nextSeed(tracks, visited, random))
    }

    @Test fun saturatedGraphDoesNotRecycleRecentSongsToFillAQueue() {
        val tracks = List(8) { track(it) }
        assertTrue(StreamingAutoplayPlanner.freshCandidates(tracks, emptySet(),
            tracks.map { it.id }.toSet(), 30).isEmpty())
        assertTrue(StreamingAutoplayPlanner.freshCandidates(tracks, emptySet(), emptySet(), 0).isEmpty())
    }

    @Test fun nonemptyButSaturatedRecommendationsDiscoverFreshSongsThroughSearch() = runBlocking {
        val known = List(8) { track(it) }
        val queries = mutableListOf<String>()
        val result = StreamingAutoplayPlanner.discoverCandidates(known, track(1),
            setOf(track(0).id), known.drop(1).map { it.id }.toSet(), 30) { query, _ ->
            queries.add(query)
            StreamingSearchResultsPage(known + track(20))
        }
        assertEquals(listOf(track(20)), result)
        assertEquals(listOf("Artist 1 music"), queries)
    }

    @Test fun saturatedSearchFirstPageContinuesBeforeGivingUp() = runBlocking {
        val cursors = mutableListOf<String?>()
        val result = StreamingAutoplayPlanner.discoverCandidates(listOf(track(1)), track(1),
            setOf(track(1).id), emptySet(), 30) { _, cursor ->
            cursors.add(cursor)
            if (cursor == null) StreamingSearchResultsPage(listOf(track(1)), "next")
            else StreamingSearchResultsPage(listOf(track(2)))
        }
        assertEquals(listOf(track(2)), result)
        assertEquals(listOf(null, "next"), cursors)
    }

    @Test fun exhaustedArtistSearchBroadensMusicWithoutSearchingTheSameSongTitle() = runBlocking {
        val queries = mutableListOf<String>()
        val result = StreamingAutoplayPlanner.discoverCandidates(listOf(track(1)), track(1),
            emptySet(), setOf(track(1).id), 30) { query, _ ->
            queries.add(query)
            StreamingSearchResultsPage(if (query == "Artist 1 similar music") listOf(track(1), track(2)) else listOf(track(1)))
        }
        assertEquals(listOf(track(2)), result)
        assertEquals(listOf("Artist 1 music", "Artist 1 similar music"), queries)
    }

    @Test fun freshRelatedSongsDoNotTriggerOptionalSearch() = runBlocking {
        val result = StreamingAutoplayPlanner.discoverCandidates(listOf(track(2)), track(1),
            setOf(track(1).id), emptySet(), 30) { _, _ -> error("Unexpected discovery search") }
        assertEquals(listOf(track(2)), result)
    }

    @Test fun saturatedSearchRemainsBoundedAndNeverFillsWithRecentSongs() = runBlocking {
        var requests = 0
        val result = StreamingAutoplayPlanner.discoverCandidates(listOf(track(1)), track(1),
            emptySet(), setOf(track(1).id), 30) { _, _ ->
            requests++
            StreamingSearchResultsPage(listOf(track(1)), "page-$requests")
        }
        assertTrue(result.isEmpty())
        assertEquals(4, requests)
    }

    @Test fun failedArtistRequestStillTriesSimilarMusic() = runBlocking {
        val queries = mutableListOf<String>()
        val result = StreamingAutoplayPlanner.discoverCandidates(emptyList(), track(1),
            setOf(track(1).id), emptySet(), 30) { query, _ ->
            queries.add(query)
            if (query == "Artist 1 music") throw IOException("Catalogue unavailable")
            StreamingSearchResultsPage(listOf(track(2)))
        }
        assertEquals(listOf("Artist 1 music", "Artist 1 similar music"), queries)
        assertEquals(listOf(track(2)), result)
    }

    @Test fun failedContinuationStillTriesTheNextQuery() = runBlocking {
        val result = StreamingAutoplayPlanner.discoverCandidates(emptyList(), track(1),
            setOf(track(1).id), emptySet(), 30) { query, cursor ->
            if (cursor != null) throw StreamingSearchPageExpiredException()
            if (query == "Artist 1 music") StreamingSearchResultsPage(listOf(track(1)), "expired")
            else StreamingSearchResultsPage(listOf(track(2)))
        }
        assertEquals(listOf(track(2)), result)
    }

    @Test fun cancelledDiscoveryNeverStartsAnotherQuery() = runBlocking {
        var requests = 0
        try {
            StreamingAutoplayPlanner.discoverCandidates(emptyList(), track(1),
                setOf(track(1).id), emptySet(), 30) { _, _ ->
                requests++
                throw CancellationException("Radio replaced")
            }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertEquals(1, requests)
        }
    }

    @Test fun radioExcludesOtherWindfallUploadsAndNonMusicWhileKeepingNewMusic() = runBlocking {
        val seed = track(1).copy(title = "TheFatRat - Windfall (Metal Cover)", artist = "Cover artist")
        val versions = listOf(
            track(2).copy(title = "Windfall", artist = "TheFatRat"),
            track(3).copy(title = "TheFatRat - Windfall (Lyrics)", artist = "Lyrics channel"),
            track(4).copy(title = "Windfall - Metal Cover by another artist", artist = "Another cover artist"),
            track(5).copy(title = "TheFatRat Monody Fortnite Montage", artist = "Gamer")
        )
        val songs = listOf(track(6).copy(title = "TheFatRat - Monody (Official Video)", artist = "TheFatRat"),
            track(7).copy(title = "Alan Walker - Faded (Metal Cover)", artist = "Cover artist"))
        val result = StreamingAutoplayPlanner.discoverCandidates(versions + songs, seed,
            setOf(seed.id), emptySet(), 20, queuedTracks = listOf(seed)) { _, _ -> error("Unexpected fallback") }
        assertEquals(songs, result)
    }

    @Test fun differentChannelsUploadingTheSameRecordingDoNotFillOneRadioBatch() {
        val songs = listOf(track(1).copy(title = "Windfall", artist = "TheFatRat"),
            track(2).copy(title = "TheFatRat - Windfall (Official Video)", artist = "TheFatRatVEVO"),
            track(3).copy(title = "TheFatRat - Monody (Lyrics)", artist = "Lyrics channel"),
            track(4).copy(title = "Monody", artist = "TheFatRat"))
        val result = StreamingAutoplayPlanner.freshCandidates(songs, emptySet(), emptySet(), 20)
        assertEquals(listOf(songs[0], songs[2]), result)
    }

    @Test fun artistInterleavingMakesUnshuffledMusicRadioDiverse() {
        val songs = (0 until 5).map { track(it).copy(artist = "Artist A") } +
            (5 until 8).map { track(it).copy(artist = "Artist B") } + track(8).copy(artist = "Artist C")
        val result = StreamingAutoplayPlanner.freshCandidates(songs, emptySet(), emptySet(), 6)
        assertEquals(listOf("Artist A", "Artist B", "Artist C", "Artist A", "Artist B", "Artist A"), result.map { it.artist })
    }

    @Test fun genericSongTitlesKeepSeparateArtistRecordings() {
        val songs = listOf(track(1).copy(title = "Home", artist = "Artist A"),
            track(2).copy(title = "Home", artist = "Artist B"))
        assertEquals(songs, StreamingAutoplayPlanner.freshCandidates(songs, emptySet(), emptySet(), 20))
    }

    @Test fun unrelatedYoutubeUploadsCannotBecomeRadioSeeds() {
        val candidates = listOf(track(1).copy(title = "Fortnite montage"),
            track(2).copy(title = "Reaction to Windfall"), track(3).copy(title = "Windfall guitar cover"))
        assertEquals(candidates.last(), StreamingAutoplayPlanner.nextSeed(candidates, emptySet(), Random(1)))
    }

    @Test fun autoplayCursorRoundTripsWithoutCredentialsOrSignedUrls() {
        val feed = StreamingQueueFeed.autoplay(track(1).id)!!
        val snapshot = StreamingLibrarySnapshot(playback = StreamingPlaybackSnapshot(
            tracks = listOf(track(1)), queueFeed = feed))
        assertEquals(feed, StreamingLibraryCodec.decode(StreamingLibraryCodec.encode(snapshot))!!.playback.queueFeed)
        assertNull(feed.copy(playlistId = "https://example.com/signed").validated())
        assertNull(feed.copy(accountKey = "a".repeat(64)).validated())
        assertNull(feed.copy(nextOffset = 10).validated())
    }

    @Test fun aNewRadioPagePrefersARelatedArtistBeforeRepeatingItsSeedArtist() {
        val seed = track(0).copy(artist = "Imagine Dragons", title = "Believer")
        val sameArtist = track(1).copy(artist = "Imagine Dragons - Topic", title = "Thunder")
        val related = track(2).copy(artist = "OneRepublic", title = "Counting Stars")
        val result = StreamingAutoplayPlanner.freshCandidates(listOf(sameArtist, related),
            setOf(seed.id), emptySet(), 10, queuedTracks = listOf(seed), seed = seed)
        assertEquals(listOf(related, sameArtist), result)
    }

    @Test fun stalledArtistFallbackAdvancesWithoutWaitingForTheRepositoryDeadline() = runTest {
        val queries = mutableListOf<String>()
        val result = StreamingAutoplayPlanner.discoverCandidates(emptyList(), track(1),
            setOf(track(1).id), emptySet(), 10) { query, _ ->
            queries += query
            if (query == "Artist 1 music") delay(60_000)
            StreamingSearchResultsPage(listOf(track(2)))
        }
        assertEquals(listOf(track(2)), result)
        assertEquals(listOf("Artist 1 music", "Artist 1 similar music"), queries)
        assertTrue(testScheduler.currentTime < 10_000)
    }
}
