package code.name.monkey.retromusic.streaming.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAccountRecommendationsParserTest {
    private fun home(shelves: String, extra: String = "") = """{
        "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{
            "tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[$shelves]}}}
        }$extra]}}
    }"""

    private fun carousel(vararg cards: String) = """{
        "musicCarouselShelfRenderer":{"contents":[${cards.joinToString(",")}]}
    }"""

    private fun card(id: String, title: String = "A song", extra: String = "") = """{
        "musicTwoRowItemRenderer":{
            "title":{"runs":[{"text":"$title"}]},
            "subtitle":{"runs":[{"text":"Artist"},{"text":" • "},{"text":"3:15"}]},
            "navigationEndpoint":{"watchEndpoint":{"videoId":"$id"}}$extra
        }
    }"""

    private fun panel(id: String, extra: String = "") = """{
        "playlistPanelVideoRenderer":{
            "videoId":"$id", "title":{"runs":[{"text":"Radio song"}]},
            "longBylineText":{"runs":[{"text":"Radio artist"}]},
            "lengthText":{"simpleText":"4:05"}$extra
        }
    }"""

    private fun next(rows: String) = """{
        "contents":{"singleColumnMusicWatchNextResultsRenderer":{
            "tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[{"tabRenderer":{
                "content":{"musicQueueRenderer":{"content":{"playlistPanelRenderer":{
                    "contents":[$rows]
                }}}}
            }}]}}
        }}
    }"""

    @Test fun homePreservesAccountRankingAcrossCarouselsAndDeduplicatesSongs() {
        val first = card("dQw4w9WgXcQ")
        val second = card("M7lc1UVf-VE")
        val tracks = YouTubeMusicLibraryParser.parseHomeRecommendations(
            home(carousel(first) + "," + carousel(first, second)))
        assertEquals(listOf("dQw4w9WgXcQ", "M7lc1UVf-VE"), tracks.map { it.id })
        assertEquals("Artist", tracks.first().artist)
        assertEquals(195_000L, tracks.first().durationMs)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", tracks.first().thumbnailUrl)
    }

    @Test fun homeUsesLinkedArtistInsteadOfLocalizedMediaTypeAsTheArtistName() {
        val song = card("dQw4w9WgXcQ").replace(
            """{"text":"Artist"}""",
            """{"text":"Canción"},{"text":" • "},{"text":"Real artist","navigationEndpoint":{
                "browseEndpoint":{"browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{
                    "pageType":"MUSIC_PAGE_TYPE_ARTIST"
                }}}
            }}"""
        )
        val tracks = YouTubeMusicLibraryParser.parseHomeRecommendations(home(carousel(song)))
        assertEquals("Real artist", tracks.single().artist)
    }

    @Test fun homeDoesNotImportPlaylistsUnavailableRowsOrHiddenActionMenuTracks() {
        val playlist = """{"musicTwoRowItemRenderer":{
            "title":{"simpleText":"My mix"},"navigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"RDCLAK5uy_mix"}}
        }}"""
        val hidden = """{"menuRenderer":{"contents":[${card("aqz-KE-bpKQ")}]}}"""
        val tracks = YouTubeMusicLibraryParser.parseHomeRecommendations(home(carousel(
            playlist, hidden, card("dQw4w9WgXcQ", extra = """, "isPlayable":false"""),
            card("M7lc1UVf-VE", extra = """, "musicItemRendererDisplayPolicy":"MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" """),
            card("invalid"))))
        assertTrue(tracks.isEmpty())
    }

    @Test fun homeUsesTheSelectedTabWithoutMixingOtherFeeds() {
        val otherTab = """,{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[${carousel(card("M7lc1UVf-VE"))}]}}}}"""
        val tracks = YouTubeMusicLibraryParser.parseHomeRecommendations(home(carousel(card("dQw4w9WgXcQ")), otherTab))
        assertEquals(listOf("dQw4w9WgXcQ"), tracks.map { it.id })
    }

    @Test fun autoplayParsesNativeQueueAndWrappedPrimaryVideoMetadata() {
        val wrapped = """{"playlistPanelVideoWrapperRenderer":{"primaryRenderer":${panel("M7lc1UVf-VE")}}}"""
        val tracks = YouTubeMusicLibraryParser.parseRecommendations(next(panel("dQw4w9WgXcQ") + "," + wrapped))
        assertEquals(listOf("dQw4w9WgXcQ", "M7lc1UVf-VE"), tracks.map { it.id })
        assertEquals("Radio artist", tracks.first().artist)
        assertEquals(245_000L, tracks.first().durationMs)
    }

    @Test fun autoplaySkipsUnavailableSongsAndNeverReadsSideMenus() {
        val menu = """{"menuRenderer":{"contents":[${panel("aqz-KE-bpKQ")}]}}"""
        val unavailable = panel("dQw4w9WgXcQ", extra = """, "unplayableText":{"simpleText":"Unavailable"}""")
        val tracks = YouTubeMusicLibraryParser.parseRecommendations(next("$menu,$unavailable,${panel("M7lc1UVf-VE")}"))
        assertEquals(listOf("M7lc1UVf-VE"), tracks.map { it.id })
    }

    @Test fun recommendationReadersRejectErrorResponsesWithoutLeakingTheProviderMessage() {
        for (parse in listOf(YouTubeMusicLibraryParser::parseHomeRecommendations, YouTubeMusicLibraryParser::parseRecommendations)) {
            try {
                parse("""{"error":{"message":"private-account-detail"}}""")
                throw AssertionError("Provider errors cannot become recommendations")
            } catch (error: AccountAccessException) {
                assertEquals(AccountFailure.ACCESS_DENIED, error.failure)
                assertEquals("Account request failed", error.message)
            }
        }
    }
}
