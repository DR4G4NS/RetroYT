package code.name.monkey.retromusic.streaming.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingDownloadProgressTest {
    @Test fun fastConversionDoesNotPersistEveryMediaTimestamp() {
        val progress = StreamingDownloadProgress()
        assertTrue(progress.shouldPublish("encode", 0, 0))
        for (percent in 1..59) {
            assertFalse(progress.shouldPublish("encode", percent, percent * 10_000_000L))
        }
        assertTrue(progress.shouldPublish("encode", 60, 600_000_000L))
        assertFalse(progress.shouldPublish("encode", 61, 610_000_000L))
        assertTrue(progress.shouldPublish("encode", 100, 650_000_000L))
    }

    @Test fun stageChangesAreImmediateEvenWhenThePercentageDoesNotChange() {
        val progress = StreamingDownloadProgress()
        assertTrue(progress.shouldPublish("download", -1, 0))
        assertTrue(progress.shouldPublish("metadata", -1, 1))
        assertTrue(progress.shouldPublish("publish", -1, 2))
        assertFalse(progress.shouldPublish("publish", -1, 1_000_000_000L))
    }

    @Test fun unchangedProgressDoesNotRewriteTheDatabaseOrNotification() {
        val progress = StreamingDownloadProgress()
        assertTrue(progress.shouldPublish("download", 10, 0))
        assertFalse(progress.shouldPublish("download", 10, 2_000_000_000L))
        assertTrue(progress.shouldPublish("download", 11, 2_000_000_001L))
        assertTrue(progress.shouldPublish("download", 100, 2_000_000_002L))
        assertFalse(progress.shouldPublish("download", 100, 4_000_000_000L))
    }

    @Test fun largeDownloadsUpdateTransferredBytesBeforeTheNextWholePercent() {
        val progress = StreamingDownloadProgress()
        assertTrue(progress.shouldPublish("download", 10, 0, 10_000))
        assertFalse(progress.shouldPublish("download", 10, 100_000_000, 10_100))
        assertTrue(progress.shouldPublish("download", 10, 600_000_000, 10_200))
        assertFalse(progress.shouldPublish("download", 10, 700_000_000, 10_300))
        assertFalse(progress.shouldPublish("download", 10, 2_000_000_000, 10_200))
    }

    @Test fun unknownLengthDownloadsKeepUpdatingWithoutFloodingProgressStorage() {
        val progress = StreamingDownloadProgress()
        assertTrue(progress.shouldPublish("download", -1, 0, 0))
        assertFalse(progress.shouldPublish("download", -1, 100_000_000, 100))
        assertTrue(progress.shouldPublish("download", -1, 600_000_000, 600))
        assertTrue(progress.shouldPublish("download", -1, 1_200_000_000, 1_200))
        assertFalse(progress.shouldPublish("download", -1, 1_800_000_000, 1_200))
    }
}
