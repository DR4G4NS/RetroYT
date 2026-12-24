package code.name.monkey.retromusic.activities

import org.junit.Assert.*
import org.junit.Test

class LockScreenUnlockStateTest {
    @Test fun unlockedDeviceNeedsNoAuthenticationRequest() {
        val state = LockScreenUnlockState()
        assertEquals(LockScreenUnlockState.Action.FINISH, state.request(false))
        assertFalse(state.isPending)
    }

    @Test fun repeatedSwipeTapOrBackWaitsForTheSameSystemRequest() {
        val state = LockScreenUnlockState()
        assertEquals(LockScreenUnlockState.Action.REQUEST_DISMISS, state.request(true))
        assertTrue(state.isPending)
        repeat(3) { assertEquals(LockScreenUnlockState.Action.WAIT, state.request(true)) }
    }

    @Test fun systemCancellationOrErrorAllowsRetry() {
        val state = LockScreenUnlockState()
        state.request(true)
        state.cancelled()
        assertFalse(state.isPending)
        assertEquals(LockScreenUnlockState.Action.REQUEST_DISMISS, state.request(true))
    }

    @Test fun systemUnlockWhileTheRequestIsPendingAllowsFinish() {
        val state = LockScreenUnlockState()
        state.request(true)
        assertEquals(LockScreenUnlockState.Action.FINISH, state.request(false))
    }
}
