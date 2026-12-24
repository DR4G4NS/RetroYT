package code.name.monkey.retromusic.streaming

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
@OptIn(UnstableApi::class)
class StreamingLoadControlTest {
    @Test fun reachingTheWifiCapFromActiveLoadingUnblocksNativePreload() {
        val control = StreamingLoadControl { streamingBufferProfile(false, false) }
        val player = PlayerId.UNSET
        val period = MediaSource.MediaPeriodId(Any())
        fun parameters(us: Long, speed: Float = 1f) = LoadControl.Parameters(player, Timeline.EMPTY, period,
            0, us, speed, true, false, C.TIME_UNSET, C.TIME_UNSET)
        control.onPrepared(player)
        try {
            assertTrue(control.shouldContinueLoading(parameters(10_000_000)))
            assertFalse(control.shouldContinuePreloading(Timeline.EMPTY, period, 0))
            assertFalse(control.shouldContinueLoading(parameters(90_000_000)))
            assertTrue(control.shouldContinuePreloading(Timeline.EMPTY, period, 0))
            assertTrue(control.shouldContinueLoading(parameters(5_000_000, 0.5f)))
            assertFalse(control.shouldContinueLoading(parameters(45_000_000, 0.5f)))
            assertTrue(control.shouldContinuePreloading(Timeline.EMPTY, period, 0))
        } finally { control.onReleased(player) }
    }
}
