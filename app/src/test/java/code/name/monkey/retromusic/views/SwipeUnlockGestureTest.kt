package code.name.monkey.retromusic.views

import org.junit.Assert.*
import org.junit.Test

class SwipeUnlockGestureTest {
    private val gesture = SwipeUnlockGesture(8f)

    @Test fun upwardArtworkDragUnlocksAfterItsDistanceThreshold() {
        gesture.begin(120f, 300f)
        assertTrue(gesture.move(122f, 180f))
        assertEquals(120f, gesture.distance, 0.01f)
        assertTrue(gesture.shouldUnlock(100f))
    }

    @Test fun tapAndShortDragKeepTheScreenVisible() {
        gesture.begin(120f, 300f)
        assertFalse(gesture.move(121f, 297f))
        assertFalse(gesture.shouldUnlock(100f))
        assertTrue(gesture.move(122f, 260f))
        assertFalse(gesture.shouldUnlock(100f))
    }

    @Test fun horizontalSeekCannotBecomeUnlockWhenTheFingerLaterMovesUp() {
        gesture.begin(100f, 300f)
        assertFalse(gesture.move(160f, 296f))
        assertFalse(gesture.move(160f, 100f))
        assertFalse(gesture.shouldUnlock(100f))
    }

    @Test fun playbackControlGesturesRemainWithTheControl() {
        gesture.begin(100f, 300f, protectedControl = true)
        assertFalse(gesture.move(100f, 100f))
        assertFalse(gesture.shouldUnlock(100f))
    }

    @Test fun downwardAndDiagonalMovementDoNotDismiss() {
        gesture.begin(100f, 300f)
        assertFalse(gesture.move(100f, 330f))
        assertFalse(gesture.move(100f, 100f))
        gesture.begin(100f, 300f)
        assertFalse(gesture.move(180f, 200f))
        assertFalse(gesture.shouldUnlock(100f))
    }

    @Test fun cancelOrSecondPointerResetsAnAlreadyRecognizedDrag() {
        gesture.begin(100f, 300f)
        assertTrue(gesture.move(100f, 180f))
        gesture.cancel()
        assertFalse(gesture.isDragging)
        assertEquals(0f, gesture.distance, 0.01f)
        assertFalse(gesture.shouldUnlock(100f))
    }

    @Test fun returningBelowTheThresholdBeforeReleaseDoesNotUnlock() {
        gesture.begin(100f, 300f)
        assertTrue(gesture.move(100f, 100f))
        assertTrue(gesture.move(100f, 280f))
        assertFalse(gesture.shouldUnlock(100f))
    }

    @Test fun cancelledAttemptAllowsAFreshGesture() {
        gesture.begin(100f, 300f)
        gesture.cancel()
        gesture.begin(100f, 300f)
        assertTrue(gesture.move(100f, 180f))
        assertTrue(gesture.shouldUnlock(100f))
    }
}
