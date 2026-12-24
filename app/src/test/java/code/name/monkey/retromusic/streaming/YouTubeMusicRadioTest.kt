package code.name.monkey.retromusic.streaming

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ParsingException

class YouTubeMusicRadioTest {
    private val seed = "00000000000"

    @Test fun musicRadioReadsSongsOfficialVideosAndIndependentMetalCovers() {
        val result = YouTubeMusicRadio.parse(page(listOf(
            row(seed, "Windfall", "TheFatRat", "ATV"),
            row("00000000001", "Monody", "TheFatRat", "ATV"),
            row("00000000002", "Faded", "Alan Walker", "OMV"),
            row("00000000003", "Windfall Metal Cover", "Independent musician", "UGC")
        )), seed)
        assertEquals(listOf("Monody", "Faded", "Windfall Metal Cover"), result.tracks.map { it.title })
        assertEquals(221_000L, result.tracks.last().durationMs)
        assertEquals("Independent musician", result.tracks.last().artist)
        assertEquals("https://i.ytimg.com/vi/00000000003/hq720.jpg", result.tracks.last().thumbnailUrl)
    }

    @Test fun musicRadioRejectsPodcastsUnknownEndpointTypesAndGamingReactions() {
        val result = YouTubeMusicRadio.parse(page(listOf(
            row("00000000001", "Windfall Fortnite Montage", "Gamer", "UGC"),
            row("00000000002", "Reaction to Windfall", "Reactor", "UGC"),
            row("00000000003", "Windfall interview", "Podcaster", "PODCAST_EPISODE"),
            row("00000000004", "Windfall metal cover", "Musician", "UGC"),
            row("00000000005", "Unclassified video", "Channel", "UNKNOWN")
        )), seed)
        assertEquals(listOf("00000000004"), result.tracks.map { it.id })
    }

    @Test fun continuationResponsesKeepTheirMusicCursorAndDoNotRepeatTheSeed() {
        val result = YouTubeMusicRadio.parse(page(listOf(row(seed, "Windfall", "TheFatRat", "ATV"),
            row("00000000001", "Monody", "TheFatRat", "ATV")), next = "radio-cursor", continuation = true), seed)
        assertEquals(listOf("00000000001"), result.tracks.map { it.id })
        assertEquals("radio-cursor", result.nextPageToken)
    }

    @Test fun wrappedCounterpartRowsKeepOnePlayablePrimaryRecording() {
        val primary = row("00000000001", "Never Gonna Give You Up", "Rick Astley", "OMV")
        val wrapper = JsonObject().apply { add("playlistPanelVideoWrapperRenderer", JsonObject().apply {
            add("primaryRenderer", primary)
            add("counterpart", row("00000000002", "Never Gonna Give You Up", "Rick Astley", "ATV"))
        }) }
        val result = YouTubeMusicRadio.parse(page(listOf(wrapper, primary)), seed)
        assertEquals(listOf("00000000001"), result.tracks.map { it.id })
    }

    @Test fun malformedMetadataAndUnplayableRowsCannotEnterTheQueue() {
        val hidden = row("00000000003", "Hidden", "Artist", "ATV").apply {
            getAsJsonObject("playlistPanelVideoRenderer").addProperty("isPlayable", false)
        }
        val invalid = row("invalid", "Missing id", "Artist", "ATV")
        val blank = row("00000000004", "", "Artist", "ATV")
        assertTrue(YouTubeMusicRadio.parse(page(listOf(hidden, invalid, blank)), seed).tracks.isEmpty())
    }

    @Test fun missingRadioRendererAndProviderErrorsRemainRecoverableFailures() {
        for (json in listOf("{}", "[]", "invalid", "{\"error\":{\"code\":400}}")) {
            try { YouTubeMusicRadio.parse(json, seed); fail("Accepted unusable radio response") }
            catch (_: ParsingException) { }
        }
    }

    @Test fun continuationCannotContainWhitespaceOrBecomeUnbounded() {
        for (cursor in listOf("bad cursor", "a".repeat(16_385)))
            assertNull(YouTubeMusicRadio.parse(page(emptyList(), cursor), seed).nextPageToken)
    }

    private fun row(id: String, title: String, artist: String, type: String): JsonObject = JsonObject().apply {
        add("playlistPanelVideoRenderer", JsonObject().apply {
            addProperty("videoId", id)
            add("title", text(title))
            add("shortBylineText", text(artist))
            add("lengthText", text("3:41"))
            add("navigationEndpoint", JsonObject().apply { add("watchEndpoint", JsonObject().apply {
                addProperty("videoId", id)
                add("watchEndpointMusicSupportedConfigs", JsonObject().apply {
                    add("watchEndpointMusicConfig", JsonObject().apply { addProperty("musicVideoType", "MUSIC_VIDEO_TYPE_$type") })
                })
            }) })
            add("thumbnail", JsonObject().apply { add("thumbnails", JsonArray().apply {
                add(image("https://i.ytimg.com/vi/$id/default.jpg", 120, 90))
                add(image("https://i.ytimg.com/vi/$id/hq720.jpg", 1280, 720))
            }) })
        })
    }

    private fun text(value: String) = JsonObject().apply { add("runs", JsonArray().apply {
        add(JsonObject().apply { addProperty("text", value) })
    }) }
    private fun image(url: String, width: Int, height: Int) = JsonObject().apply {
        addProperty("url", url); addProperty("width", width); addProperty("height", height)
    }
    private fun page(rows: List<JsonObject>, next: String? = null, continuation: Boolean = false): String {
        val panel = JsonObject().apply {
            add("contents", JsonArray().apply { rows.forEach(::add) })
            next?.let { add("continuations", JsonArray().apply {
                add(JsonObject().apply { add("nextRadioContinuationData", JsonObject().apply { addProperty("continuation", it) }) })
            }) }
        }
        return JsonObject().apply {
            if (continuation) add("continuationContents", JsonObject().apply { add("playlistPanelContinuation", panel) })
            else add("contents", JsonObject().apply { add("singleColumnMusicWatchNextResultsRenderer", JsonObject().apply {
                add("tabbedRenderer", JsonObject().apply { add("watchNextTabbedResultsRenderer", JsonObject().apply {
                    add("tabs", JsonArray().apply { add(JsonObject().apply { add("tabRenderer", JsonObject().apply {
                        add("content", JsonObject().apply { add("musicQueueRenderer", JsonObject().apply {
                            add("content", JsonObject().apply { add("playlistPanelRenderer", panel) })
                        }) })
                    }) }) })
                }) })
            }) })
        }.toString()
    }
}
