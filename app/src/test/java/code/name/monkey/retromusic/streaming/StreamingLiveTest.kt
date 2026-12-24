package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Run scripts/test-streaming-live.py; ordinary Gradle unit tests stay offline. */
class StreamingLiveTest {
    @Test fun jumpstyleExtendedLookupFindsTheRequestedUploadAndRanksItBeforeTheOriginal() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val query = "bang bang bang jumpstyle extended"
        val started = System.nanoTime()
        val tracks = NewPipeStreamingRepository().search(query)
        val matching = tracks.filter { StreamingSearchQuery.matches(query, it) ||
            StreamingSearchQuery.versionMatch(query, it) }
        assertTrue("Requested jumpstyle extended upload missing", matching.isNotEmpty())
        assertTrue("Requested edit should precede original Bang Bang Bang recordings",
            tracks.first() in matching)
        val first = matching.first()
        println("Jumpstyle extended: ${matching.size} matching uploads; first: ${first.title} " +
            "by ${first.artist}; videoId=${first.id}; ${StreamingUrls.watchUrl(first.id)}; " +
            "${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)} ms")
    }

    @Test fun spacedFatRatLookupFindsTheRequestedIndependentMetalVersion() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val query = "the fat rat windfall metal"
        val repository = NewPipeStreamingRepository()
        val started = System.nanoTime()
        val tracks = repository.search(query)
        val matching = tracks.filter { StreamingSearchQuery.matches(query, it) }
        assertTrue("Requested Windfall metal version missing", matching.isNotEmpty())
        assertTrue("Requested version should precede original Windfall uploads",
            StreamingSearchQuery.matches(query, tracks.first()))
        // Explicit searches also retain ordinary YouTube uploads; only radio filters
        // non-musical candidates. Relevance must rank the requested recording first.
        println("Windfall metal: ${matching.size} matching releases; first: ${tracks.first().title} " +
            "by ${tracks.first().artist}; ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)} ms")
    }

    @Test fun nativeMusicRadioContinuesWithDiverseSongsRatherThanWindfallVariants() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val repository = NewPipeStreamingRepository()
        val seed = repository.search("TheFatRat Windfall").first { StreamingSearchQuery.matches("TheFatRat Windfall", it) }
        val page = repository.relatedTracksPage(seed.id)
        assertTrue("Music radio has no fresh music", page.tracks.size >= 6)
        assertTrue("Music radio lacks artist diversity", page.tracks.map(StreamingMusicDiscovery::artistIdentity).distinct().size >= 3)
        val fresh = StreamingAutoplayPlanner.freshCandidates(page.tracks, setOf(seed.id), emptySet(), 24,
            queuedTracks = listOf(seed), seed = seed)
        assertTrue("Radio repeats only different Windfall uploads", fresh.size >= 6)
        assertTrue(fresh.none { StreamingMusicDiscovery.recordingFamily(it) == StreamingMusicDiscovery.recordingFamily(seed) })
        val cursor = page.nextPageToken
        assertNotNull("Native Music radio lacks continuation", cursor)
        val next = repository.relatedTracksPage(seed.id, cursor)
        assertTrue("Music continuation returned no additional recordings", next.tracks.any { nextTrack ->
            nextTrack.id !in page.tracks.map { it.id }
        })
        println("Native Windfall radio: ${page.tracks.size} Music entries, ${fresh.size} diverse fresh recordings; " +
            "${page.tracks.map(StreamingMusicDiscovery::artistIdentity).distinct().size} artists; " +
            "${next.tracks.size} continuation entries")
    }

    @Test fun nativeMusicAlbumsContainIndividualOrderedTracks() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val repository = NewPipeStreamingRepository()
        val albums = repository.searchAlbums("Luis Miguel Romance")
        assertTrue("Native Music album catalogue returned no albums", albums.isNotEmpty())
        val album = albums.first()
        assertTrue("Album has no title or artist", album.title.isNotBlank() && album.artist.isNotBlank())
        val result = repository.albumTracks(album)
        assertFalse("An ordinary album must fit the collection limit", result.truncated)
        assertTrue("Album returned no individual songs", result.tracks.size > 1)
        assertTrue(result.tracks.all { StreamingUrls.isVideoId(it.id) && it.title.isNotBlank() })
        println("Native album: ${album.title} by ${album.artist}; ${result.tracks.size} ordered tracks; " +
            "first track: ${result.tracks.first().title}")
    }

    @Test fun musicSourceProvidesPlayableVideoAndActualDownloadRenditions() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val repository = NewPipeStreamingRepository()
        val tracks = repository.search("Rick Astley Never Gonna Give You Up official video")
        assertTrue("Video catalogue returned no results", tracks.isNotEmpty())
        val id = tracks.first().id
        val video = repository.resolveVideoBlocking(id, StreamingQuality.HIGH)
        assertTrue(StreamingUrls.isAudioUrl(video.videoUrl))
        assertTrue(video.height in 1..720)
        val formats = repository.downloadFormats(id)
        assertTrue("No original audio rendition", formats.any { !it.hasVideo && it.hasAudio })
        assertTrue("No downloadable music video", formats.any { it.hasVideo && it.hasAudio })
        val related = repository.relatedTracksPage(id)
        assertTrue("No recommendations for continuous playback", related.tracks.isNotEmpty())
        assertTrue(related.tracks.none { it.id == id })
        val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS).build()
        val request = okhttp3.Request.Builder().url(video.videoUrl)
            .header("Range", "bytes=0-1023").header("User-Agent", NewPipeDownloader.USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            assertTrue("Resolved video HTTP status: ${response.code}", response.isSuccessful)
            assertEquals(1024, response.body?.source()?.readByteArray(1024)?.size)
        }
        println("Video source: ${video.height}p; original audio qualities: " +
            formats.filter { !it.hasVideo }.map { it.bitrateKbps }.distinct().sorted() +
            "; downloadable videos: ${formats.count { it.hasVideo }}; related songs: ${related.tracks.size}")
    }

    @Test fun musicSearchContinuesWithoutRepeatingTheFirstPage() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val repository = NewPipeStreamingRepository()
        val first = repository.searchPage("Taylor Swift")
        assertTrue(first.tracks.isNotEmpty())
        val cursor = first.nextPageToken
        assertNotNull("A large music catalogue should provide more results", cursor)
        val second = repository.searchPage("Taylor Swift", cursor)
        assertTrue("Continuation returned no songs", second.tracks.isNotEmpty())
        val initialIds = first.tracks.map { it.id }.toSet()
        assertTrue("Continuation repeated the initial catalogue page", second.tracks.any { it.id !in initialIds })
        println("Catalogue pagination: ${first.tracks.size} initial, ${second.tracks.size} continuation results")
    }

    @Test fun musicSearchFindsSongsAcrossMusicAndVideoCatalogues() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val repository = NewPipeStreamingRepository()
        for (query in listOf(
            "The National Exile Vilify",
            "Imagine Dragons Eyes Closed",
            "Luis Miguel La Incondicional"
        )) {
            val started = System.nanoTime()
            val tracks = repository.search(query)
            println("Catalogue query '$query': ${tracks.size} results in " +
                "${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)} ms")
            assertTrue("No catalogue results for $query", tracks.isNotEmpty())
            assertTrue("Requested song missing from catalogue for $query",
                tracks.any { StreamingSearchQuery.matches(query, it) })
            assertTrue("Invalid catalogue metadata for $query", tracks.all {
                StreamingUrls.isVideoId(it.id) && it.title.isNotBlank() && it.durationMs >= 0 &&
                    (it.thumbnailUrl == null || StreamingUrls.isHttps(it.thumbnailUrl))
            })
            assertEquals("Duplicate video identifiers for $query", tracks.size, tracks.map { it.id }.distinct().size)
        }
    }

    @Test fun musicSearchResolvesPlayableAudioBytes() = runBlocking {
        assumeTrue(System.getenv("RETRO_STREAMING_LIVE_TEST") == "true")
        val repository = NewPipeStreamingRepository()
        val tracks = repository.search("Rick Astley Never Gonna Give You Up")
        assertTrue("YouTube Music search returned no songs", tracks.isNotEmpty())
        val resolutionStarted = System.nanoTime()
        val audio = repository.resolveAudioBlocking(tracks.first().id)
        println("Audio resolution completed in " +
            "${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - resolutionStarted)} ms")
        assertTrue(StreamingUrls.isAudioUrl(audio.url))
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
        val request = okhttp3.Request.Builder().url(audio.url)
            .header("Range", "bytes=0-1023")
            .header("User-Agent", NewPipeDownloader.USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            assertTrue("Resolved audio HTTP status: ${response.code}", response.isSuccessful)
            val bytes = response.body?.source()?.readByteArray(1024)
            assertNotNull(bytes)
            assertEquals(1024, bytes!!.size)
            assertFalse(String(bytes, Charsets.UTF_8).trimStart().startsWith("<"))
        }
    }
}
