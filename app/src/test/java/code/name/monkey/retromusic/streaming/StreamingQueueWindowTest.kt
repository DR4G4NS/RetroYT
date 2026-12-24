package code.name.monkey.retromusic.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamingQueueWindowTest {
    @Test fun `small library preserves tapped duplicate occurrence`() {
        val queue = streamingQueueWindow(listOf("same-video", "other", "same-video"), 2)!!
        assertEquals(listOf("same-video", "other", "same-video"), queue.items)
        assertEquals(2, queue.selectedIndex)
    }

    @Test fun `large collection retains selected song and next ninety nine songs`() {
        val queue = streamingQueueWindow((0 until 1_000).toList(), 450)!!
        assertEquals(100, queue.items.size)
        assertEquals(450, queue.items[queue.selectedIndex])
        assertEquals(549, queue.items.last())
    }

    @Test fun `last song in large collection remains selected in a full bounded queue`() {
        val queue = streamingQueueWindow((0 until 1_000).toList(), 999)!!
        assertEquals(100, queue.items.size)
        assertEquals(99, queue.selectedIndex)
        assertEquals(999, queue.items[queue.selectedIndex])
    }

    @Test fun `invalid selection never starts an unrelated song`() {
        assertNull(streamingQueueWindow(emptyList<String>(), 0))
        assertNull(streamingQueueWindow(listOf("one"), -1))
        assertNull(streamingQueueWindow(listOf("one"), 1))
    }

    @Test fun `library list is detached from queued window`() {
        val mutable = mutableListOf("first", "second")
        val queue = streamingQueueWindow(mutable, 1)!!
        mutable.clear()
        assertEquals(listOf("first", "second"), queue.items)
        assertEquals("second", queue.items[queue.selectedIndex])
    }
}
