package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.streaming.StreamingDownloadFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StreamingDownloadOptionsTest {
    @Test fun `quality menu has one MP4 option per resolution and retains lowest through maximum`() {
        val formats = listOf(audio("m4a", 128), audio("webm", 160),
            video("144", 144, 80), video("240", 240, 150),
            video("360-progressive", 360, 1200), video("360-adaptive", 360, 1250, mux = true),
            video("480", 480, 1600, mux = true), video("720", 720, 2500, mux = true),
            video("1080", 1080, 5000, mux = true),
            video("webm-2160", 2160, 9000, mux = true).copy(mimeType = "video/webm", extension = "webm"))
        val chosen = selectStreamingDownloadFormats(formats)
        val videos = chosen.filter { it.hasVideo }
        assertEquals(listOf(144, 240, 360, 480, 720, 1080), videos.map { it.height })
        assertEquals("360-progressive", videos.single { it.height == 360 }.id)
        assertEquals(formats.take(2), chosen.filterNot { it.hasVideo })
        assertFalse(videos.any { it.mimeType != "video/mp4" })
    }

    @Test fun `clearly better adaptive quality wins but unknown quality prefers progressive`() {
        val chosen = selectStreamingDownloadFormats(listOf(
            video("360-progressive", 360, 900), video("360-adaptive", 360, 1300, mux = true),
            video("720-adaptive", 720, 0, mux = true), video("720-progressive", 720, 0)))
        assertEquals(listOf("360-adaptive", "720-progressive"), chosen.map { it.id })
    }

    @Test fun `preserve genuinely different frame rates while removing duplicates within each rate`() {
        val chosen = selectStreamingDownloadFormats(listOf(
            video("720-progressive-30", 720, 2300), video("720-adaptive-30", 720, 2400, mux = true),
            video("720-adaptive-60", 720, 4300, mux = true).copy(fps = 60)))
        assertEquals(listOf("720-progressive-30", "720-adaptive-60"), chosen.map { it.id })
        assertEquals(listOf(30, 60), chosen.map { it.fps })
    }

    private fun audio(extension: String, bitrate: Int) = StreamingDownloadFormat("audio-$extension", "source",
        if (extension == "m4a") "audio/mp4" else "audio/webm", extension, bitrate)

    private fun video(id: String, height: Int, bitrate: Int, mux: Boolean = false) = StreamingDownloadFormat(
        id, "source", "video/mp4", "mp4", bitrate, height, hasVideo = true,
        audioUrl = if (mux) "audio-source" else null, audioMimeType = if (mux) "audio/mp4" else null, fps = 30)
}
