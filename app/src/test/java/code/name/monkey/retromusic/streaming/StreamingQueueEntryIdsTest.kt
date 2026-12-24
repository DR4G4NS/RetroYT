package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test

class StreamingQueueEntryIdsTest {
    private val first = "a".repeat(32)
    private val second = "b".repeat(32)
    private val third = "c".repeat(32)

    @Test fun fullQueueReplacementPreservesExistingValidOccurrenceIds() {
        assertEquals(listOf(second, first), StreamingQueueEntryIds.assign(listOf(second, first)) {
            error("Existing unique IDs must survive a replacement")
        })
    }

    @Test fun copiedItemsAndDuplicateIdsReceiveDistinctOccurrences() {
        val fresh = ArrayDeque(listOf(first, second, third))
        assertEquals(listOf(second, third), StreamingQueueEntryIds.assign(
            listOf(first, first), reserved = setOf(first), nextId = { fresh.removeFirst() }))
        assertEquals(listOf(first, second), StreamingQueueEntryIds.assign(listOf(first, first)) { second })
    }

    @Test fun absentAndMalformedIdsNeverCrossIntoTheSharedQueue() {
        val fresh = ArrayDeque(listOf(first, second, third))
        assertEquals(listOf(first, second, third), StreamingQueueEntryIds.assign(
            listOf(null, "content://media/42", "UPPERCASE"), nextId = { fresh.removeFirst() }))
    }
}
