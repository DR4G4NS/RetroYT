package code.name.monkey.retromusic.streaming

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamingSourceQualityTest {
    @Test fun seekOrRetryKeepsTheRenditionWhoseByteOffsetsWereParsed() {
        val source = StreamingSourceQuality()
        assertEquals(StreamingQuality.MAXIMUM, source.forItem("abcdefghijk", StreamingQuality.MAXIMUM))
        assertEquals(StreamingQuality.MAXIMUM, source.forItem("abcdefghijk", StreamingQuality.DATA_SAVER))
        assertEquals(StreamingQuality.MAXIMUM, source.forItem("abcdefghijk", StreamingQuality.HIGH))
    }

    @Test fun newlyLoadedSongUsesTheCurrentNetworkTier() {
        val source = StreamingSourceQuality()
        source.forItem("abcdefghijk", StreamingQuality.MAXIMUM)
        assertEquals(StreamingQuality.DATA_SAVER, source.forItem("bcdefghijkl", StreamingQuality.DATA_SAVER))
    }

    @Test fun explicitQualityChangeRecreatesTheSourceAndCanSelectANewRendition() {
        StreamingSourceQuality().forItem("abcdefghijk", StreamingQuality.MAXIMUM)
        assertEquals(StreamingQuality.HIGH,
            StreamingSourceQuality().forItem("abcdefghijk", StreamingQuality.HIGH))
    }
}
