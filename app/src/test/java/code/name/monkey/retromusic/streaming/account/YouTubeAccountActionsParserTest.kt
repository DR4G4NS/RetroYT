package code.name.monkey.retromusic.streaming.account

import org.junit.Assert.*
import org.junit.Test

class YouTubeAccountActionsParserTest {
    @Test fun favoritesRequireAnAcknowledgementAndRejectEmbeddedErrors() {
        YouTubeFavoriteResponseParser.confirmed("""{"responseContext":{}}""")
        YouTubeFavoriteResponseParser.confirmed("""{"actionResult":{"status":"STATUS_SUCCEEDED"}}""")
        assertFailure(AccountFailure.INVALID_RESPONSE, "{}")
        assertFailure(AccountFailure.INVALID_RESPONSE, "<html>Login</html>")
        assertFailure(AccountFailure.ACCESS_DENIED, """{"responseContext":{},"error":{"code":403}}""")
        assertFailure(AccountFailure.ACCESS_DENIED, """{"responseContext":{},"actionResult":{"status":"STATUS_FAILED"}}""")
    }

    @Test fun nextSelectsALyricsTabByEndpointAndIgnoresRelatedBrowseIds() {
        val source = """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{
            "tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[
                {"tabRenderer":{"title":"Related","endpoint":{"browseEndpoint":{"browseId":"MPTRrelated"}}}},
                {"tabRenderer":{"title":"Letras","endpoint":{"browseEndpoint":{"browseId":"MPLYt_abc-123"}}}}
            ]}}}}}"""
        assertEquals("MPLYt_abc-123", YouTubeAccountLyricsParser.lyricsBrowseId(source))
        assertNull(YouTubeAccountLyricsParser.lyricsBrowseId("""{"tabRenderer":{"title":"Lyrics"}}"""))
    }

    @Test fun plainLyricsPreserveEveryRunAndTimedLyricsHaveATextFallback() {
        val plain = """{"contents":{"sectionListRenderer":{"contents":[{"musicDescriptionShelfRenderer":{
            "description":{"runs":[{"text":"First line\n"},{"text":"Second line"}]},
            "footer":{"runs":[{"text":"Source: provider"}]}}}]}}}"""
        assertEquals("First line\nSecond line", YouTubeAccountLyricsParser.lyricsText(plain))
        val timed = """{"contents":{"musicLyricsRenderer":{"lyricsData":{"timedLyricsData":[
            {"lyricLine":"First line","cueRange":{"startTimeMilliseconds":0}},
            {"lyricLine":"Second line","cueRange":{"startTimeMilliseconds":4000}}
        ]}}}}"""
        assertEquals("First line\nSecond line", YouTubeAccountLyricsParser.lyricsText(timed))
        assertNull(YouTubeAccountLyricsParser.lyricsText("{}"))
    }

    private fun assertFailure(expected: AccountFailure, json: String) {
        try { YouTubeFavoriteResponseParser.confirmed(json); fail("Expected failure") }
        catch (failure: AccountAccessException) { assertEquals(expected, failure.failure) }
    }
}
