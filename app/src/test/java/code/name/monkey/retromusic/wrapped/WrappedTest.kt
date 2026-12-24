package code.name.monkey.retromusic.wrapped

import code.name.monkey.retromusic.db.ListeningDay
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class WrappedTest {
    @Test fun appearsThroughoutDecemberEveryYear() {
        for (year in 2024..2030) {
            assertFalse(isWrappedSeason(LocalDate.of(year, 11, 30)))
            assertTrue(isWrappedSeason(LocalDate.of(year, 12, 1)))
            assertTrue(isWrappedSeason(LocalDate.of(year, 12, 31)))
            assertFalse(isWrappedSeason(LocalDate.of(year + 1, 1, 1)))
        }
    }

    @Test fun rankingsMergeRepeatedRecordingsAndCountConsecutiveCalendarDays() {
        fun day(date: String, track: String, artist: String, plays: Int) =
            ListeningDay("yt", date, track, track, artist, 0L, plays)
        val story = summarize(2024, listOf(
            day("2024-12-13", "b", "Sia", 2),
            day("2024-03-01", "c", "sia", 4),
            day("2024-02-29", "b", "SIA", 3),
            day("2024-02-29", "d", "", 1),
            day("2024-02-28", "a", "Someone", 5).copy(partial = true)
        ))!!
        assertEquals(15, story.plays)
        assertEquals(4, story.tracks)
        assertEquals(2, story.artists)
        assertEquals(4, story.days)
        assertEquals(3, story.streak)
        assertEquals(2, story.peakMonth)
        assertEquals(9, story.topArtists.first().plays)
        assertEquals(listOf("b", "a", "c", "d"), story.topTracks.map { it.id })
        assertTrue(story.partial)
    }

    @Test fun noMadeUpRankingsForAnEmptyHistoryOrUnknownArtist() {
        assertNull(summarize(2026, emptyList()))
        val story = summarize(2026, listOf(ListeningDay("local", "2026-12-01", "2", "Song", "<unknown>", 3L)))!!
        assertEquals(0, story.artists)
        assertEquals(listOf(Chapter.INTRO, Chapter.TOTAL, Chapter.CALENDAR, Chapter.SONG, Chapter.POSTER), story.chapters())
    }
}
