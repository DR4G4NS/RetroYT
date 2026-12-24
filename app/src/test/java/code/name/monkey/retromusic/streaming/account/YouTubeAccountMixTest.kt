package code.name.monkey.retromusic.streaming.account

import code.name.monkey.retromusic.streaming.StreamingQueueFeed
import code.name.monkey.retromusic.streaming.StreamingLibraryCodec
import code.name.monkey.retromusic.streaming.StreamingLibrarySnapshot
import code.name.monkey.retromusic.streaming.StreamingPlaybackSnapshot
import code.name.monkey.retromusic.streaming.StreamingTrack
import com.google.gson.JsonParser
import com.google.gson.JsonObject
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class YouTubeAccountMixTest {
    private val seed = "00000000001"
    private fun row(id: String, index: Int, extra: String = "") = """{"playlistPanelVideoRenderer":{
      "videoId":"$id","title":{"simpleText":"Song $id"},"shortBylineText":{"simpleText":"Artist"},
      "navigationEndpoint":{"watchEndpoint":{"videoId":"$id","playlistId":"RD$seed","index":$index,"params":"mix_params"}}$extra}}"""
    private fun response(rows: String, current: Int = 0, client: String = "singleColumnWatchNextResults") =
        """{"contents":{"$client":{"playlist":{"playlist":{"playlistId":"RD$seed","currentIndex":$current,"contents":[$rows]}}}}}"""

    @Test fun anyValidSeedUsesYoutubeMixAndLocaleWithoutAccountCredentialsInBody() {
        for (id in listOf(seed, "M7lc1UVf-VE", "dQw4w9WgXcQ")) {
            val body = JsonParser.parseString(YouTubeAccountMix.body(id, null, Locale.forLanguageTag("es-MX"))).asJsonObject
            assertEquals("RD$id", body["playlistId"].asString)
            assertEquals(id, body["videoId"].asString)
            val client = body.getAsJsonObject("context").getAsJsonObject("client")
            assertEquals("TVHTML5", client["clientName"].asString)
            assertEquals("MX", client["gl"].asString)
            assertFalse(body.has("isAudioOnly"))
            assertFalse(body.toString().contains("RDAMVM"))
        }
    }

    @Test fun accountMixKeepsSameArtistAndAlternativeVersionsInProviderOrder() {
        val page = YouTubeAccountMix.parse(response(listOf(row(seed, 0), row("00000000002", 1),
            row("00000000003", 2)).joinToString(",")), seed)
        assertEquals(listOf("00000000002", "00000000003"), page.tracks.map { it.id })
        assertEquals(YouTubeMixCursor("RD$seed", "00000000003", 2, "mix_params"), page.next)
        val nextBody = JsonParser.parseString(YouTubeAccountMix.body(seed, page.next)).asJsonObject
        assertEquals("RD$seed", nextBody["playlistId"].asString)
        assertEquals("00000000003", nextBody["videoId"].asString)
        assertEquals(2, nextBody["playlistIndex"].asInt)
    }

    @Test fun paginationDropsPreviousPrefixAndSkipsUnavailableRows() {
        val rows = listOf(row(seed, 0), row("00000000002", 1),
            row("00000000003", 2, ",\"isPlayable\":false"), row("00000000004", 3))
        for (client in listOf("singleColumnWatchNextResults", "twoColumnWatchNextResults")) {
            val page = YouTubeAccountMix.parse(response(rows.joinToString(","), 1, client), seed)
            assertEquals(listOf("00000000004"), page.tracks.map { it.id })
            assertEquals(3, page.next!!.index)
        }
    }

    @Test fun cursorIsBoundedValidatedAndPersistedWithAnAccount() {
        val cursor = YouTubeMixCursor("RD$seed", "00000000002", 1, "params")
        assertEquals(cursor, YouTubeMixCursor.decode(cursor.encode()))
        assertNull(YouTubeMixCursor.decode("ytmix:invalid"))
        assertNull(YouTubeMixCursor.decode("ytmix:" + "a".repeat(9000)))
        assertNull(cursor.copy(playlistId = "https://example.com").validated())
        assertNull(cursor.copy(index = -1).validated())
        val feed = StreamingQueueFeed.autoplay(seed)!!.copy(nextPageToken = cursor.encode(), accountKey = "a".repeat(64))
        assertNotNull(feed.validated())
        assertNull(feed.copy(accountKey = null).validated())
        assertNull(feed.copy(accountKey = "email").validated())
        val snapshot = StreamingLibrarySnapshot(playback = StreamingPlaybackSnapshot(
            tracks = listOf(StreamingTrack(seed, "Song", "Artist", 1000, null)), queueFeed = feed))
        // The feed validator is also used when restoring a serialized playback queue.
        assertEquals(feed, feed.validated())
        assertEquals(feed, StreamingLibraryCodec.decode(StreamingLibraryCodec.encode(snapshot))!!.playback.queueFeed)
    }

    @Test fun recommendationSidebarsCannotContaminateTheMix() {
        try {
            YouTubeAccountMix.parse("""{"contents":{"twoColumnWatchNextResults":{"secondaryResults":{"contents":[${row(seed, 0)}]}}}}""", seed)
            fail("A related-video shelf is not a personal mix")
        } catch (error: AccountAccessException) { assertEquals(AccountFailure.INVALID_RESPONSE, error.failure) }
    }

    @Test fun tvMixUsesOnlyItsQueueShelfAndGlobalIndicesAcrossPages() {
        fun tile(id: String, index: Int, playlist: String = "RD$seed") = """{"tileRenderer":{
          "metadata":{"tileMetadataRenderer":{"title":{"simpleText":"Song $index"},
            "lines":[{"lineRenderer":{"items":[{"lineItemRenderer":{"text":{"simpleText":"Artist"}}}]}}]}},
          "onSelectCommand":{"watchEndpoint":{"videoId":"$id","playlistId":"$playlist","index":$index,"params":"OAE%3D"}}
        }}"""
        val rows = listOf(tile("00000000002", 48), tile("00000000003", 49),
            tile("00000000004", 50), tile("00000000005", 51, "RDunrelated"), tile("00000000006", 52))
        val response = """{"contents":{"singleColumnWatchNextResults":{
          "playlist":{"playlist":{"playlistId":"RD$seed","currentIndex":49,"localCurrentIndex":1}},
          "pivot":{"sectionListRenderer":{"contents":[{"shelfRenderer":{"content":{
            "horizontalListRenderer":{"items":[${rows.joinToString(",")}]}
          }}}]}}
        }}}"""
        val page = YouTubeAccountMix.parse(response, seed)
        assertEquals(listOf("00000000004", "00000000006"), page.tracks.map { it.id })
        assertEquals(listOf("Artist", "Artist"), page.tracks.map { it.artist })
        assertEquals(52, page.next!!.index)
        assertEquals("OAE%3D", page.next!!.params)
        val withContinuation = response.replace("\"items\":[{\"tileRenderer\"", "\"continuations\":[{\"nextRadioContinuationData\":{\"continuation\":\"first-native-page\"}}],\"items\":[{\"tileRenderer\"")
        assertEquals("first-native-page", YouTubeAccountMix.parse(withContinuation, seed).next!!.continuation)
        val withoutTileIndices = response.replace(Regex(",\"index\":\\d+"), "")
        val inferred = YouTubeAccountMix.parse(withoutTileIndices, seed)
        assertEquals(page.tracks, inferred.tracks)
        assertEquals(page.next, inferred.next)
        val nativeList = JsonParser.parseString("""{"items":[${tile("00000000007", 53)},${tile("00000000008", 54)}],
          "continuations":[{"nextRadioContinuationData":{"continuation":"next-native-page"}}]}""").asJsonObject
        val nativeResponse = JsonObject().apply {
            add("continuationContents", JsonObject().apply { add("horizontalListContinuation", nativeList) })
        }
        val native = YouTubeAccountMix.parse(nativeResponse.toString(), seed, page.next)
        assertEquals(listOf("00000000007", "00000000008"), native.tracks.map { it.id })
        assertEquals("next-native-page", native.next!!.continuation)
        assertEquals(native.next, YouTubeMixCursor.decode(native.next!!.encode()))
        val nativeBody = JsonParser.parseString(YouTubeAccountMix.body(seed, native.next)).asJsonObject
        assertEquals("next-native-page", nativeBody["continuation"].asString)
        assertFalse(nativeBody.has("videoId"))
        assertFalse(nativeBody.has("playlistIndex"))
    }

    @Test fun oversizedOrDeepResponsesAreRejected() {
        for (payload in listOf(" ".repeat(8 * 1024 * 1024 + 1), "[".repeat(70))) {
            try { YouTubeAccountMix.parse(payload, seed); fail("Expected bounded parsing") }
            catch (error: AccountAccessException) { assertEquals(AccountFailure.INVALID_RESPONSE, error.failure) }
        }
    }
}
