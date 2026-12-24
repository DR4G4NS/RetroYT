package code.name.monkey.retromusic.streaming.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamingDownloadRateTest {
    @Test fun resumeOffsetDoesNotCountAsDownloadedSpeed() {
        val meter = StreamingDownloadRate()
        assertEquals(0L, meter.update("download", 10_000_000, 1_000_000_000))
        assertEquals(1_000_000L, meter.update("download", 11_000_000, 2_000_000_000))
    }

    @Test fun stageAndRepresentationChangesResetRate() {
        val meter = StreamingDownloadRate()
        meter.update("download", 0, 1_000_000_000)
        meter.update("download", 1_000_000, 2_000_000_000)
        assertEquals(0L, meter.update("audio", 3_000_000, 3_000_000_000))
        assertEquals(0L, meter.update("audio", 0, 4_000_000_000))
        assertEquals(1_000_000L, meter.update("audio", 1_000_000, 5_000_000_000))
    }

    @Test fun aggregateTracksOnlyExposeTotalOnceBothSizesAreKnown() {
        val parts = StreamingDownloadParts(2)
        assertEquals(5L to -1L, parts.update(0, 5, 10))
        assertEquals(8L to 16L, parts.update(1, 3, 6))
        assertEquals(13L to 16L, parts.update(0, 10, 10))
        assertEquals(16L to 16L, parts.update(1, 6, 6))
    }

    @Test fun estimatedMp3SizeUsesOutputRateAndRejectsUnknownDuration() {
        val choice = StreamingDownloadChoice("mp3-320", "audio-140", "audio/mpeg", "mp3",
            bitrateKbps = 128, mp3BitrateKbps = 320)
        assertEquals(7_200_000L, StreamingDownloadFiles.estimatedBytes(180_000, choice))
        assertNull(StreamingDownloadFiles.estimatedBytes(0, choice))
        assertNull(StreamingDownloadFiles.estimatedBytes(Long.MAX_VALUE, choice))
        assertEquals("Download/retroDownloads", StreamingDownloadFiles.RELATIVE_PATH)
    }
}
