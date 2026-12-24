package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException

class StreamingCatalogueSearchTest {
    private val song = StreamingTrack("dQw4w9WgXcQ", "Never Gonna Give You Up", "Rick Astley", 213_000, null)
    private val requests = mutableListOf<Pair<String, StreamingSearchFilter>>()

    @Test fun matchingOfficialSongAlsoIncludesIndependentUploadsWithoutDuplicates() {
        val other = song.copy(id = "00000000000", title = "Together Forever")
        val cover = song.copy(id = "00000000001", title = "Never Gonna Give You Up (cover)")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.SONGS) listOf(other, song) else listOf(cover, song)) }
        assertEquals(listOf(song, cover, other), search.search("Rick Astley Never Gonna Give You Up"))
        assertEquals(listOf(StreamingSearchFilter.SONGS, StreamingSearchFilter.ALL), requests.map { it.second })
    }

    @Test fun missingVideoOnlyVersionIsIncludedAheadOfUnrelatedSongs() {
        val video = song.copy(id = "00000000001", title = "Never Gonna Give You Up Live")
        val search = catalogue { _, filter ->
            StreamingSearchPage(if (filter == StreamingSearchFilter.SONGS) listOf(song) else listOf(video, song))
        }
        assertEquals(listOf(video, song), search.search("Rick Astley Never Gonna Give You Up Live"))
        assertEquals(listOf(StreamingSearchFilter.SONGS, StreamingSearchFilter.ALL), requests.map { it.second })
    }

    @Test fun providerSpellingSuggestionIsRetriedAfterBothOriginalCataloguesAreChecked() {
        val search = catalogue { query, _ ->
            if (query == "Rik Astly") StreamingSearchPage(emptyList(), "Rick Astley")
            else StreamingSearchPage(listOf(song))
        }
        assertEquals(listOf(song), search.search("Rik Astly"))
        assertEquals(listOf("Rik Astly", "Rik Astly", "Rick Astley"), requests.map { it.first })
    }

    @Test fun musicSpellingSuggestionDoesNotReplaceAValidIndependentArtistQuery() {
        val upload = song.copy(artist = "Rik Astly")
        val search = catalogue { query, filter ->
            assertEquals("Rik Astly", query)
            if (filter == StreamingSearchFilter.SONGS) StreamingSearchPage(emptyList(), "Rick Astley")
            else StreamingSearchPage(listOf(upload))
        }
        assertEquals(listOf(upload), search.search("Rik Astly"))
        assertEquals(2, requests.size)
    }

    @Test fun matchingVideoMetadataRanksDuplicateWithoutReplacingOfficialSongMetadata() {
        val other = song.copy(id = "00000000000", title = "Together Forever")
        val search = catalogue { _, filter ->
            if (filter == StreamingSearchFilter.SONGS) StreamingSearchPage(listOf(other, song))
            else StreamingSearchPage(listOf(song.copy(title = "Never Gonna Give You Up Live")))
        }
        assertEquals(listOf(song, other), search.search("Rick Astley Live"))
    }

    @Test fun ordinaryYoutubeCatalogueIsCheckedForUploadsAbsentFromMusic() {
        val search = catalogue { _, filter ->
            StreamingSearchPage(if (filter == StreamingSearchFilter.ALL) listOf(song) else emptyList())
        }
        assertEquals(listOf(song), search.search("independent upload"))
        assertEquals(listOf(StreamingSearchFilter.SONGS, StreamingSearchFilter.ALL,
            StreamingSearchFilter.MUSIC_VIDEOS), requests.map { it.second })
    }

    @Test fun suggestionAndFallbackNeverExceedThreeCatalogueRequests() {
        val search = catalogue { query, _ -> StreamingSearchPage(emptyList(), if (query == "typo") "corrected" else "") }
        assertTrue(search.search("typo").isEmpty())
        assertEquals(3, requests.size)
    }

    @Test fun musicParserFailureUsesOrdinaryYoutubeParser() {
        val search = catalogue { _, filter ->
            if (filter == StreamingSearchFilter.SONGS) throw ParsingException("Music layout changed")
            StreamingSearchPage(listOf(song))
        }
        assertEquals(listOf(song), search.search("Rick Astley"))
        assertEquals(listOf(StreamingSearchFilter.SONGS, StreamingSearchFilter.ALL), requests.map { it.second })
    }

    @Test fun networkAndRateLimitFailuresDoNotTriggerMoreRequests() {
        for (failure in listOf(IOException("offline"), ReCaptchaException("blocked", "https://www.youtube.com"))) {
            requests.clear()
            val search = catalogue { _, _ -> throw failure }
            try {
                search.search("Rick Astley")
                fail("Expected original failure")
            } catch (actual: Exception) {
                assertSame(failure, actual)
            }
            assertEquals(1, requests.size)
        }
    }

    @Test fun optionalVideoFallbackFailureRetainsAvailableSongs() {
        val search = catalogue { _, filter ->
            if (filter == StreamingSearchFilter.ALL) throw IOException("offline")
            StreamingSearchPage(listOf(song))
        }
        assertEquals(listOf(song), search.search("Rick Astley live"))
        assertEquals(3, requests.size)
    }

    @Test fun cancellingBetweenCatalogueRequestsStopsFallback() {
        val search = catalogue { _, _ ->
            Thread.currentThread().interrupt()
            StreamingSearchPage(emptyList())
        }
        try {
            search.search("Rick Astley")
            fail("Expected interrupted search")
        } catch (expected: InterruptedException) {
            assertEquals(1, requests.size)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun queryMatchingIgnoresAccentsPunctuationAndWhitespace() {
        val track = song.copy(title = "CorazÃƒÂ³n Espinado", artist = "Santana Ã¢â‚¬Â¢ ManÃƒÂ¡")
        assertEquals("Santana Corazon Espinado", StreamingSearchQuery.normalize("  Santana\n  Corazon\tEspinado  "))
        assertTrue(StreamingSearchQuery.matches("SANTANA corazÃƒÂ³n espinado", track))
        assertFalse(StreamingSearchQuery.matches("Santana Corazon Espinado live", track))
        assertEquals(200, StreamingSearchQuery.normalize("q".repeat(201)).length)
        assertTrue(catalogue { _, _ -> fail("Blank query requested a catalogue"); StreamingSearchPage(emptyList()) }
            .search("  \n  ").isEmpty())
    }

    @Test fun spacedArtistNameMatchesTheFatRatWithoutDroppingTheRequestedMetalVersion() {
        val cover = song.copy(title = "TheFatRat - Windfall (Metal Cover)", artist = "Jonathan Young")
        assertTrue(StreamingSearchQuery.matches("the fat rat windfall metal", cover))
        assertTrue(StreamingSearchQuery.matches("TheFatRat Windfall metal", cover))
        assertFalse(StreamingSearchQuery.matches("The Fat Rat Windfall acoustic", cover))
        assertFalse(StreamingSearchQuery.matches("The Fat Rat Windfall metal", cover.copy(title = "TheFatRat - Windfall")))
        assertTrue(StreamingSearchQuery.matches("TheFatRat Windfall", cover.copy(artist = "The Fat Rat")))
    }

    @Test fun nonemptyMusicCataloguesCannotHideIndependentMetalCovers() {
        val original = song.copy(title = "Windfall", artist = "TheFatRat")
        val lyrics = original.copy(id = "00000000001", title = "TheFatRat - Windfall (Lyrics)")
        val metal = original.copy(id = "00000000002", title = "TheFatRat - Windfall (Metal Cover)", artist = "Cover artist")
        val gameplay = metal.copy(id = "00000000003", title = "TheFatRat Windfall Metal - Fortnite montage")
        val search = catalogue { _, filter -> StreamingSearchPage(when (filter) {
            StreamingSearchFilter.SONGS -> listOf(original)
            StreamingSearchFilter.MUSIC_VIDEOS -> listOf(lyrics)
            StreamingSearchFilter.ALL, StreamingSearchFilter.VIDEOS -> listOf(gameplay, metal)
        }) }
        val result = search.search("the fat rat windfall metal")
        assertEquals(metal, result.first())
        assertTrue(gameplay in result)
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.first == "the fat rat windfall metal" })
    }

    @Test fun explicitVideoSearchKeepsUploadsRegardlessOfMusicTitleHeuristics() {
        val tutorial = song.copy(title = "Piano tutorial - Never Gonna Give You Up")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.ALL) listOf(tutorial) else emptyList(),
            nextPageToken = if (filter == StreamingSearchFilter.ALL) "more-videos" else null) }
        val result = search.searchPage("Piano tutorial")
        assertEquals(listOf(tutorial), result.tracks)
        assertEquals(listOf("more-videos"), result.continuations)
    }

    @Test fun spellingSuggestionsMayNotEraseCoverOrGenreIntent() {
        val metal = song.copy(title = "TheFatRat - Windfall (Metal Cover)", artist = "Cover artist")
        val search = catalogue { _, filter ->
            if (filter == StreamingSearchFilter.SONGS) StreamingSearchPage(emptyList(), "TheFatRat Windfall")
            else StreamingSearchPage(listOf(metal))
        }
        assertEquals(listOf(metal), search.search("The Fat Rat Windfall metal"))
        assertEquals(listOf(StreamingSearchFilter.SONGS, StreamingSearchFilter.ALL), requests.map { it.second })
        assertTrue(requests.all { it.first == "The Fat Rat Windfall metal" })
    }

    @Test fun emptyResultsCannotCorrectAwayTheRequestedVersion() {
        val search = catalogue { _, _ -> StreamingSearchPage(emptyList(), "TheFatRat Windfall") }
        assertTrue(search.search("TheFatRat Windfall metal cover").isEmpty())
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.first == "TheFatRat Windfall metal cover" })
    }

    @Test fun failedVideoFallbackDoesNotAddAFourthCorrectionRequest() {
        val search = catalogue { _, filter ->
            if (filter == StreamingSearchFilter.ALL) throw IOException("offline")
            StreamingSearchPage(emptyList(), "Rick Astley")
        }
        assertTrue(search.search("Rik Astly").isEmpty())
        assertEquals(3, requests.size)
    }

    @Test fun optionalOrdinaryCatalogueFailureKeepsBothMusicPages() {
        val video = song.copy(id = "00000000001", title = "Together Forever")
        val search = catalogue { _, filter -> when (filter) {
            StreamingSearchFilter.SONGS -> StreamingSearchPage(listOf(song))
            StreamingSearchFilter.MUSIC_VIDEOS -> StreamingSearchPage(listOf(video))
            StreamingSearchFilter.ALL, StreamingSearchFilter.VIDEOS -> throw IOException("weak network")
        } }
        assertEquals(listOf(song, video), search.search("Rick Astley metal cover"))
        assertEquals(3, requests.size)
    }

    @Test fun radioMusicFallbackNeverAdmitsSameArtistVlogsOrNeutralOrdinaryUploads() {
        val vlog = song.copy(title = "I bought a new car", artist = "TheFatRat")
        val neutral = song.copy(id = "00000000001", title = "A day in my life", artist = "Uploader")
        val search = StreamingCatalogueSearch(musicOnly = true) { query, filter ->
            requests += query to filter
            StreamingSearchPage(if (filter == StreamingSearchFilter.ALL) listOf(vlog, neutral) else emptyList())
        }
        assertTrue(search.search("TheFatRat music").isEmpty())
        assertEquals(listOf(StreamingSearchFilter.SONGS, StreamingSearchFilter.MUSIC_VIDEOS), requests.map { it.second })
    }

    @Test fun radioMusicFallbackKeepsIndependentMetalCoversFromTheMusicVideoCatalogue() {
        val cover = song.copy(title = "TheFatRat - Windfall (Metal Cover)", artist = "Independent musician")
        val search = StreamingCatalogueSearch(musicOnly = true) { query, filter ->
            requests += query to filter
            check(filter != StreamingSearchFilter.ALL) { "Radio attempted ordinary videos" }
            StreamingSearchPage(if (filter == StreamingSearchFilter.MUSIC_VIDEOS) listOf(cover) else emptyList())
        }
        assertEquals(listOf(cover), search.search("The Fat Rat Windfall metal"))
    }

    @Test fun homeDiscoveryKeepsNativeRelevanceInsteadOfPromotingLiteralMatchesForItsSeed() {
        val recommended = song.copy(title = "El Fin del Mundo", artist = "Axolotes Mexicanos")
        val literal = song.copy(id = "00000000001", title = "Canciones populares", artist = "Classical artist")
        val video = song.copy(id = "00000000002", title = "Canciones populares", artist = "Video artist")
        val search = StreamingCatalogueSearch(musicOnly = true) { query, filter ->
            requests += query to filter
            when (filter) {
                StreamingSearchFilter.SONGS -> StreamingSearchPage(listOf(recommended, literal), nextPageToken = "songs")
                StreamingSearchFilter.MUSIC_VIDEOS -> StreamingSearchPage(listOf(video, recommended), nextPageToken = "videos")
                StreamingSearchFilter.ALL, StreamingSearchFilter.VIDEOS -> error("Discovery must use Music provenance")
            }
        }

        val result = search.searchPage("canciones populares")

        assertEquals(listOf(recommended, literal, video), result.tracks)
        assertEquals(listOf("songs", "videos"), result.continuations)
        assertEquals(2, requests.size)
    }

    @Test fun musicRadioParserFailureCannotSilentlyDowngradeToTheOrdinaryCatalogue() {
        val failure = ParsingException("Music layout changed")
        val search = StreamingCatalogueSearch(musicOnly = true) { _, filter ->
            assertEquals(StreamingSearchFilter.SONGS, filter)
            throw failure
        }
        try { search.search("TheFatRat music"); fail("Radio used an untrusted fallback") }
        catch (actual: ParsingException) { assertSame(failure, actual) }
    }

    @Test fun supportedYoutubeShareLinksResolveToAnExactVideoId() {
        for (link in listOf(
            "https://music.youtube.com/watch?v=${song.id}&si=share-token",
            "https://youtu.be/${song.id}?si=share-token",
            "https://m.youtube.com/watch?v=${song.id}&t=20",
            "http://www.youtube.com/watch?v=${song.id}",
            "https://www.youtube.com/shorts/${song.id}",
            "https://youtube.com/live/${song.id}",
            "https://www.youtube.com/embed/${song.id}"
        )) assertEquals(link, song.id, StreamingSearchQuery.videoId(link))
    }

    @Test fun malformedAndForeignUrlsAreNeverTreatedAsDirectLookup() {
        for (link in listOf(
            "https://youtube.com.evil.test/watch?v=${song.id}",
            "https://music.youtube.com@evil.test/watch?v=${song.id}",
            "https://evil.test/?url=https://youtu.be/${song.id}",
            "file:///watch?v=${song.id}",
            "https://www.youtube.com/watch?v=${song.id}&v=00000000000",
            "https://youtu.be/${song.id}/extra",
            "https://youtube.com:9090/watch?v=${song.id}",
            "https://music.youtube.com/watch?v=invalid",
            song.id,
            "Never Gonna Give You Up"
        )) assertNull(link, StreamingSearchQuery.videoId(link))
    }

    @Test fun nonemptyIrrelevantResultsDoNotPreventProviderSpellingRecovery() {
        val irrelevant = song.copy(id = "00000000001", artist = "Another artist", title = "Unrelated")
        val search = catalogue { query, _ ->
            if (query == "Rik Astly") StreamingSearchPage(listOf(irrelevant), "Rick Astley", "original-page")
            else StreamingSearchPage(listOf(song), nextPageToken = "corrected-page")
        }
        val result = search.searchPage("Rik Astly")
        assertEquals(listOf(song, irrelevant), result.tracks)
        assertEquals(listOf("corrected-page", "original-page"), result.continuations)
        assertEquals(listOf("Rik Astly", "Rik Astly", "Rick Astley"), requests.map { it.first })
    }

    @Test fun musicVideosRecoverAReleaseMissingFromBothInitialPages() {
        val irrelevant = song.copy(id = "00000000001", title = "Together Forever")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.MUSIC_VIDEOS) listOf(song) else listOf(irrelevant)) }
        assertEquals(listOf(song, irrelevant), search.search("Never Gonna Give You Up"))
        assertEquals(3, requests.size)
    }

    @Test fun failedOptionalRecoveryKeepsUsableResults() {
        val search = catalogue { _, filter ->
            if (filter == StreamingSearchFilter.MUSIC_VIDEOS) throw IOException("temporary failure")
            StreamingSearchPage(listOf(song))
        }
        assertEquals(listOf(song), search.search("a remembered lyric"))
        assertEquals(3, requests.size)
    }

    @Test fun spellingRankingSupportsMissingExtraAndTransposedLettersButPreservesVersions() {
        assertTrue(StreamingSearchQuery.closeMatch("Rick Astly", song))
        assertTrue(StreamingSearchQuery.closeMatch("Rick Asttley", song))
        assertTrue(StreamingSearchQuery.closeMatch("Rick Atsley", song))
        assertFalse(StreamingSearchQuery.closeMatch("Rick Astley live", song))
        assertFalse(StreamingSearchQuery.closeMatch("Rick Astley remix", song))
        assertFalse(StreamingSearchQuery.closeMatch("Rick Astronaut", song))
    }

    @Test fun typoRankingNeverDiscardsSemanticProviderResults() {
        val unrelated = song.copy(id = "00000000001", artist = "Another", title = "First provider result")
        val search = catalogue { _, _ -> StreamingSearchPage(listOf(unrelated, song)) }
        assertEquals(listOf(song, unrelated), search.search("Rick Astly"))
    }

    @Test fun repeatedTitleWordsCannotBeReusedToRankBangBangAheadOfBangBangBang() {
        val jonathan = song.copy(title = "Bang Bang", artist = "Jonathan Antoine")
        val bread = song.copy(id = "00000000001", title = "Bang Bang", artist = "Bread Beatz")
        val bbpanzu = song.copy(id = "00000000002", title = "Bang Bang Bang", artist = "BBpanzu")
        val search = catalogue { _, _ -> StreamingSearchPage(listOf(jonathan, bread, bbpanzu)) }
        assertEquals(bbpanzu, search.search("bang bang bang").first())
        assertFalse(StreamingSearchQuery.matches("bang bang bang", jonathan))
        assertFalse(StreamingSearchQuery.closeMatch("bang bang bang", bread))
        assertTrue(StreamingSearchQuery.matches("bang bang bang", bbpanzu))
        assertTrue(StreamingSearchQuery.matches("bang bang bang", bbpanzu.copy(title = "BANGBANGBANG")))
    }

    @Test fun animeContextDoesNotDemoteTheNativeTopSongBelowKeywordTaggedRemixes() {
        val bbpanzu = song.copy(title = "Bang Bang Bang", artist = "BBpanzu")
        val remix = song.copy(id = "00000000001", title = "Bang Bang Bang Chainsaw Man Remix", artist = "Remixer")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.SONGS) listOf(bbpanzu) else listOf(remix)) }
        assertEquals(listOf(bbpanzu, remix), search.search("bang bang bang chainsaw man"))
        assertEquals(2, requests.size)
    }

    @Test fun requestedRemixStillOutranksNativeOriginalWithTheSameTitle() {
        val bbpanzu = song.copy(title = "Bang Bang Bang", artist = "BBpanzu")
        val remix = song.copy(id = "00000000001", title = "Bang Bang Bang Chainsaw Man Remix", artist = "Remixer")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.SONGS) listOf(bbpanzu) else listOf(remix)) }
        assertEquals(remix, search.search("bang bang bang chainsaw man remix").first())
    }

    @Test fun requestedJumpstyleExtendedVersionIsRecoveredBeyondTheNativeOriginal() {
        val original = song.copy(title = "Bang Bang Bang", artist = "BBpanzu")
        val unrelated = song.copy(id = "00000000001", title = "Bang Bang", artist = "Another artist")
        val extended = song.copy(id = "00000000002", title = "Bang Bang Bang (Jumpstyle Extended)", artist = "Remixer")
        val search = catalogue { _, filter -> when (filter) {
            StreamingSearchFilter.SONGS -> StreamingSearchPage(listOf(original), "bang bang bang")
            StreamingSearchFilter.ALL -> StreamingSearchPage(listOf(unrelated), "bang bang bang")
            StreamingSearchFilter.VIDEOS -> StreamingSearchPage(listOf(extended), nextPageToken = "extended-next")
            StreamingSearchFilter.MUSIC_VIDEOS -> error("Version recovery must retain the ordinary upload catalogue")
        } }

        val result = search.searchPage("bang bang bang jumpstyle extended")

        assertEquals(extended, result.tracks.first())
        assertEquals(listOf("extended-next"), result.continuations)
        assertEquals(listOf(StreamingSearchFilter.SONGS, StreamingSearchFilter.ALL, StreamingSearchFilter.VIDEOS),
            requests.map { it.second })
        assertTrue(requests.all { it.first == "bang bang bang jumpstyle extended" })
    }

    @Test fun fullYoutubeSearchCanFindAnUploadAbsentFromTheVideoFilter() {
        val upload = song.copy(title = "Windfall (Hardstyle Edit)", artist = "Independent musician")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.ALL) listOf(upload) else emptyList()) }

        assertEquals(listOf(upload), search.search("windfall hardstyle edit"))
        assertEquals(2, requests.size)
    }

    @Test fun shortenedRepeatedTitleStillRanksTheRequestedJumpstyleExtendedRecordingFirst() {
        val original = song.copy(title = "Bang Bang Bang", artist = "BBpanzu")
        val extended = song.copy(id = "00000000002", title = "BANG JUMPSTYLE (Extended)", artist = "Remixer")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.SONGS) listOf(original) else listOf(extended)) }

        assertEquals(listOf(extended, original), search.search("bang bang bang jumpstyle extended"))
        assertTrue(StreamingSearchQuery.versionMatch("bang bang bang jumpstyle extended", extended))
        assertFalse(StreamingSearchQuery.versionMatch("bang bang bang jumpstyle extended", original))
        assertFalse(StreamingSearchQuery.versionMatch("bang bang bang", extended))
        assertTrue(StreamingSearchQuery.versionMatch("the fat rat windfall windfall extended",
            extended.copy(title = "TheFatRat - Windfall (Extended)")))
        assertEquals(2, requests.size)
    }

    @Test fun correctionsAndTitleContextMustPreserveExtendedEditsAndOtherRequestedVersions() {
        for (version in listOf("jumpstyle extended", "hardstyle edit", "nightcore", "bass boosted", "8d", "mashup")) {
            val original = song.copy(title = "Bang Bang Bang")
            assertFalse(version, StreamingSearchQuery.preservesModifiers("bang bang bang $version", "bang bang bang"))
            assertFalse(version, StreamingSearchQuery.hasTitlePhrase("bang bang bang $version", original))
            assertFalse(version, StreamingSearchQuery.closeMatch("bang bang bang $version", original))
        }
    }

    @Test fun artistQueriesPreserveTheNativeSongRanking() {
        val believer = song.copy(title = "Believer", artist = "Imagine Dragons")
        val thunder = believer.copy(id = "00000000001", title = "Thunder")
        val video = believer.copy(id = "00000000002", title = "Imagine Dragons - Believer (Official Music Video)")
        val search = catalogue { _, filter -> StreamingSearchPage(
            if (filter == StreamingSearchFilter.SONGS) listOf(believer, thunder) else listOf(video)) }
        assertEquals(listOf(believer, thunder, video), search.search("imagine dragons"))
        assertEquals(2, requests.size)
    }

    private fun catalogue(fetch: (String, StreamingSearchFilter) -> StreamingSearchPage) =
        StreamingCatalogueSearch { query, filter ->
            requests += query to filter
            fetch(query, filter)
        }
}
