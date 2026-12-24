package code.name.monkey.retromusic.streaming.account

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder

class YouTubeMusicResponseProjectionTest {
    @Test fun nativeSectionAndActionCursorsSurviveThePlaylistProjection() {
        val response = """{"contents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{
            "contents":[{"elementRenderer":{"newElement":{}}}]}}]}},"frameworkUpdates":{"large":true}}"""
        val projected = project(response, YouTubeMusicResponseProjection.tracksFields)
        assertTrue(projected.contains("elementRenderer"))
        assertFalse(projected.contains("frameworkUpdates"))
    }
    @Test fun serverProjectionPreservesLibraryGridAndPlaylistLinksInsideTitleRuns() {
        val response = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{
            "selected":true,"content":{"sectionListRenderer":{"contents":[{"gridRenderer":{"items":[
                {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Evening songs",
                    "navigationEndpoint":{"browseEndpoint":{"browseId":"VLPL_evening"}}}]},
                    "subtitle":{"runs":[{"text":"12 songs"}]},"menu":{"privateData":"omit"}}}
            ],"continuations":[{"nextContinuationData":{"continuation":"next-grid-page"}}]}}]}}
        }}]}}}"""
        val page = YouTubeMusicLibraryParser.parse(project(response))
        assertEquals("PL_evening", page.playlists.single().id)
        assertEquals("Evening songs", page.playlists.single().title)
        assertEquals(12, page.playlists.single().itemCount)
        assertEquals("next-grid-page", page.nextPageToken)
        assertFalse(project(response).contains("privateData"))

        val continuation = """{"continuationContents":{"gridContinuation":{"items":[
            {"musicTwoRowItemRenderer":{"title":{"simpleText":"Next list"},
                "navigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"PL_next"}}}}
        ]}}}"""
        assertEquals("PL_next", YouTubeMusicLibraryParser.parse(project(continuation)).playlists.single().id)
    }

    @Test fun serverProjectionPreservesVideoLinksAndEmbeddedContinuationCommands() {
        val response = """{"contents":{"twoColumnBrowseResultsRenderer":{"secondaryContents":{
            "sectionListRenderer":{"contents":[{"musicPlaylistShelfRenderer":{"contents":[
                {"musicResponsiveListItemRenderer":{"flexColumns":[
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song title",
                        "navigationEndpoint":{"watchEndpoint":{"videoId":"00000000001"}}}]}}},
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
                ]}},
                {"continuationItemRenderer":{"continuationEndpoint":{"commandExecutorCommand":{"commands":[
                    {"continuationCommand":{"token":"next-song-page","request":"CONTINUATION_REQUEST_TYPE_BROWSE"}}
                ]}}}}
            ]}}]}
        }}}}"""
        val page = YouTubeMusicLibraryParser.parseTracks(project(response, YouTubeMusicResponseProjection.tracksFields))
        assertEquals("00000000001", page.tracks.single().id)
        assertEquals("Song title", page.tracks.single().title)
        assertEquals("Artist", page.tracks.single().artist)
        assertEquals("next-song-page", page.nextPageToken)
    }

    @Test fun operationMasksKeepRequestUrlsBounded() {
        for (mask in listOf(YouTubeMusicResponseProjection.playlistsFields, YouTubeMusicResponseProjection.tracksFields)) {
            assertTrue("Oversized YouTube field-selection URL", URLEncoder.encode(mask, "UTF-8").length < 16_000)
        }
    }

    /** Apply Google's parenthesized field selection to fixtures before testing the real parser. */
    private fun project(response: String, fields: String = YouTubeMusicResponseProjection.playlistsFields): String {
        val selection = FieldSelection(fields).read()
        fun select(value: JsonElement, fields: Map<String, Selection>): JsonElement = when {
            value.isJsonArray -> JsonArray().apply { value.asJsonArray.forEach { add(select(it, fields)) } }
            value.isJsonObject -> JsonObject().apply {
                fields.forEach { (key, child) -> value.asJsonObject.get(key)?.let {
                    add(key, if (child.fields == null) it else select(it, child.fields))
                } }
            }
            else -> value
        }
        return select(JsonParser.parseString(response), selection).toString()
    }

    private data class Selection(val fields: Map<String, Selection>?)
    private class FieldSelection(private val source: String) {
        private var position = 0
        fun read(): Map<String, Selection> {
            val fields = LinkedHashMap<String, Selection>()
            while (position < source.length && source[position] != ')') {
                val start = position
                while (position < source.length && source[position] !in "(),") position++
                val key = source.substring(start, position)
                check(key.isNotEmpty())
                val children = if (position < source.length && source[position] == '(') {
                    position++
                    read().also { check(source[position++] == ')') }
                } else null
                fields[key] = Selection(children)
                if (position < source.length && source[position] == ',') position++
            }
            return fields
        }
    }
}
