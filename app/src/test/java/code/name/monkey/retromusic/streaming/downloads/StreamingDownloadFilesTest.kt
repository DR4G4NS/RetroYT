package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.streaming.StreamingTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingDownloadFilesTest {
    @Test fun `range resume validates complete and unsatisfied Content-Range headers`() {
        assertEquals(100L, StreamingDownloadFiles.rangeStart("bytes 100-199/200"))
        assertEquals(200L, StreamingDownloadFiles.rangeTotal("bytes 100-199/200"))
        assertEquals(200L, StreamingDownloadFiles.rangeTotal("bytes */200"))
        assertNull(StreamingDownloadFiles.rangeStart("bytes */200"))
        assertNull(StreamingDownloadFiles.rangeStart("bytes 200-100/300"))
        assertNull(StreamingDownloadFiles.rangeTotal("bytes 100-200/200"))
        assertNull(StreamingDownloadFiles.rangeTotal("invalid/200"))
        assertEquals(100L, StreamingDownloadFiles.rangeStart("bytes 100-199/*"))
        assertNull(StreamingDownloadFiles.rangeTotal("bytes 100-199/*"))
    }

    @Test fun `media names stay inside destination and retain genuine output extension`() {
        val track = StreamingTrack("abcdefghijk", "../../A:B\\C?*\n<song>", "Artist", 60_000, null)
        val name = StreamingDownloadFiles.filename(track,
            StreamingDownloadChoice("mp3-320", "audio-140", "audio/mpeg", "mp3", mp3BitrateKbps = 320))
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.contains('\n'))
        assertTrue(name.endsWith("[abcdefghijk] mp3-320.mp3"))
        assertEquals("[02:03.45]", StreamingDownloadFiles.lrcTimestamp(123_456))
        assertEquals("[00:00.00]", StreamingDownloadFiles.lrcTimestamp(-10))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `reject output extensions that could misrepresent the container or escape folders`() {
        StreamingDownloadFiles.filename(StreamingTrack("abcdefghijk", "Song", "Artist", 0, null),
            StreamingDownloadChoice("source", "audio-140", "audio/mp4", "../mp3"))
    }

    @Test fun `multibyte titles reserve UTF8 bytes for legacy collision suffixes and preserve recording identity`() {
        for (title in listOf("音".repeat(120), "😀".repeat(100), "É".repeat(160))) {
            val track = StreamingTrack("abcdefghijk", title, "Artist", 60_000, null)
            val choice = StreamingDownloadChoice("video-" + "x".repeat(29), "video-137", "video/mp4", "mp4", isVideo = true)
            val name = StreamingDownloadFiles.filename(track, choice)
            val collision = StreamingDownloadFiles.legacyCollisionName(name, "12345678-1234-1234-1234-123456789abc", Int.MAX_VALUE)
            assertTrue(name.toByteArray(Charsets.UTF_8).size <= 205)
            assertTrue(collision.toByteArray(Charsets.UTF_8).size <= 255)
            assertTrue(collision.contains("[abcdefghijk] ${choice.id}"))
            assertTrue(collision.endsWith("-2147483647].mp4"))
            assertFalse(collision.contains('\uFFFD'))
            assertEquals(collision, collision.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
            assertEquals(title, track.title)
        }
    }

    @Test fun `UTF8 truncation never leaves half a supplementary character`() {
        assertEquals("a", StreamingDownloadFiles.utf8Prefix("a😀b", 4))
        assertEquals("a😀", StreamingDownloadFiles.utf8Prefix("a😀b", 5))
        assertEquals("a_", StreamingDownloadFiles.utf8Prefix("a\uD83D", 2))
    }
}
