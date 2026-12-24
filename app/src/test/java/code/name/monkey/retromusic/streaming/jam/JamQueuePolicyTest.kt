package code.name.monkey.retromusic.streaming.jam

import code.name.monkey.retromusic.streaming.StreamingTrack
import org.junit.Assert.*
import org.junit.Test

class JamQueuePolicyTest {
    private val host = "a".repeat(32)
    private val guest = "b".repeat(32)
    private val track = StreamingTrack("dQw4w9WgXcQ", "Title", "Artist", 30_000, null)

    @Test fun `duplicate videos retain distinct attribution when moving or removing one copy`() {
        val ledger = JamQueueLedger()
        val original = ledger.reconcile(listOf(track), host, "Host").single()
        ledger.add(track, guest, "Guest")
        val duplicate = ledger.reconcile(listOf(track, track), host, "Host")[1]
        assertNotEquals(original.key, duplicate.key)
        ledger.move(1, 0)
        assertEquals(listOf(duplicate, original), ledger.reconcile(listOf(track, track), host, "Host"))
        ledger.remove(0)
        assertEquals(listOf(original), ledger.reconcile(listOf(track), host, "Host"))
    }

    @Test fun `external queue changes retain existing attribution and identify new host entries`() {
        val ledger = JamQueueLedger()
        ledger.add(track, guest, "Guest")
        val original = ledger.entries.single()
        val extra = track.copy(id = "AbCdEf01234")
        val changed = ledger.reconcile(listOf(extra, track), host, "Host")
        assertEquals(host, changed[0].addedBy)
        assertEquals(original, changed[1])
        assertEquals(changed, ledger.reconcile(listOf(extra, track), host, "Host"))
    }

    @Test fun `stale edits missing entries and self-targeted moves fail without selecting another copy`() {
        val entries = listOf(JamQueueEntry("c".repeat(32), host, "Host"), JamQueueEntry("d".repeat(32), guest, "Guest"))
        for (command in listOf(JamCommand.REMOVE, JamCommand.MOVE, JamCommand.SELECT, JamCommand.SEEK)) {
            assertEquals("queue_changed", JamQueuePolicy.validate(command, entries, 2, 1, entries[0].key, ""))
            assertEquals("queue_changed", JamQueuePolicy.validate(command, entries, 2, 2, "e".repeat(32), ""))
        }
        assertEquals("queue_changed", JamQueuePolicy.validate(JamCommand.MOVE, entries, 2, 2, entries[0].key, entries[0].key))
        assertEquals("queue_changed", JamQueuePolicy.validate(JamCommand.MOVE, entries, 2, 2, entries[0].key, "e".repeat(32)))
        assertEquals("", JamQueuePolicy.validate(JamCommand.MOVE, entries, 2, 2, entries[0].key, ""))
    }

    @Test fun `external removal of first identical video retains the surviving guest attribution`() {
        val ledger = JamQueueLedger()
        val firstId = "c".repeat(32)
        val secondId = "d".repeat(32)
        ledger.reconcile(listOf(track), host, "Host", listOf(firstId))
        ledger.add(track, guest, "Guest", secondId)
        val guestEntry = ledger.reconcile(listOf(track, track), host, "Host", listOf(firstId, secondId))[1]
        assertEquals(guest, guestEntry.addedBy)
        assertEquals(listOf(guestEntry), ledger.reconcile(listOf(track), host, "Host", listOf(secondId)))
    }

    @Test fun `duplicate provider entry IDs never produce a duplicate protocol key`() {
        val ledger = JamQueueLedger()
        val key = "c".repeat(32)
        val entries = ledger.reconcile(listOf(track, track), host, "Host", listOf(key, key))
        assertEquals(2, entries.map { it.key }.distinct().size)
        assertEquals(entries, ledger.reconcile(listOf(track, track), host, "Host", listOf(key, key)))
    }
}
