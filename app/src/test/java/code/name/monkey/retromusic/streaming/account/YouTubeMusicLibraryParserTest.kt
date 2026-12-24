package code.name.monkey.retromusic.streaming.account

import org.junit.Assert.*
import org.junit.Test

class YouTubeMusicLibraryParserTest {
    private fun listItem(id: String, list: String = "PL_100") = """
        {"itemSectionRenderer":{"contents":[{"elementRenderer":{"newElement":{"type":{"componentType":{
          "model":{"musicListItemWrapperModel":{"musicListItemData":{
             "title":"Example", "subtitle":"Artist • Record • 3:21",
             "onTap":{"innertubeCommand":{"watchEndpoint":{"videoId":"$id","playlistId":"$list"}}},
             "menuCommand":{"innertubeCommand":{"watchEndpoint":{"videoId":"ignored0000"}}}
          }}}
        }}}}}]}}
    """

    @Test fun nativeSectionsKeepOrderAndSectionCursorWithoutAddingSpotlightOrRecommendations() {
        val section = """{"contents":[
            {"musicSpotlightShelfRenderer":{"contents":[${listItem("abcdefghijk")}]}},
            ${listItem("00000000002")},${listItem("00000000001")},${listItem("00000000002")},
            ${listItem("00000000003", "PL_other")},${listItem("invalid")},
            {"musicShelfRenderer":{"contents":[${nativeSong("abcdefghijk", "Suggested")}]}}
        ],"continuations":[{"nextContinuationData":{"continuation":"next-page"}}]}"""
        val root = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{
            "content":{"sectionListRenderer":$section}}}]}}}"""
        val page = YouTubeMusicLibraryParser.parseTracks(root, "PL_100")
        assertEquals(listOf("00000000002", "00000000001", "00000000002"), page.tracks.map { it.id })
        assertEquals("Artist", page.tracks.first().artist)
        assertEquals(201000L, page.tracks.first().durationMs)
        assertEquals("next-page", page.nextPageToken)
        assertEquals(page, YouTubeMusicLibraryParser.parseTracks(
            """{"continuationContents":{"sectionListContinuation":$section}}""", "PL_100"))
    }

    @Test fun nativeActionPageReadsOnlyPrimaryTapAndEmbeddedCursor() {
        val item = listItem("00000000001")
        val result = YouTubeMusicLibraryParser.parseTracks("""{"onResponseReceivedActions":[{
           "appendContinuationItemsAction":{"continuationItems":[
               $item,${item.replace("onTap", "otherAction")},${continuation("next-list-page")}]
        }}]}""", "PL_100")
        assertEquals("00000000001", result.tracks.single().id)
        assertEquals("next-list-page", result.nextPageToken)
    }
    @Test fun readsLibraryGridWithoutSkippingTheFirstRealPlaylist() {
        val page = YouTubeMusicLibraryParser.parse(libraryGrid("""
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Crear playlist"}]}}},
            ${playlist("PL_first", "  Mi música  ", "1,234 canciones")},
            ${playlist("LM", "Me gusta", "20 songs", rendererEndpoint = true)},
            ${playlist("PL_first", "Duplicada", "2 canciones")}
        """, "LIBRARY_PAGE_2"))
        assertEquals(listOf(AccountPlaylist("PL_first", "Mi música", 1234), AccountPlaylist("LM", "Me gusta", 20)), page.playlists)
        assertEquals("LIBRARY_PAGE_2", page.nextPageToken)
        assertEquals("https://music.youtube.com/playlist?list=PL_first", page.playlists.first().youtubeMusicUrl)
    }

    @Test fun readsLegacyGridContinuationAndResponsiveLibraryRows() {
        val page = YouTubeMusicLibraryParser.parse("""{"continuationContents":{"gridContinuation":{
            "items":[${playlist("PL_next", "Siguiente", "999999999999 songs")},
                {"musicResponsiveListItemRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"VLPL_mobile"}},
                    "flexColumns":[${column("Móvil")},${column("5 canciones")}]}}],
            "continuations":[{"nextContinuationData":{"continuation":"NEXT_LIBRARY"}}]
        }}}""")
        assertEquals(listOf(AccountPlaylist("PL_next", "Siguiente", null), AccountPlaylist("PL_mobile", "Móvil", 5)), page.playlists)
        assertEquals("NEXT_LIBRARY", page.nextPageToken)
    }

    @Test fun acceptsLibraryInWrappedSelectedTabAndExcludesOtherTabsAndCarousels() {
        val page = YouTubeMusicLibraryParser.parse("""{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[
            {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"gridRenderer":{"items":[${playlist("PL_wrong", "Otro tab")}]}}]}}}},
            {"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[
                {"musicCarouselShelfRenderer":{"contents":[${playlist("PL_recommended", "Recomendación")}]}},
                {"itemSectionRenderer":{"contents":[{"gridRenderer":{"items":[${playlist("PL_selected", "Mi lista")}]}}]}}
            ]}}}}
        ]}}}""")
        assertEquals(listOf("PL_selected"), page.playlists.map { it.id })
    }

    @Test fun readsPlaylistSongDurationArtistsAndSafeThumbnailFromTargetShelf() {
        val page = YouTubeMusicLibraryParser.parseTracks("""{"contents":{"twoColumnBrowseResultsRenderer":{
            "tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[${song("abcdefghijk", "Sugerida")}]}}]}}}}],
            "secondaryContents":{"sectionListRenderer":{"contents":[
                {"musicShelfRenderer":{"contents":[${song("lmnopqrstuv", "Otra sugerida")}]}},
                {"musicPlaylistShelfRenderer":{"contents":[${song("dQw4w9WgXcQ", "Mi canción")},${continuation("TRACK_PAGE_2")}]}}
            ]}}
        }}}""")
        val track = page.tracks.single()
        assertEquals("dQw4w9WgXcQ", track.id)
        assertEquals("Mi canción", track.title)
        assertEquals("Artista A & Artista B", track.artist)
        assertEquals(223_000L, track.durationMs)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", track.thumbnailUrl)
        assertEquals("TRACK_PAGE_2", page.nextPageToken)
    }

    @Test fun readsLegacyPlaylistContinuationAndPlayButtonVideoId() {
        val page = YouTubeMusicLibraryParser.parseTracks("""{"continuationContents":{"musicPlaylistShelfContinuation":{
            "contents":[{"musicResponsiveListItemRenderer":{
                "overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{
                    "playNavigationEndpoint":{"watchEndpoint":{"videoId":"dQw4w9WgXcQ"}}}}}},
                "flexColumns":[${column("Sin enlace de título")},${column("Artista")}],
                "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"simpleText":"1:02:03"}}}]
            }}],"continuations":[{"nextContinuationData":{"continuation":"LEGACY_TRACK_NEXT"}}]
        }}}""")
        assertEquals("dQw4w9WgXcQ", page.tracks.single().id)
        assertEquals("Artista", page.tracks.single().artist)
        assertEquals(3_723_000L, page.tracks.single().durationMs)
        assertEquals("LEGACY_TRACK_NEXT", page.nextPageToken)
    }

    @Test fun readsAppendActionsAndNestedBrowseContinuationCommands() {
        val page = YouTubeMusicLibraryParser.parseTracks("""{"onResponseReceivedActions":[{
            "appendContinuationItemsAction":{"continuationItems":[${song("dQw4w9WgXcQ", "Página dos")},
                {"continuationItemRenderer":{"continuationEndpoint":{"commandExecutorCommand":{"commands":[
                    {"continuationCommand":{"request":"CONTINUATION_REQUEST_TYPE_WATCH_NEXT","token":"WRONG"}},
                    {"continuationCommand":{"request":"CONTINUATION_REQUEST_TYPE_BROWSE","token":"PAGE_THREE"}}
                ]}}}}
            ]}}
        ]}""")
        assertEquals(listOf("Página dos"), page.tracks.map { it.title })
        assertEquals("PAGE_THREE", page.nextPageToken)
    }

    @Test fun dropsUnavailableMalformedTracksAndPreservesRepeatedPlaylistOccurrences() {
        val available = song("dQw4w9WgXcQ", "Disponible")
        val page = YouTubeMusicLibraryParser.parseTracks(trackShelf("""
            ${song("abcdefghijk", "Oculta", policy = "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT")},
            ${song("lmnopqrstuv", "Deleted video")},
            ${song("bad/secret", "ID inválido")},
            {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"zYxWvUtSrQp"},"flexColumns":[]}},
            $available,$available,null,7,{}
        """))
        assertEquals(listOf("Disponible", "Disponible"), page.tracks.map { it.title })
    }

    @Test fun excludesNonPlaylistCardsUnsafeIdsAndInvalidContinuations() {
        val page = YouTubeMusicLibraryParser.parse(libraryGrid("""
            ${playlist("../redirect?account_token=secret", "Mala")},
            {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Álbum","navigationEndpoint":{"browseEndpoint":{"browseId":"MPRE_album"}}}]}}},
            ${playlist("PL_good", "Válida")}
        """, "bad token"))
        assertEquals(listOf("PL_good"), page.playlists.map { it.id })
        assertNull(page.nextPageToken)
    }

    @Test fun rejectsUntrustedOrSignedThumbnailUrlsWithoutDroppingSongs() {
        for (url in listOf(
            "http://i.ytimg.com/image.jpg", "https://evil.example/image.jpg", "https://i.ytimg.com.evil.example/image.jpg",
            "https://i.ytimg.com/image.jpg?account_token=secret", "https://secret@i.ytimg.com/image.jpg",
            "https://i.ytimg.com:444/image.jpg", "https://i.ytimg.com/image.jpg#private"
        )) {
            val page = YouTubeMusicLibraryParser.parseTracks(trackShelf(song("dQw4w9WgXcQ", "Song", thumbnail = url)))
            assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", page.tracks.single().thumbnailUrl)
        }
    }

    @Test fun boundsPagesWithoutLosingPaginationAndRetainsOverFiftyLibraryCards() {
        val playlists = (0..510).joinToString(",") { playlist("PL_$it", "Lista $it") }
        val library = YouTubeMusicLibraryParser.parse(libraryGrid(playlists, "LIBRARY_NEXT"))
        assertEquals(511, library.playlists.size)
        assertEquals("LIBRARY_NEXT", library.nextPageToken)
        val songs = (0..1100).joinToString(",") { song("%011d".format(it), "Canción $it") }
        val tracks = YouTubeMusicLibraryParser.parseTracks(trackShelf("$songs,${continuation("MORE_TRACKS")}"))
        assertEquals(1000, tracks.tracks.size)
        assertEquals("MORE_TRACKS", tracks.nextPageToken)
        assertTrue(tracks.truncated)
        assertTrue(YouTubeMusicLibraryParser.parseTracks(trackShelf(songs)).truncated)
        val exact = (0 until 1000).joinToString(",") { song("%011d".format(it), "Canción $it") }
        assertTrue(YouTubeMusicLibraryParser.parseTracks(trackShelf("$exact,${song("00000000000", "Duplicada")}")).truncated)
    }

    @Test fun acceptsRecognizedEmptyPagesAndRejectsUnknownStructuresAndSuggestedContinuations() {
        assertTrue(YouTubeMusicLibraryParser.parse(libraryGrid("")).playlists.isEmpty())
        assertTrue(YouTubeMusicLibraryParser.parseTracks(trackShelf("")).tracks.isEmpty())
        assertTrue(YouTubeMusicLibraryParser.parse("""{"contents":{"sectionListRenderer":{"contents":[]}}}""").playlists.isEmpty())
        for (json in listOf("{}", "[]", "broken", """{"contents":{"unknownRenderer":{}}}""", """{"continuationContents":{"sectionListContinuation":{"contents":[]}}}""")) {
            assertFailure(json, tracks = true, AccountFailure.INVALID_RESPONSE)
        }
        assertFailure("""{"error":{"message":"private data"}}""", tracks = false, AccountFailure.ACCESS_DENIED)
    }

    @Test fun rejectsDeepAndOversizedResponsesWithSanitizedFailure() {
        assertFailure("[".repeat(70) + "0" + "]".repeat(70), tracks = false, AccountFailure.INVALID_RESPONSE)
        assertFailure(" ".repeat(8 * 1024 * 1024 + 1), tracks = false, AccountFailure.INVALID_RESPONSE)
    }

    @Test fun retainsLongOpaqueContinuationWithinTheBackendLimit() {
        val token = "a".repeat(8_000)
        assertEquals(token, YouTubeMusicLibraryParser.parse(libraryGrid("", token)).nextPageToken)
        assertNull(YouTubeMusicLibraryParser.parse(libraryGrid("", "a".repeat(16_385))).nextPageToken)
    }

    @Test fun diagnosticReportsSelectedCardSchemaWithoutResponseValues() {
        val shape = YouTubeMusicLibraryParser.debugLibraryRowShape(libraryGrid("""{
            "musicTwoColumnItemRenderer":{
                "title":{"runs":[{"text":"PRIVATE_TITLE_SENTINEL"}]},
                "primaryText":{"simpleText":"PRIVATE_PRIMARY_SENTINEL"},
                "secondaryText":{"simpleText":"private-account@example.test"},
                "navigationEndpoint":{"browseEndpoint":{"browseId":"VLPL_PRIVATE_ID_SENTINEL"}},
                "privateUnknownProperty":"PRIVATE_UNKNOWN_SENTINEL"
            }
        }""", "PRIVATE_CONTINUATION_SENTINEL"))
        assertTrue(shape.contains("source=singleColumn.tab0.selectedtrue.sectionListRenderer.gridRenderer"))
        assertTrue(shape.contains("rows=1,renderers=1,supported=1,title=1,navigation=1,vl=1,playlist=0,video=0"))
        assertTrue(shape.contains("musicTwoColumnItemRenderer{"))
        assertTrue(shape.contains("hasPrimaryText=true"))
        assertTrue(shape.contains("hasSecondaryText=true"))
        for (privateValue in listOf("PRIVATE_", "private-account", "privateUnknownProperty")) {
            assertFalse(shape.contains(privateValue))
        }
    }

    @Test fun diagnosticReadsOnlyBoundedKnownOnTapWrappersAndDistinguishesVideoEndpoints() {
        val shape = YouTubeMusicLibraryParser.debugLibraryRowShape(libraryGrid("""
            {"musicMultiRowListItemRenderer":{"title":{"runs":[{"text":"PRIVATE_TITLE"}]},
                "onTap":{"serialCommand":{"commands":[{"innertubeCommand":{"browseEndpoint":{"browseId":"VLPL_PRIVATE"}}}]}}}},
            {"musicMultiRowListItemRenderer":{"onTap":{"command":{"watchPlaylistEndpoint":{"playlistId":"PRIVATE_PLAYLIST"}}}}},
            {"musicTwoColumnItemRenderer":{"onTap":{"innertubeCommand":{"watchEndpoint":{"videoId":"PRIVATE_VIDEO"}}}}},
            {"musicTwoColumnItemRenderer":{"onTap":{"privateWrapper":{"browseEndpoint":{"browseId":"VLPL_IGNORED"}}}}}
        """))
        assertTrue(shape.contains("supported=2,title=1,navigation=4,vl=1,playlist=1,video=1"))
        assertTrue(shape.contains("hasOnTap=true"))
        assertTrue(shape.contains("onTapWrapperKnown=true"))
        assertTrue(shape.contains("onTapBrowseHasVLprefix=true"))
        assertTrue(shape.contains("hasOnTapWatchPlaylist=true"))
        assertTrue(shape.contains("hasVideoEndpoint=true"))
        assertFalse(shape.contains("PRIVATE"))
        assertFalse(shape.contains("privateWrapper"))
        assertFalse(shape.contains("VLPL_IGNORED"))
    }

    @Test fun diagnosticCapsRowsAndProfilesAndOmitsUnapprovedPropertyNames() {
        val rows = (0 until 1_040).joinToString(",") { index ->
            """{"Example${index % 12}Renderer":{"title":{"runs":[{"text":"PRIVATE_$index"}]}},"private-account@example.test":{}}"""
        }
        val shape = YouTubeMusicLibraryParser.debugLibraryRowShape(libraryGrid(rows))
        assertTrue(shape.contains("rows=1000,renderers=1000"))
        assertEquals(8, Regex("Example[0-9]+Renderer\\{").findAll(shape).count())
        assertTrue(shape.length < 4_000)
        assertFalse(shape.contains("PRIVATE"))
        assertFalse(shape.contains("private-account"))
    }

    @Test fun diagnosticFailureDoesNotEchoUnrecognizedPayload() {
        assertEquals("shape=invalid", YouTubeMusicLibraryParser.debugLibraryRowShape("PRIVATE_UNPARSEABLE_PAYLOAD"))
        assertEquals("shape=invalid", YouTubeMusicLibraryParser.debugLibraryRowShape("""{"private-account@example.test":"PRIVATE"}"""))
    }

    @Test fun readsFourteenAndroidLibraryCardsFromTheSelectedMusicShelf() {
        val cards = (0 until 14).joinToString(",") { index ->
            playlist("PL_android_$index", "Lista $index", "$index canciones", rendererEndpoint = true)
                .replace("musicTwoRowItemRenderer", "musicTwoColumnItemRenderer")
        }
        val json = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{
            "tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[
                {"musicCarouselShelfRenderer":{"contents":[${playlist("PL_recommended", "Recomendada")}]}},
                {"musicShelfRenderer":{"contents":[$cards],
                    "continuations":[{"nextContinuationData":{"continuation":"ANDROID_LIBRARY_NEXT"}}]}}
            ]}}}
        }]}}}"""
        val page = YouTubeMusicLibraryParser.parse(json)
        assertEquals((0 until 14).map { "PL_android_$it" }, page.playlists.map { it.id })
        assertEquals((0 until 14).map { "Lista $it" }, page.playlists.map { it.title })
        assertEquals((0 until 14).toList(), page.playlists.map { it.itemCount })
        assertEquals("ANDROID_LIBRARY_NEXT", page.nextPageToken)
        val shape = YouTubeMusicLibraryParser.debugLibraryRowShape(json)
        assertTrue(shape.contains("source=singleColumn.tab0.selectedtrue.sectionListRenderer.musicShelfRenderer"))
        assertTrue(shape.contains("rows=14,renderers=14,supported=14,title=14,navigation=14,vl=14,playlist=0,video=0"))
    }

    @Test fun androidTwoColumnCardsStillRequirePlaylistNavigation() {
        val page = YouTubeMusicLibraryParser.parse(libraryGrid("""
            {"musicTwoColumnItemRenderer":{"title":{"runs":[{"text":"Canción"}]},
                "navigationEndpoint":{"watchEndpoint":{"videoId":"dQw4w9WgXcQ"}}}},
            {"musicTwoColumnItemRenderer":{"title":{"runs":[{"text":"Artista"}]},
                "navigationEndpoint":{"browseEndpoint":{"browseId":"UC_artist"}}}},
            ${playlist("PL_actual", "Lista", rendererEndpoint = true).replace("musicTwoRowItemRenderer", "musicTwoColumnItemRenderer")}
        """))
        assertEquals(listOf("PL_actual"), page.playlists.map { it.id })
    }

    @Test fun playlistDiagnosticRecognizesBothConfirmedTrackFormats() {
        val nativeCard = """{"musicTwoColumnItemRenderer":{"title":{"runs":[{"text":"PRIVATE_CARD_TITLE"}]},
            "navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk"}}}}"""
        val json = trackShelf("${song("dQw4w9WgXcQ", "PRIVATE_RESPONSIVE_TITLE")},$nativeCard")
        val shape = YouTubeMusicLibraryParser.debugPlaylistRowShape(json)
        assertTrue(shape.contains("source=sectionListRenderer.musicPlaylistShelfRenderer"))
        assertTrue(shape.contains("rows=2,renderers=2,supported=2,title=2,navigation=2,vl=0,playlist=0,video=2"))
        assertTrue(shape.contains("musicTwoColumnItemRenderer{"))
        assertFalse(shape.contains("PRIVATE"))
        assertFalse(shape.contains("dQw4w9WgXcQ"))
        assertEquals(listOf("dQw4w9WgXcQ", "abcdefghijk"), YouTubeMusicLibraryParser.parseTracks(json).tracks.map { it.id })
    }

    @Test fun importsTwentyNativeAndroidTracksWithSubtitleMetadataAndExcludesRecommendations() {
        val rows = (0 until 20).joinToString(",") { index ->
            nativeSong("%011d".format(index), "Canción $index", "Artista $index", "3:${index.toString().padStart(2, '0')}")
        }
        val json = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{
            "tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[
                {"musicCarouselShelfRenderer":{"contents":[${nativeSong("abcdefghijk", "Recomendada") }]}},
                {"musicShelfRenderer":{"contents":[${nativeSong("lmnopqrstuv", "Otra recomendada") }]}},
                {"musicPlaylistShelfRenderer":{"contents":[$rows,${continuation("NATIVE_TRACK_NEXT")}]}}
            ]}}}
        }]}}}"""
        val page = YouTubeMusicLibraryParser.parseTracks(json)
        assertEquals((0 until 20).map { "%011d".format(it) }, page.tracks.map { it.id })
        assertEquals((0 until 20).map { "Canción $it" }, page.tracks.map { it.title })
        assertEquals((0 until 20).map { "Artista $it" }, page.tracks.map { it.artist })
        assertEquals((0 until 20).map { 180_000L + it * 1000 }, page.tracks.map { it.durationMs })
        assertEquals("https://i.ytimg.com/vi/00000000000/mqdefault.jpg", page.tracks.first().thumbnailUrl)
        assertEquals("NATIVE_TRACK_NEXT", page.nextPageToken)
        assertFalse(page.truncated)
    }

    @Test fun nativeTracksRetainUnavailableAndInvalidIdFiltersAndRepeatedOccurrences() {
        val valid = nativeSong("dQw4w9WgXcQ", "Disponible", "Artista A & Artista B", "1:02:03")
        val page = YouTubeMusicLibraryParser.parseTracks(trackShelf("""
            ${nativeSong("abcdefghijk", "No disponible", policy = "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT")},
            ${nativeSong("lmnopqrstuv", "No reproducible", playable = false)},
            ${nativeSong("zYxWvUtSrQp", "Song deleted")},
            ${nativeSong("bad/secret", "ID inválido")},$valid,$valid
        """))
        assertEquals(listOf("Disponible", "Disponible"), page.tracks.map { it.title })
        assertEquals(listOf("Artista A & Artista B", "Artista A & Artista B"), page.tracks.map { it.artist })
        assertEquals(listOf(3_723_000L, 3_723_000L), page.tracks.map { it.durationMs })
        val invalidDuration = YouTubeMusicLibraryParser.parseTracks(trackShelf(nativeSong("dQw4w9WgXcQ", "Canción", duration = "3:99")))
        assertEquals(0L, invalidDuration.tracks.single().durationMs)
    }

    private fun assertFailure(json: String, tracks: Boolean, failure: AccountFailure) {
        try {
            if (tracks) YouTubeMusicLibraryParser.parseTracks(json) else YouTubeMusicLibraryParser.parse(json)
            fail("Expected sanitized failure")
        } catch (e: AccountAccessException) {
            assertEquals(failure, e.failure)
            assertEquals("Account request failed", e.message)
            assertNull(e.cause)
        }
    }

    private fun libraryGrid(items: String, next: String? = null): String = """{"contents":{"singleColumnBrowseResultsRenderer":{
        "tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[{"gridRenderer":{
            "items":[$items],"continuations":[${next?.let { """{"nextContinuationData":{"continuation":"$it"}}""" }.orEmpty()}]
        }}]}}}}]}}}"""

    private fun trackShelf(items: String): String = """{"contents":{"sectionListRenderer":{"contents":[{
        "musicPlaylistShelfRenderer":{"contents":[$items]}
    }]}}}"""

    private fun continuation(token: String): String = """{"continuationItemRenderer":{"continuationEndpoint":{
        "continuationCommand":{"token":"$token","request":"CONTINUATION_REQUEST_TYPE_BROWSE"}
    }}}"""

    private fun playlist(id: String, title: String, count: String = "", rendererEndpoint: Boolean = false): String {
        val endpoint = """"navigationEndpoint":{"browseEndpoint":{"browseId":"VL$id"}}"""
        return """{"musicTwoRowItemRenderer":{
            ${if (rendererEndpoint) "$endpoint," else ""}
            "title":{"runs":[{"text":"$title"${if (!rendererEndpoint) ",$endpoint" else ""}}]},
            "subtitle":{"runs":[{"text":"Autor"},{"text":" • "},{"text":"$count"}]}
        }}"""
    }

    private fun column(text: String, endpoint: String? = null): String = """{"musicResponsiveListItemFlexColumnRenderer":{
        "text":{"runs":[{"text":"$text"${endpoint?.let { ",\"navigationEndpoint\":$it" }.orEmpty()}}]}
    }}"""

    private fun nativeSong(id: String, title: String, artist: String = "Artista", duration: String = "3:43", policy: String = "", playable: Boolean = true): String = """{
        "musicTwoColumnItemRenderer":{"title":{"runs":[{"text":"$title"}]},
            "navigationEndpoint":{"watchEndpoint":{"videoId":"$id"}},
            "musicItemRendererDisplayPolicy":"$policy","isPlayable":$playable,
            "subtitle":{"runs":[{"text":"$artist"},{"text":" • "},{"text":"Álbum"},{"text":" • "},{"text":"$duration"}]},
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/$id/mqdefault.jpg"}]}}}
        }
    }"""

    private fun song(id: String, title: String, policy: String = "", thumbnail: String = "https://i.ytimg.com/vi/$id/mqdefault.jpg"): String = """{
        "musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},"musicItemRendererDisplayPolicy":"$policy",
            "flexColumns":[${column(title, """{"watchEndpoint":{"videoId":"$id"}}""")},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
                    {"text":"Artista A","navigationEndpoint":{"browseEndpoint":{"browseId":"UC_artist_a","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}},
                    {"text":" & "},{"text":"Artista B"},{"text":" • "},{"text":"Álbum"}
                ]}}}
            ],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:43"}]}}}],
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"$thumbnail","width":320,"height":180}]}}}
        }
    }"""
}
