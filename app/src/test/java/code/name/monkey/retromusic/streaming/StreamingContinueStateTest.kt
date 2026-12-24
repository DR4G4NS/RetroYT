package code.name.monkey.retromusic.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamingContinueStateTest {
    private val first = track(1)
    private val selected = track(2)
    private val recent = track(3)
    private val saved = StreamingPlaybackSnapshot(listOf(first, selected), index = 1, positionMs = 45_000L)

    @Test fun activeSessionUsesTheActualTrackInsteadOfAnOlderCheckpointOrHistory() {
        val result = state(current = first)
        assertEquals(StreamingContinueState.Mode.CURRENT, result.mode)
        assertEquals(first, result.track)
    }

    @Test fun heldSessionUsesItsSelectedTrackAndResumesRatherThanReplacingItsQueueWithHistory() {
        val result = state(held = true)
        assertEquals(StreamingContinueState.Mode.RESUME, result.mode)
        assertEquals(selected, result.track)
        assertEquals(listOf(first, selected), saved.tracks)
        assertEquals(45_000L, saved.positionMs)
    }

    @Test fun disconnectedAndRestoringControllersBothKeepTheSavedSelectionAndResumeGate() {
        for (connected in listOf(false, true)) {
            val result = state(connected = connected, ready = false)
            assertEquals(StreamingContinueState.Mode.RESUME, result.mode)
            assertEquals(selected, result.track)
        }
    }

    @Test fun restoringWithOnlyHistoryWaitsBeforeDecidingToReplaceTheQueue() {
        val result = StreamingContinueState.from(null, true, false, false,
            StreamingPlaybackSnapshot(), recent)
        assertEquals(StreamingContinueState.Mode.LOADING, result.mode)
        assertEquals(recent, result.track)
        val ready = StreamingContinueState.from(null, true, true, false,
            StreamingPlaybackSnapshot(), recent)
        assertEquals(StreamingContinueState.Mode.REPLAY, ready.mode)
    }

    @Test fun heldSessionResumesEvenBeforeItsMetadataCheckpointArrives() {
        val result = StreamingContinueState.from(null, true, true, true,
            StreamingPlaybackSnapshot(), recent)
        assertEquals(StreamingContinueState.Mode.RESUME, result.mode)
        assertEquals(recent, result.track)
    }

    @Test fun explicitClearIgnoresTheStaleDiskQueueAndReplaysOnlyHistory() {
        val result = state(ready = true, held = false)
        assertEquals(StreamingContinueState.Mode.REPLAY, result.mode)
        assertEquals(recent, result.track)
    }

    @Test fun noMetadataDistinguishesLoadingFromAnEmptyReadySession() {
        val loading = StreamingContinueState.from(null, true, false, false,
            StreamingPlaybackSnapshot(), null)
        val empty = StreamingContinueState.from(null, true, true, false, saved, null)
        assertEquals(StreamingContinueState.Mode.LOADING, loading.mode)
        assertEquals(StreamingContinueState.Mode.NONE, empty.mode)
        assertNull(loading.track)
        assertNull(empty.track)
    }

    private fun state(current: StreamingTrack? = null, connected: Boolean = true,
        ready: Boolean = true, held: Boolean = false) =
        StreamingContinueState.from(current, connected, ready, held, saved, recent)

    private fun track(index: Int) = StreamingTrack("%011d".format(index), "Song $index", "Artist", 90_000, null)
}
