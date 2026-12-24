package code.name.monkey.retromusic.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackProgressTest {
    @Test
    fun media3TimeUnsetDurationStaysUnknownInsteadOfNarrowingToOneMillisecond() {
        // androidx.media3.common.C.TIME_UNSET; keep this test independent of Android/Media3.
        val timeUnset = Long.MIN_VALUE + 1

        assertEquals(-1, PlaybackProgress.durationFromPlayer(timeUnset))
        assertFalse(PlaybackProgress.from(0, PlaybackProgress.durationFromPlayer(timeUnset)).canSeek)
    }

    @Test
    fun longPlayerValuesCannotOverflowIntoNegativeMilliseconds() {
        assertEquals(-1, PlaybackProgress.durationFromPlayer(-1L))
        assertEquals(0, PlaybackProgress.durationFromPlayer(0L))
        assertEquals(90_000, PlaybackProgress.durationFromPlayer(90_000L))
        assertEquals(Int.MAX_VALUE, PlaybackProgress.durationFromPlayer(Long.MAX_VALUE))
        assertEquals(0, PlaybackProgress.positionFromPlayer(Long.MIN_VALUE))
        assertEquals(0, PlaybackProgress.positionFromPlayer(-1L))
        assertEquals(90_000, PlaybackProgress.positionFromPlayer(90_000L))
        assertEquals(Int.MAX_VALUE, PlaybackProgress.positionFromPlayer(Long.MAX_VALUE))
    }

    @Test
    fun unknownDurationDuringDragClearsProgressAndKeepsMaterialRangeNonempty() {
        // The reported crash re-read -1 while handling a slider touch after preparation changed.
        val progress = PlaybackProgress.from(24_000, -1)

        assertEquals(0, progress.positionMillis)
        assertEquals(0, progress.durationMillis)
        assertEquals(1f, progress.sliderMaximum, 0f)
        assertFalse(progress.canSeek)
        assertEquals(0f, progress.positionMillis.toFloat().coerceIn(0f, progress.sliderMaximum), 0f)
        assertNull(PlaybackProgress.seekTarget(24_000f, -1))
    }

    @Test
    fun zeroDurationCannotBeSought() {
        val progress = PlaybackProgress.from(500, 0)

        assertFalse(progress.canSeek)
        assertEquals(0, progress.positionMillis)
        assertTrue(progress.sliderMaximum > 0f)
        assertNull(PlaybackProgress.seekTarget(0f, 0))
    }

    @Test
    fun preparedTrackClampsNegativeAndOvershootingPositions() {
        assertEquals(0, PlaybackProgress.from(-1, 60_000).positionMillis)
        assertEquals(60_000, PlaybackProgress.from(90_000, 60_000).positionMillis)
        assertEquals(12_500, PlaybackProgress.from(12_500, 60_000).positionMillis)
        assertTrue(PlaybackProgress.from(0, 60_000).canSeek)
    }

    @Test
    fun preparationAndTrackChangesAlwaysProduceAValidDisplayRange() {
        val durations = listOf(180_000, -1, 0, 1, 4_000, Int.MAX_VALUE, Int.MIN_VALUE)
        val positions = listOf(Int.MIN_VALUE, -1, 0, 1, 120_000, Int.MAX_VALUE)

        for (duration in durations) {
            for (position in positions) {
                val progress = PlaybackProgress.from(position, duration)
                assertTrue(progress.sliderMaximum.isFinite())
                assertTrue(progress.sliderMaximum > 0f)
                assertTrue(progress.positionMillis in 0..progress.durationMillis)
                assertTrue(progress.positionMillis.toFloat() in 0f..progress.sliderMaximum)
                assertEquals(duration > 0, progress.canSeek)
            }
        }
    }

    @Test
    fun seekTargetsClampToTheCurrentDuration() {
        assertEquals(0, PlaybackProgress.seekTarget(-20f, 90_000))
        assertEquals(90_000, PlaybackProgress.seekTarget(120_000f, 90_000))
        assertEquals(2_500, PlaybackProgress.seekTarget(2_500.9f, 90_000))
        assertEquals(Int.MAX_VALUE, PlaybackProgress.seekTarget(Float.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun nonfiniteSeekTargetsAreRejected() {
        for (position in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertNull(PlaybackProgress.seekTarget(position, 90_000))
        }
    }

    @Test
    fun seekingCannotStartWithAnUnknownOrZeroDuration() {
        val session = PlaybackSeekSession<String>()

        assertFalse(session.begin("track", -1))
        assertFalse(session.isSeeking)
        assertNull(session.finish(500f, "track", 90_000))
        assertFalse(session.begin("track", 0))
    }

    @Test
    fun releaseSeeksOnceAndUsesLatestDuration() {
        val session = PlaybackSeekSession<String>()
        assertTrue(session.begin("track", 90_000))

        assertEquals(20_000, session.finish(60_000f, "track", 20_000))
        assertFalse(session.isSeeking)
        assertNull(session.finish(60_000f, "track", 20_000))
    }

    @Test
    fun trackChangeDuringDragDoesNotSeekTheNewTrack() {
        val session = PlaybackSeekSession<String>()
        session.begin("first", 90_000)

        assertNull(session.finish(60_000f, "second", 180_000))
        assertFalse(session.isSeeking)
    }

    @Test
    fun repeatedSongAtAnotherQueuePositionIsADifferentSeekSession() {
        val session = PlaybackSeekSession<Pair<Long, Int>>()
        session.begin(42L to 0, 90_000)

        assertNull(session.finish(60_000f, 42L to 1, 90_000))
    }

    @Test
    fun playerBecomingUnpreparedDuringDragDiscardsTheSeek() {
        val session = PlaybackSeekSession<String>()
        session.begin("track", 90_000)

        assertNull(session.finish(60_000f, "track", -1))
        assertFalse(session.isSeeking)
    }

    @Test
    fun pauseOrViewDestructionCancelsTheSeek() {
        val session = PlaybackSeekSession<String>()
        session.begin("track", 90_000)
        session.cancel()

        assertNull(session.finish(60_000f, "track", 90_000))
        assertFalse(session.isSeeking)
    }
}
