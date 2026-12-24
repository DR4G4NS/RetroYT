package code.name.monkey.retromusic.streaming.lyrics

import org.junit.Assert.*
import org.junit.Test

class LrcLibLyricsCodecTest {
    @Test fun parsesBothMetadataAndSearchResponsesWithoutReflectiveNulls() {
        val json = """{"id":1,"trackName":"Song","artistName":"Artist","duration":200,"instrumental":false,
            "plainLyrics":"Verse one\nVerse two","syncedLyrics":"[00:10.00]Verse one\n[00:20.00]Verse two"}"""
        val single = LrcLibLyricsCodec.decode(json).single()
        assertEquals("Song", single.title)
        assertEquals("Verse one\nVerse two", single.plainLyrics)
        assertEquals(listOf(single), LrcLibLyricsCodec.decode("[$json,null,{},123]"))
    }

    @Test fun missingIdentityAndMalformedNumericIdsAreRejected() {
        assertTrue(LrcLibLyricsCodec.decode("""[{"id":1,"trackName":"Song"},
            {"id":1.5,"trackName":"Song","artistName":"Artist"},
            {"id":"1","trackName":"Song","artistName":"Artist"},
            {"id":-1,"trackName":"Song","artistName":"Artist"}]""").isEmpty())
    }

    @Test fun malformedJsonBecomesAServiceFailure() {
        for (text in listOf("not json", "null", "123", "q".repeat(512 * 1024 + 1))) {
            try { LrcLibLyricsCodec.decode(text); fail("Expected service failure") }
            catch (failure: StreamingLyricsException) { assertEquals(StreamingLyricsFailure.SERVICE, failure.failure) }
        }
    }

    @Test fun retryAfterHonorsSecondsAndHttpDatesWithSafeDefaults() {
        assertEquals(120_000L, LrcLibLyricsProvider.retryDelayMillis("120", 0))
        assertEquals(60_000L, LrcLibLyricsProvider.retryDelayMillis(null, 0))
        assertEquals(60_000L, LrcLibLyricsProvider.retryDelayMillis("invalid", 0))
        assertEquals(120_000L, LrcLibLyricsProvider.retryDelayMillis("Thu, 01 Jan 1970 00:02:00 GMT", 0))
        assertEquals(0L, LrcLibLyricsProvider.retryDelayMillis("Thu, 01 Jan 1970 00:02:00 GMT", 180_000))
        assertTrue(LrcLibLyricsProvider.retryDelayMillis(Long.MAX_VALUE.toString(), 0) > 0)
    }
}
