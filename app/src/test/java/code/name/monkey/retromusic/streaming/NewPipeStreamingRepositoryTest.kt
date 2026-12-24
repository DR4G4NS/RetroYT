package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class NewPipeStreamingRepositoryTest {
    private val id = "dQw4w9WgXcQ"
    private val audio = ResolvedStreamingAudio(
        "https://rr1.googlevideo.com/videoplayback?expire=2000", "audio/mp4"
    )

    @Test fun coldVideoSharesOnePageWhicheverBranchArrivesFirst() {
        for (videoFirst in listOf(false, true)) {
            val calls = AtomicInteger()
            val video = ResolvedStreamingVideo(audio.url, "video/mp4")
            val extractor = object : StreamingExtractor {
                override fun search(query: String) = emptyList<StreamingTrack>()
                override fun resolve(videoId: String): ResolvedStreamingAudio = error("Unexpected audio-only fetch")
                override fun resolvePair(videoId: String, quality: StreamingQuality): Pair<ResolvedStreamingAudio, ResolvedStreamingVideo?> {
                    calls.incrementAndGet()
                    return audio to video
                }
            }
            val repo = NewPipeStreamingRepository(extractor) { 1_000_000L }
            if (videoFirst) assertEquals(video, repo.resolveVideoBlocking(id, StreamingQuality.HIGH))
            assertEquals(audio, repo.resolvePlaybackAudio(id, StreamingQuality.HIGH, true))
            assertEquals(video, repo.resolveVideoBlocking(id, StreamingQuality.HIGH))
            assertEquals(1, calls.get())
        }
    }

    @Test fun signedAudioIsCachedUntilExpiryAndInvalidatedForRetry() {
        var now = 1_000_000L
        val extractor = FakeExtractor(audio)
        val repository = NewPipeStreamingRepository(extractor) { now }
        assertEquals(audio, repository.resolveAudioBlocking(id))
        assertEquals(audio, repository.resolveAudioBlocking(id))
        assertEquals(1, extractor.resolutions)
        now += 10 * 60_000L
        repository.resolveAudioBlocking(id)
        assertEquals(2, extractor.resolutions)
        repository.invalidate(id)
        repository.resolveAudioBlocking(id)
        assertEquals(3, extractor.resolutions)
    }

    @Test fun warmAudioAndCatalogueCachesDoNotWaitForAnUnrelatedBlockedExtraction() = runBlocking {
        val now = AtomicLong(1_000_000L)
        val resolutions = AtomicInteger()
        val warmSearches = AtomicInteger()
        val searchStarted = CountDownLatch(1)
        val releaseSearch = CountDownLatch(1)
        val tracks = listOf(StreamingTrack(id, "Cached song", "Artist", 100_000L, null))
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> {
                if (query == "blocked") {
                    searchStarted.countDown()
                    check(releaseSearch.await(20, TimeUnit.SECONDS))
                } else warmSearches.incrementAndGet()
                return tracks
            }
            override fun resolve(videoId: String): ResolvedStreamingAudio {
                resolutions.incrementAndGet()
                return audio
            }
        }
        val repository = NewPipeStreamingRepository(extractor, now = now::get)
        repository.resolveAudioBlocking(id)
        repository.search("warm")
        val blocked = launch(Dispatchers.IO) { repository.search("blocked") }
        val readers = Executors.newFixedThreadPool(2)
        try {
            assertTrue("Slow search must hold the extraction lock", searchStarted.await(5, TimeUnit.SECONDS))
            val seek = readers.submit<ResolvedStreamingAudio> { repository.resolveAudioBlocking(id) }
            val catalogue = readers.submit<List<StreamingTrack>> { runBlocking { repository.search("warm") } }
            assertEquals(audio, seek.get(3, TimeUnit.SECONDS))
            assertEquals(tracks, catalogue.get(3, TimeUnit.SECONDS))
            assertEquals(1, resolutions.get())
            assertEquals(1, warmSearches.get())
        } finally {
            releaseSearch.countDown()
            blocked.cancelAndJoin()
            readers.shutdownNow()
        }
        // The fast path still obeys expiry; it is not an unconditional return of stale entries.
        now.addAndGet(10 * 60_000L)
        repository.resolveAudioBlocking(id)
        repository.search("warm")
        assertEquals(2, resolutions.get())
        assertEquals(2, warmSearches.get())
    }

    @Test fun uncachedAudioDoesNotWaitForAnUnrelatedSlowSearch() = runBlocking {
        val searchStarted = CountDownLatch(1)
        val releaseSearch = CountDownLatch(1)
        val resolutions = AtomicInteger()
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> {
                searchStarted.countDown()
                check(releaseSearch.await(20, TimeUnit.SECONDS))
                return emptyList()
            }
            override fun resolve(videoId: String): ResolvedStreamingAudio {
                resolutions.incrementAndGet()
                return audio
            }
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val search = launch(Dispatchers.IO) { repository.search("unrelated slow query") }
        val loader = Executors.newSingleThreadExecutor()
        try {
            assertTrue(searchStarted.await(5, TimeUnit.SECONDS))
            val firstPlay = loader.submit<ResolvedStreamingAudio> { repository.resolveAudioBlocking(id) }
            assertEquals(audio, firstPlay.get(3, TimeUnit.SECONDS))
            assertEquals(1, resolutions.get())
        } finally {
            releaseSearch.countDown()
            search.cancelAndJoin()
            loader.shutdownNow()
        }
    }

    @Test fun radioRecommendationsDoNotWaitForCatalogueBrowsing() = runBlocking {
        val searchStarted = CountDownLatch(1)
        val releaseSearch = CountDownLatch(1)
        val related = StreamingTrack("00000000001", "Live performance", "Independent artist", 0L, null)
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> {
                searchStarted.countDown()
                check(releaseSearch.await(20, TimeUnit.SECONDS))
                return emptyList()
            }
            override fun relatedTracksPage(seedId: String, continuation: String?) =
                StreamingSearchResultsPage(listOf(related, related.copy(id = seedId), related))
            override fun resolve(videoId: String) = audio
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val search = launch(Dispatchers.IO) { repository.search("unrelated slow query") }
        val loader = Executors.newSingleThreadExecutor()
        try {
            assertTrue(searchStarted.await(5, TimeUnit.SECONDS))
            val radio = loader.submit<StreamingSearchResultsPage> {
                runBlocking { repository.relatedTracksPage(id) }
            }
            // Keep non-catalogue uploads and unknown lengths; only remove the seed and duplicates.
            assertEquals(listOf(related), radio.get(3, TimeUnit.SECONDS).tracks)
        } finally {
            releaseSearch.countDown()
            search.cancelAndJoin()
            loader.shutdownNow()
        }
    }

    @Test fun simultaneousPrewarmAndPlaybackShareOneSuccessfulResolution() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val resolutions = AtomicInteger()
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> = emptyList()
            override fun resolve(videoId: String): ResolvedStreamingAudio {
                resolutions.incrementAndGet()
                started.countDown()
                check(release.await(20, TimeUnit.SECONDS))
                return audio
            }
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val loaders = Executors.newFixedThreadPool(2)
        try {
            val prewarm = loaders.submit<ResolvedStreamingAudio> { repository.resolveAudioBlocking(id) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val playback = loaders.submit<ResolvedStreamingAudio> { repository.resolveAudioBlocking(id) }
            release.countDown()
            assertEquals(audio, prewarm.get(3, TimeUnit.SECONDS))
            assertEquals(audio, playback.get(3, TimeUnit.SECONDS))
            assertEquals(1, resolutions.get())
        } finally {
            release.countDown()
            loaders.shutdownNow()
        }
    }

    @Test fun directLinkLookupAndPlaybackKeepSharedPlayerCachesSerialized() = runBlocking {
        val lookupStarted = CountDownLatch(1)
        val releaseLookup = CountDownLatch(1)
        val playbackRequested = CountDownLatch(1)
        val resolutionStarted = CountDownLatch(1)
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> {
                lookupStarted.countDown()
                check(releaseLookup.await(20, TimeUnit.SECONDS))
                return emptyList()
            }
            override fun resolve(videoId: String): ResolvedStreamingAudio {
                resolutionStarted.countDown()
                return audio
            }
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val lookup = launch(Dispatchers.IO) { repository.search("https://youtu.be/$id") }
        val loader = Executors.newSingleThreadExecutor()
        try {
            assertTrue(lookupStarted.await(5, TimeUnit.SECONDS))
            val playback = loader.submit<ResolvedStreamingAudio> {
                playbackRequested.countDown()
                repository.resolveAudioBlocking(id)
            }
            assertTrue(playbackRequested.await(3, TimeUnit.SECONDS))
            assertFalse(resolutionStarted.await(100, TimeUnit.MILLISECONDS))
            releaseLookup.countDown()
            assertEquals(audio, playback.get(3, TimeUnit.SECONDS))
        } finally {
            releaseLookup.countDown()
            lookup.cancelAndJoin()
            loader.shutdownNow()
        }
    }

    @Test fun cancellingSpeculativeResolutionReleasesPlaybackAndDoesNotCacheFailure() {
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val resolutions = AtomicInteger()
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> = emptyList()
            override fun resolve(videoId: String): ResolvedStreamingAudio {
                if (resolutions.incrementAndGet() == 1) {
                    started.countDown()
                    try {
                        CountDownLatch(1).await(20, TimeUnit.SECONDS)
                    } catch (error: InterruptedException) {
                        interrupted.countDown()
                        throw error
                    }
                }
                return audio
            }
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val loaders = Executors.newFixedThreadPool(2)
        try {
            val prewarm = loaders.submit<ResolvedStreamingAudio> { repository.resolveAudioBlocking(id) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val playback = loaders.submit<ResolvedStreamingAudio> { repository.resolveAudioBlocking(id) }
            prewarm.cancel(true)
            assertTrue(interrupted.await(3, TimeUnit.SECONDS))
            assertEquals(audio, playback.get(3, TimeUnit.SECONDS))
            assertEquals(2, resolutions.get())
            assertEquals(audio, repository.resolveAudioBlocking(id))
            assertEquals(2, resolutions.get())
        } finally {
            loaders.shutdownNow()
        }
    }

    @Test fun serverExpiryRefreshesAMinuteEarly() {
        assertEquals(1_940_000L, NewPipeStreamingRepository.expiry(audio.url, 1_500_000L))
        assertEquals(1_100_000L, NewPipeStreamingRepository.expiry(
            "https://rr1.googlevideo.com/videoplayback", 500_000L
        ))
        assertEquals(1_100_000L, NewPipeStreamingRepository.expiry(
            "https://rr1.googlevideo.com/videoplayback?expire=9223372036854775807", 500_000L
        ))
    }

    @Test fun failedExtractionsAreNotCachedAndRetryCanSucceed() {
        val extractor = FakeExtractor(audio)
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        extractor.failure = IOException("offline")
        assertFailure(StreamingFailure.NETWORK) { repository.resolveAudioBlocking(id) }
        extractor.failure = null
        assertEquals(audio, repository.resolveAudioBlocking(id))
        assertEquals(2, extractor.resolutions)
    }

    @Test fun blockedAndUnavailableFailuresRemainDistinguishable() {
        val extractor = FakeExtractor(audio)
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        extractor.failure = ReCaptchaException("captcha", "https://www.youtube.com")
        assertFailure(StreamingFailure.BLOCKED) { repository.resolveAudioBlocking(id) }
        extractor.failure = ContentNotAvailableException("removed")
        assertFailure(StreamingFailure.UNAVAILABLE) { repository.resolveAudioBlocking(id) }
    }

    @Test fun maliciousIdsAndPlaybackUrlsNeverReachPlayer() {
        val extractor = FakeExtractor(audio.copy(url = "https://localhost/private"))
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        assertFailure(StreamingFailure.UNAVAILABLE) { repository.resolveAudioBlocking("../secret") }
        assertEquals(0, extractor.resolutions)
        assertFailure(StreamingFailure.UNSUPPORTED) { repository.resolveAudioBlocking(id) }
        extractor.audio = audio.copy(mimeType = "video/mp4")
        assertFailure(StreamingFailure.UNSUPPORTED) { repository.resolveAudioBlocking(id) }
    }

    @Test fun searchTrimsBoundsDeduplicatesAndDoesNotFetchBlankQueries() = runBlocking {
        val extractor = FakeExtractor(audio)
        extractor.results = List(60) { StreamingTrack(id, "Song", "Artist", 0, null) }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        assertTrue(repository.search("   ").isEmpty())
        assertNull(extractor.query)
        assertEquals(1, repository.search("   example   ").size)
        assertEquals("example", extractor.query)
        repository.search("q".repeat(201))
        assertEquals(200, extractor.query!!.length)
    }

    @Test fun cancellingSearchInterruptsBlockingWork() = runBlocking {
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> {
                entered.countDown()
                try {
                    CountDownLatch(1).await(10, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    interrupted.countDown()
                    throw e
                }
                return emptyList()
            }
            override fun resolve(videoId: String) = audio
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val job = launch { repository.search("example") }
        while (entered.count > 0) delay(10)
        job.cancelAndJoin()
        assertTrue(interrupted.await(1, TimeUnit.SECONDS))
        assertTrue(job.isCancelled)
    }

    @Test fun repositoryTimeoutBecomesRecoverableNetworkFailure() = runBlocking {
        val extractor = object : StreamingExtractor {
            override fun search(query: String): List<StreamingTrack> {
                Thread.sleep(10_000L)
                return emptyList()
            }
            override fun resolve(videoId: String) = audio
        }
        val repository = NewPipeStreamingRepository(extractor, operationTimeoutMs = 100L) {
            1_000_000L
        }
        try {
            repository.search("example")
            fail("Expected a timeout failure")
        } catch (e: StreamingException) {
            assertEquals(StreamingFailure.NETWORK, e.failure)
        }
        assertFalse("Repository timeout must not cancel its caller", coroutineContext
            [kotlinx.coroutines.Job]!!.isCancelled)
    }

    @Test fun maximumAudioSelectionKeepsOriginalAndDoesNotPreferALowerBitrateContainer() {
        val originalWebm = stream(MediaFormat.WEBMA, 160, AudioTrackType.ORIGINAL)
        val originalM4a = stream(MediaFormat.M4A, 128, AudioTrackType.ORIGINAL)
        val dubbedM4a = stream(MediaFormat.M4A, 256, AudioTrackType.DUBBED)
        val unsupportedDash = AudioStream.Builder().setId("dash")
            .setContent(audio.url, true).setMediaFormat(MediaFormat.M4A)
            .setDeliveryMethod(DeliveryMethod.DASH).build()
        assertSame(originalWebm, selectAudioStream(listOf(
            originalWebm, dubbedM4a, unsupportedDash, originalM4a
        )))
        assertSame(originalWebm, selectAudioStream(listOf(dubbedM4a, originalWebm)))
        assertNull(selectAudioStream(listOf(unsupportedDash)))
    }

    @Test fun qualityTargetsChooseActualAvailableOriginalRenditions() {
        val low = stream(MediaFormat.M4A, 48, AudioTrackType.ORIGINAL)
        val medium = stream(MediaFormat.WEBMA, 128, AudioTrackType.ORIGINAL)
        val high = stream(MediaFormat.WEBMA, 256, AudioTrackType.ORIGINAL)
        val dubbed = stream(MediaFormat.M4A, 64, AudioTrackType.DUBBED)
        val streams = listOf(high, dubbed, low, medium)
        assertSame(high, selectAudioStream(streams, StreamingQuality.MAXIMUM))
        assertSame(medium, selectAudioStream(streams, StreamingQuality.HIGH))
        assertSame(low, selectAudioStream(streams, StreamingQuality.DATA_SAVER))
        assertSame(medium, selectAudioStream(listOf(medium, high), StreamingQuality.DATA_SAVER))
        assertSame(high, selectAudioStream(listOf(high, dubbed), StreamingQuality.DATA_SAVER))
    }

    @Test fun unknownBitrateDoesNotOverrideKnownMaximumOrInventAMeasurement() {
        val unknown = stream(MediaFormat.M4A, -1, AudioTrackType.ORIGINAL)
        val known = stream(MediaFormat.WEBMA, 128, AudioTrackType.ORIGINAL)
        assertSame(known, selectAudioStream(listOf(unknown, known)))
        assertSame(unknown, selectAudioStream(listOf(unknown)))
    }

    @Test fun autoUsesConnectionPolicyOnlyWhenExplicitlySelected() {
        assertEquals(StreamingQuality.MAXIMUM, StreamingQuality.AUTO.effective(false))
        assertEquals(StreamingQuality.HIGH, StreamingQuality.AUTO.effective(true))
        assertEquals(StreamingQuality.MAXIMUM, StreamingQuality.MAXIMUM.effective(true))
        assertEquals(StreamingQuality.DATA_SAVER, StreamingQuality.DATA_SAVER.effective(false))
        assertNull(StreamingQuality.fromName("LOSSLESS"))
    }

    @Test fun cachedResolutionIsSeparatedByQualityAndClearRemovesAllModes() {
        val extractor = FakeExtractor(audio)
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        assertEquals(StreamingQuality.HIGH,
            repository.resolveAudioBlocking(id, StreamingQuality.HIGH).quality)
        assertEquals(StreamingQuality.MAXIMUM,
            repository.resolveAudioBlocking(id, StreamingQuality.MAXIMUM).quality)
        repository.resolveAudioBlocking(id, StreamingQuality.HIGH)
        assertEquals(2, extractor.resolutions)
        repository.invalidate(id)
        repository.resolveAudioBlocking(id, StreamingQuality.HIGH)
        repository.resolveAudioBlocking(id, StreamingQuality.MAXIMUM)
        assertEquals(4, extractor.resolutions)
        repository.clearCache()
        repository.resolveAudioBlocking(id, StreamingQuality.MAXIMUM)
        assertEquals(5, extractor.resolutions)
    }

    @Test fun resolverCacheEvictsLeastRecentlyUsedEntriesAtItsBound() {
        val extractor = FakeExtractor(audio)
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val ids = (0..32).map { it.toString().padStart(11, '0') }
        ids.take(32).forEach(repository::resolveAudioBlocking)
        repository.resolveAudioBlocking(ids[0]) // Retain the item currently being replayed/seeked.
        repository.resolveAudioBlocking(ids[32])
        assertEquals(33, extractor.resolutions)
        repository.resolveAudioBlocking(ids[0])
        assertEquals(33, extractor.resolutions)
        repository.resolveAudioBlocking(ids[1])
        assertEquals(34, extractor.resolutions)
    }

    @Test fun repeatedQueriesAreCachedBrieflyAndExplicitClearRefreshesCatalogue() = runBlocking {
        var now = 1_000_000L
        val extractor = FakeExtractor(audio)
        extractor.results = listOf(StreamingTrack(id, "Song", "Artist", 0, null))
        val repository = NewPipeStreamingRepository(extractor) { now }
        repository.search("  same query  ")
        repository.search("same query")
        assertEquals(1, extractor.searches)
        now += 3 * 60_000L
        repository.search("same query")
        assertEquals(2, extractor.searches)
        repository.clearCache()
        repository.search("same query")
        assertEquals(3, extractor.searches)
    }

    @Test fun pastedWhitespaceUsesTheSameCatalogueCacheKey() = runBlocking {
        val extractor = FakeExtractor(audio)
        extractor.results = listOf(StreamingTrack(id, "Song", "Artist", 0, null))
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        repository.search("  Rick\n  Astley  ")
        repository.search("Rick Astley")
        assertEquals("Rick Astley", extractor.query)
        assertEquals(1, extractor.searches)
    }

    @Test fun emptyCatalogueResponseDoesNotHideARecoveredResultOnRetry() = runBlocking {
        val extractor = FakeExtractor(audio)
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        assertTrue(repository.search("temporarily empty").isEmpty())
        extractor.results = listOf(StreamingTrack(id, "Song", "Artist", 0, null))
        assertEquals(extractor.results, repository.search("temporarily empty"))
        assertEquals(extractor.results, repository.search("temporarily empty"))
        assertEquals(2, extractor.searches)
    }

    @Test fun expiredContinuationRemainsTypedAndRefreshingOneQueryPreservesOtherCaches() = runBlocking {
        val requests = mutableListOf<String>()
        var resolutions = 0
        val extractor = object : StreamingExtractor {
            override fun search(query: String) = searchPage(query).tracks
            override fun searchPage(query: String, continuation: String?): StreamingSearchResultsPage {
                if (continuation != null) throw StreamingSearchPageExpiredException()
                requests += query
                return StreamingSearchResultsPage(listOf(StreamingTrack(id, query, "Artist", 0, null)),
                    "page-${requests.size}")
            }
            override fun resolve(videoId: String): ResolvedStreamingAudio {
                resolutions++
                return audio
            }
        }
        val repository = NewPipeStreamingRepository(extractor) { 1_000_000L }
        val initial = repository.searchPage("song")
        repository.search("unrelated")
        repository.resolveAudioBlocking(id)
        try {
            repository.searchPage("song", initial.nextPageToken)
            fail("Expected the local expired continuation signal")
        } catch (_: StreamingSearchPageExpiredException) {
            // Local expiry must reach the ViewModel instead of becoming a retryable network error.
        }
        assertEquals(initial, repository.searchPage("song"))
        repository.invalidateSearch("  song  ")
        assertNotEquals(initial.nextPageToken, repository.searchPage("song").nextPageToken)
        repository.search("unrelated")
        repository.resolveAudioBlocking(id)
        assertEquals(listOf("song", "unrelated", "song"), requests)
        assertEquals(1, resolutions)
    }

    private fun stream(format: MediaFormat, bitrate: Int, type: AudioTrackType): AudioStream =
        AudioStream.Builder().setId("$format-$bitrate-$type")
            .setContent(audio.url, true).setMediaFormat(format).setAverageBitrate(bitrate)
            .setAudioTrackType(type).build()

    private fun assertFailure(failure: StreamingFailure, block: () -> Unit) {
        try {
            block()
            fail("Expected $failure")
        } catch (e: StreamingException) {
            assertEquals(failure, e.failure)
        }
    }

    private class FakeExtractor(var audio: ResolvedStreamingAudio) : StreamingExtractor {
        var resolutions = 0
        var searches = 0
        var failure: Exception? = null
        var query: String? = null
        var results: List<StreamingTrack> = emptyList()
        override fun search(query: String): List<StreamingTrack> {
            searches++
            this.query = query
            failure?.let { throw it }
            return results
        }
        override fun resolve(videoId: String): ResolvedStreamingAudio {
            resolutions++
            failure?.let { throw it }
            return audio
        }
        override fun resolve(videoId: String, quality: StreamingQuality): ResolvedStreamingAudio =
            resolve(videoId).copy(quality = quality)
    }
}
