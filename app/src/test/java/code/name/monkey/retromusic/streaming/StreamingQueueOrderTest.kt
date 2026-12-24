package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test

class StreamingQueueOrderTest {
    @Test fun upcomingUsesTheEffectivePermutationInsteadOfPhysicalIndices() {
        val sections = StreamingQueueOrder.sections(listOf("a", "current", "twentyOne", "second"), "current")
        assertEquals("current", sections.now)
        assertEquals(listOf("twentyOne", "second"), sections.next)
        assertEquals(listOf("a"), sections.history)
    }

    @Test fun duplicateRecordingsMoveAndRestoreByOccurrenceWithoutMovingTheirOtherCopy() {
        val original = listOf("now", "sameRecording-first", "another", "sameRecording-second")
        val moved = StreamingQueueOrder.move(original, "sameRecording-second", "sameRecording-first")!!
        assertEquals(listOf("now", "sameRecording-second", "sameRecording-first", "another"), moved)
        val removed = moved.filterNot { it == "sameRecording-first" }
        assertEquals(moved, StreamingQueueOrder.restore(removed, moved, "sameRecording-first"))
    }

    @Test fun undoRetainsExactNeighborPositionAfterAnotherEntryIsRemovedOrAppended() {
        val original = listOf("old", "now", "removed", "after", "tail")
        val changed = listOf("now", "after", "tail", "new")
        assertEquals(listOf("now", "removed", "after", "tail", "new"),
            StreamingQueueOrder.restore(changed, original, "removed"))
        assertEquals(changed, StreamingQueueOrder.restore(changed, original, "missing"))
    }

    @Test fun staleIdsCannotMoveTheEntryThatNowOccupiesAnOldIndex() {
        assertNull(StreamingQueueOrder.move(listOf("new", "other"), "removed", "other"))
    }
}
