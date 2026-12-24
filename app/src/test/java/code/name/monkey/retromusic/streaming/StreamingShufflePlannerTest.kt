package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test

class StreamingShufflePlannerTest {
    private fun track(index: Int, artist: String) = StreamingTrack(
        index.toString().padStart(11, '0'), "Song $index", artist, 100_000, null)

    @Test fun smartOrderKeepsCurrentAndEveryQueueOccurrenceExactlyOnce() {
        val tracks = List(2_000) { track(it, "Artist ${it % 30}") }
        val order = StreamingShufflePlanner.order(tracks, 773, emptySet(), StreamingShuffleMode.SMART, 9)
        assertEquals(773, order.first())
        assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), tracks.size))
    }

    @Test fun sameSeedReproducesRandomAndSmartOrders() {
        val tracks = List(90) { track(it, "Artist ${it % 8}") }
        listOf(StreamingShuffleMode.RANDOM, StreamingShuffleMode.SMART).forEach { mode ->
            assertArrayEquals(StreamingShufflePlanner.order(tracks, 15, emptySet(), mode, 73),
                StreamingShufflePlanner.order(tracks, 15, emptySet(), mode, 73))
        }
    }

    @Test fun artistsAreSeparatedWhenAlternativesExist() {
        val tracks = List(40) { track(it, "Artist ${it % 4}") }
        val order = StreamingShufflePlanner.order(tracks, 0, emptySet(), StreamingShuffleMode.SMART, 22)
        order.toList().zipWithNext().forEach { (a, b) -> assertNotEquals(tracks[a].artist, tracks[b].artist) }
    }

    @Test fun recentSongsWaitBehindFreshAlternativesButRemainInQueue() {
        val tracks = listOf(track(0, "A"), track(1, "B"), track(2, "C"), track(3, "D"))
        val order = StreamingShufflePlanner.order(tracks, 0, setOf(tracks[1].id), StreamingShuffleMode.SMART, 1)
        assertEquals(1, order.last())
        assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), 4))
    }

    @Test fun artistSeparationDoesNotReplayRecentTracksAheadOfFreshTracks() {
        val tracks = listOf(track(0, "A"), track(1, "A"), track(2, "A"), track(3, "B"))
        val order = StreamingShufflePlanner.order(tracks, 0, setOf(tracks[3].id), StreamingShuffleMode.SMART, 1)
        assertEquals(3, order.last())
        assertEquals(setOf(1, 2), order.drop(1).take(2).toSet())
    }

    @Test fun randomModeShufflesFreshSongsBeforeRecentlyConsumedSongs() {
        val tracks = List(12) { track(it, "Artist $it") }
        val recent = (1..4).map { tracks[it].id }.toSet()
        val order = StreamingShufflePlanner.order(tracks, 0, recent, StreamingShuffleMode.RANDOM, 11)
        assertEquals(setOf(1, 2, 3, 4), order.takeLast(4).toSet())
        assertEquals((5..11).toSet(), order.drop(1).take(7).toSet())
        assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), tracks.size))
    }

    @Test fun dominantArtistAndBlankMetadataStillPreserveAllSongs() {
        val tracks = List(90) { track(it, if (it < 80) "Same artist" else "") }
        val order = StreamingShufflePlanner.order(tracks, 0, tracks.map { it.id }.toSet(), StreamingShuffleMode.SMART, 9)
        assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), tracks.size))
    }

    @Test fun editingFutureQueuePreservesPreviousHistoryAndCurrent() {
        val tracks = List(20) { track(it, "Artist ${it % 5}") }
        val order = StreamingShufflePlanner.order(tracks, 7, emptySet(), StreamingShuffleMode.SMART, 2,
            previousIndices = listOf(4, 1, 9))
        assertEquals(listOf(4, 1, 9, 7), order.take(4))
        assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), tracks.size))
    }

    @Test fun intentionallyQueuedDuplicatesStaySeparateWithoutDuplicatingIndices() {
        val track = track(1, "Artist")
        val tracks = listOf(track, track, track(2, "Other"))
        val order = StreamingShufflePlanner.order(tracks, 1, emptySet(), StreamingShuffleMode.SMART, 8)
        assertEquals(1, order.first())
        assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), 3))
    }

    @Test fun emptySingleAndDisabledQueuesHaveDefinedOrders() {
        assertTrue(StreamingShufflePlanner.order(emptyList(), 0, emptySet(), StreamingShuffleMode.SMART, 0).isEmpty())
        assertArrayEquals(intArrayOf(0), StreamingShufflePlanner.order(listOf(track(0, "A")), 0,
            emptySet(), StreamingShuffleMode.SMART, 0))
        assertArrayEquals(intArrayOf(0, 1, 2), StreamingShufflePlanner.order(List(3) { track(it, "A") }, 2,
            emptySet(), StreamingShuffleMode.OFF, 0))
        assertNull(StreamingShuffleMode.fromName("INVALID"))
        assertEquals(StreamingShuffleMode.OFF, StreamingShuffleMode.SMART.next())
    }

    @Test fun smartModeUsesSeveralArtistsBeforeReturningToTheSameOne() {
        val tracks = List(40) { track(it, "Artist ${it % 4}") }
        repeat(30) { seed ->
            val order = StreamingShufflePlanner.order(tracks, 2, emptySet(), StreamingShuffleMode.SMART,
                seed.toLong(), previousIndices = listOf(0, 1))
            order.toList().windowed(4).forEach { window ->
                assertEquals(4, window.map { tracks[it].artist }.toSet().size)
            }
        }
    }

    @Test fun cooldownDoesNotStrandDominantArtistsInAnAvoidableRunAtTheEnd() {
        val tracks = List(6) { track(it, "A") } + List(4) { track(it + 6, "B") } +
            List(3) { track(it + 10, "C") }
        repeat(100) { seed ->
            val order = StreamingShufflePlanner.order(tracks, 0, emptySet(), StreamingShuffleMode.SMART, seed.toLong())
            order.toList().zipWithNext().forEach { (a, b) ->
                assertNotEquals("seed=$seed", tracks[a].artist, tracks[b].artist)
            }
        }
    }

    @Test fun bothModesSeparateDuplicateRecordingsWithoutDeletingChosenOccurrences() {
        val tracks = listOf(track(0, "A")) + List(3) { track(1, "B") } +
            List(3) { track(2, "B") } + List(3) { track(3, "B") }
        listOf(StreamingShuffleMode.RANDOM, StreamingShuffleMode.SMART).forEach { mode ->
            repeat(30) { seed ->
                val order = StreamingShufflePlanner.order(tracks, 0, emptySet(), mode, seed.toLong())
                assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), tracks.size))
                order.toList().zipWithNext().forEach { (a, b) -> assertNotEquals(tracks[a].id, tracks[b].id) }
            }
        }
    }

    @Test fun selectedAndConsumedRecordingsAreRecentBeforeHistoryPersistenceFinishes() {
        val tracks = listOf(track(0, "A"), track(1, "B"), track(0, "A"), track(1, "B"),
            track(2, "C"), track(3, "D"))
        listOf(StreamingShuffleMode.RANDOM, StreamingShuffleMode.SMART).forEach { mode ->
            val order = StreamingShufflePlanner.order(tracks, 1, emptySet(), mode, 4, previousIndices = listOf(0))
            assertEquals(listOf(0, 1), order.take(2))
            assertEquals(setOf(4, 5), order.drop(2).take(2).toSet())
            assertEquals(setOf(2, 3), order.takeLast(2).toSet())
        }
    }

    @Test fun newlyInsertedItemsAreNeverMisclassifiedAsConsumedHistory() {
        val previous = listOf("second", "current", "first", "last")
        val queue = listOf("first", "second", "inserted", "current", "last")
        assertEquals(listOf(1), StreamingShufflePlanner.previousIndices(previous, "current", queue, 3))
    }

    @Test fun historyFollowsOccurrenceIdentityAcrossMovesRemovalsAndDuplicateTracks() {
        // These are timeline occurrence IDs; the two recordings may share the same media ID.
        val previous = listOf("song-copy-1", "removed", "current", "song-copy-2")
        val queue = listOf("song-copy-2", "current", "song-copy-1", "new")
        assertEquals(listOf(2), StreamingShufflePlanner.previousIndices(previous, "current", queue, 1))
        assertEquals(listOf(2, 1), StreamingShufflePlanner.previousIndices(previous, "current", queue, 3))
        assertTrue(StreamingShufflePlanner.previousIndices(previous, "current", emptyList(), 0).isEmpty())
    }

    @Test fun largeOrdersCooperativelyCheckForCancellation() {
        var checks = 0
        StreamingShufflePlanner.order(List(1_000) { track(it, "A") }, 0, emptySet(),
            StreamingShuffleMode.SMART, 0, checkCancelled = { checks++ })
        assertTrue(checks >= 6)
    }

    @Test fun explicitPlayNextOverridesFreshnessAndArtistCooldownInBothModes() {
        val tracks = List(12) { track(it, "Artist ${it % 4}") }
        listOf(StreamingShuffleMode.RANDOM, StreamingShuffleMode.SMART).forEach { mode ->
            val order = StreamingShufflePlanner.order(tracks, 4, setOf(tracks[8].id), mode, 4,
                previousIndices = listOf(1, 2), nextIndices = listOf(8, 6, 8, 4, -1))
            assertEquals(listOf(1, 2, 4, 8, 6), order.take(5))
            assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), tracks.size))
        }
    }

    @Test fun playbackAdvancingDuringPlanningPreservesOnlyProvenHistory() {
        val prefix = listOf("played", "old-current")
        val queue = listOf("unheard", "old-current", "new-current", "played", "also-unheard")
        assertEquals(listOf(3, 1), StreamingShufflePlanner.previousIndices(prefix, "old-current", queue, 2))
    }

    @Test fun enablingShuffleInTheMiddleDoesNotConsumeThePhysicalPlaylistPrefix() {
        val tracks = List(12) { track(it, "Artist ${it % 4}") }
        val windows = tracks.indices.toList()
        // While shuffle is off there is no proven shuffle history, even at a later slot.
        val previous = StreamingShufflePlanner.previousIndices(emptyList(), 7, windows, 7)
        assertTrue(previous.isEmpty())
        listOf(StreamingShuffleMode.RANDOM, StreamingShuffleMode.SMART).forEach { mode ->
            val order = StreamingShufflePlanner.order(tracks, 7, emptySet(), mode, 5, previous)
            assertEquals(7, order.first())
            assertTrue(order.drop(1).containsAll((0..6).toList()))
            assertTrue(StreamingShufflePlanner.isPermutation(order.toList(), tracks.size))
        }
    }
}
