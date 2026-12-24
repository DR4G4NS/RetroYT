package code.name.monkey.retromusic.streaming.jam

import org.junit.Assert.assertEquals
import org.junit.Test

class JamSheetInsetsTest {
    @Test fun resizedWindowDoesNotReserveTheKeyboardTwice() {
        assertEquals(0, JamSheetInsets.bottomPadding(460, 460, 340, 24))
    }

    @Test fun edgeToEdgeWindowReservesOnlyTheOverlappingArea() {
        assertEquals(340, JamSheetInsets.bottomPadding(800, 460, 340, 24))
        assertEquals(140, JamSheetInsets.bottomPadding(600, 460, 340, 24))
        assertEquals(0, JamSheetInsets.bottomPadding(440, 460, 340, 24))
    }

    @Test fun closingKeyboardRestoresNavigationSpaceWithoutAccumulation() {
        repeat(10) {
            assertEquals(340, JamSheetInsets.bottomPadding(800, 460, 340, 24))
            assertEquals(24, JamSheetInsets.bottomPadding(800, 776, 0, 24))
        }
    }
}
