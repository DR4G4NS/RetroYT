package code.name.monkey.retromusic.streaming

import org.junit.Assert.*
import org.junit.Test

class StreamingQueueFeedWindowTest {
    @Test fun repeatAllLoadsPlaylistPagesButDoesNotGenerateMoreRadio() {
        assertTrue(streamingQueueFeedAllowed(StreamingQueueFeedSource.LOCAL, androidx.media3.common.Player.REPEAT_MODE_ALL))
        assertTrue(streamingQueueFeedAllowed(StreamingQueueFeedSource.ACCOUNT, androidx.media3.common.Player.REPEAT_MODE_ALL))
        assertFalse(streamingQueueFeedAllowed(StreamingQueueFeedSource.AUTOPLAY, androidx.media3.common.Player.REPEAT_MODE_ALL))
        StreamingQueueFeedSource.entries.forEach {
            assertFalse(streamingQueueFeedAllowed(it, androidx.media3.common.Player.REPEAT_MODE_ONE))
            assertTrue(streamingQueueFeedAllowed(it, androidx.media3.common.Player.REPEAT_MODE_OFF))
        }
    }
    @Test fun queueWithRoomKeepsAllExistingItems() {
        assertTrue(StreamingQueueFeedWindow.removals((0 until 100).toList(), 80, 100, 1_000).isEmpty())
    }

    @Test fun linearQueueRemovesOnlyDistantConsumedItems() {
        val order = (0 until 1_000).toList()
        val removals = StreamingQueueFeedWindow.removals(order, 980, 100, 1_000)
        assertEquals((0 until 100).reversed().toList(), removals)
        assertTrue(removals.none { it >= 960 })
        assertEquals(1_000, order.size - removals.size + 100)
    }

    @Test fun shuffleTrimmingFollowsPlaybackHistoryRatherThanPhysicalIndex() {
        val order = (0 until 100).reversed().toList()
        val removals = StreamingQueueFeedWindow.removals(order, 5, 50, 100)
        assertEquals((50 until 100).reversed().toList(), removals)
        assertFalse(removals.contains(5))
        assertTrue(order.dropWhile { it != 5 }.none(removals::contains))
    }

    @Test fun oversizedPageKeepsCurrentHistoryAndFutureAndRequiresPartialConsumption() {
        val order = (0 until 1_000).toList()
        val removals = StreamingQueueFeedWindow.removals(order, 980, 1_000, 1_000)
        assertEquals(960, removals.size)
        val available = 1_000 - order.size + removals.size
        assertEquals(960, available)
        assertTrue(order.takeLast(40).none(removals::contains))
        assertTrue(available < 1_000)
    }

    @Test fun currentAtStartCannotSacrificeUnplayedFutureToFitIncomingPage() {
        val order = (0 until 980).toList()
        assertTrue(StreamingQueueFeedWindow.removals(order, 0, 1_000, 1_000).isEmpty())
        assertEquals(20, 1_000 - order.size)
    }

    @Test fun fullQueueWaitsForPrunableHistoryBeforeFetchingAnotherPage() {
        val order = (0 until 120).toList()
        assertFalse(StreamingQueueFeedWindow.hasCapacity(order, 20, 120))
        assertTrue(StreamingQueueFeedWindow.hasCapacity(order, 21, 120))
        assertTrue(StreamingQueueFeedWindow.hasCapacity(order, 119, 120))
    }

    @Test fun oversizedQueueUsesPlaybackOrderToDecideWhenRadioCanGrow() {
        val shuffled = (0 until 1_000).reversed().toList()
        assertFalse(StreamingQueueFeedWindow.hasCapacity(shuffled, 980, 120))
        assertTrue(StreamingQueueFeedWindow.hasCapacity(shuffled, 5, 120))
    }

    @Test fun feedValidationRejectsCrossSourceAndUnscopedAccountCursors() {
        assertNotNull(StreamingQueueFeed("saved_playlist", StreamingQueueFeedSource.LOCAL, nextOffset = 100).validated())
        assertNull(StreamingQueueFeed("saved_playlist", StreamingQueueFeedSource.LOCAL, nextOffset = 100,
            nextPageToken = "cursor").validated())
        assertNull(StreamingQueueFeed("remote_playlist", StreamingQueueFeedSource.ACCOUNT,
            nextPageToken = "cursor").validated())
        val accountKey = "a".repeat(64)
        assertNotNull(StreamingQueueFeed("remote_playlist", StreamingQueueFeedSource.ACCOUNT,
            accountKey = accountKey, pageOffset = 50).validated())
        assertNull(StreamingQueueFeed("remote_playlist", StreamingQueueFeedSource.ACCOUNT,
            accountKey = accountKey).validated())
    }

    @Test fun localAnchorAllowsOnlyTrackIdsAndNeverCrossesIntoAccountFeed() {
        val feed = StreamingQueueFeed("saved_playlist", StreamingQueueFeedSource.LOCAL, nextOffset = 100)
        assertNotNull(feed.copy(anchorTrackId = "abcdefghijk").validated())
        assertNull(feed.copy(anchorTrackId = "https://example.com/audio").validated())
        assertNull(StreamingQueueFeed("remote_playlist", StreamingQueueFeedSource.ACCOUNT,
            nextPageToken = "cursor", accountKey = "a".repeat(64), anchorTrackId = "abcdefghijk").validated())
    }
}
