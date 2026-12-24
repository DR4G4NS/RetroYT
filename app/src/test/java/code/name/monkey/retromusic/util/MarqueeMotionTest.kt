package code.name.monkey.retromusic.util

import org.junit.Assert.assertEquals
import org.junit.Test

class MarqueeMotionTest {
    @Test fun incomingCopyContinuesThroughWrapWithoutReversingOrPausing() {
        val cycle = 420.0
        val before = 419.0
        val after = advanceMarqueeOffset(before, 50_000_000L, 30.0, cycle)
        // Before wrapping the incoming copy is at cycle - offset; afterwards it is
        // the first copy at -offset. Both positions belong to the same moving word.
        assertEquals(1.5, (cycle - before) - (-after), 0.000001)
    }

    @Test fun differentFrameCadencesTravelTheSameDistance() {
        var fastFrames = 125.0
        repeat(20) { fastFrames = advanceMarqueeOffset(fastFrames, 16_000_000L, 30.0, 420.0) }
        var slowFrames = 125.0
        repeat(10) { slowFrames = advanceMarqueeOffset(slowFrames, 32_000_000L, 30.0, 420.0) }
        assertEquals(fastFrames, slowFrames, 0.000001)
        assertEquals(134.6, fastFrames, 0.000001)
    }

    @Test fun unchangedDrawAndResizingDoNotRestartTheTitle() {
        assertEquals(125.0, advanceMarqueeOffset(125.0, 0L, 0.0, 420.0), 0.0)
        assertEquals(125.0, advanceMarqueeOffset(125.0, 0L, 0.0, 480.0), 0.0)
        assertEquals(5.0, advanceMarqueeOffset(425.0, 0L, 0.0, 420.0), 0.0)
    }

    @Test fun uiStallsAndInvalidClocksCannotJumpAcrossTheViewport() {
        assertEquals(128.0, advanceMarqueeOffset(125.0, 30_000_000_000L, 30.0, 420.0), 0.0)
        assertEquals(125.0, advanceMarqueeOffset(125.0, -1L, 30.0, 420.0), 0.0)
        assertEquals(0.0, advanceMarqueeOffset(125.0, 16_000_000L, 30.0, 0.0), 0.0)
    }
}
