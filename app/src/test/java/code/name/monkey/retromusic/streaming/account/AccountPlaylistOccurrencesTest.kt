package code.name.monkey.retromusic.streaming.account

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountPlaylistOccurrencesTest {
    @Test fun repeatedPlaylistRowsSurviveBothPagesWithoutReadingTheSecondaryShelf() {
        val first = YouTubeMusicLibraryParser.parseTracks("""{"contents":{"sectionListRenderer":{"contents":[
            {"musicShelfRenderer":{"contents":[${row("00000000099", "Recommendation")}] }},
            {"musicPlaylistShelfRenderer":{"contents":[${row(id, "First occurrence")},${row(id, "Second occurrence")}],
                "continuations":[{"nextContinuationData":{"continuation":"PAGE_TWO"}}]}}
        ]}}}""")
        val second = YouTubeMusicLibraryParser.parseTracks("""{"continuationContents":{
            "musicPlaylistShelfContinuation":{"contents":[${row(id, "Third occurrence")},${row("00000000002", "Next song")}]}
        }}""")
        assertEquals("PAGE_TWO", first.nextPageToken)
        assertEquals(listOf(id, id, id, "00000000002"), (first.tracks + second.tracks).map { it.id })
        assertEquals(listOf("First occurrence", "Second occurrence", "Third occurrence", "Next song"),
            (first.tracks + second.tracks).map { it.title })
    }

    @Test fun aggregatedRecommendationsStillDeduplicateRepeatedRecordings() {
        val rows = listOf(row(id, "Song"), row(id, "Same recommendation")).map(JsonParser::parseString)
        val result = YouTubeMusicLibraryParser.parseTrackRows(rows, recommendations = true)
        assertEquals(1, result.tracks.size)
        assertEquals("Song", result.tracks.single().title)
    }

    private fun row(videoId: String, title: String) = """{"musicTwoColumnItemRenderer":{
        "title":{"runs":[{"text":"$title"}]},
        "navigationEndpoint":{"watchEndpoint":{"videoId":"$videoId"}},
        "subtitle":{"runs":[{"text":"Artist"},{"text":" • "},{"text":"3:00"}]}
    }}"""

    private val id = "00000000001"
}
