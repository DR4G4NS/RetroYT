package code.name.monkey.retromusic.streaming.jam

import org.junit.Assert.*
import org.junit.Test

class JamHostAccessTest {
    private val access = JamHostAccess()
    private val invitation = "a".repeat(64)
    private val discovery = "b".repeat(64)
    private val member = "c".repeat(32)
    private val profile = JamProfile("Ana", byteArrayOf())

    private fun join(id: String = member, secret: String = invitation, nearby: Boolean = false,
                     accepting: Boolean = true, defaults: JamPermissions = JamPermissions(), now: Long = 0) =
        access.join(id, profile, secret, invitation, discovery, nearby, accepting, defaults, now)

    @Test fun `invitation and discovery issue distinct guest-bound credentials`() {
        val first = requireNotNull(join().second)
        val secondId = "d".repeat(32)
        val second = requireNotNull(join(secondId, discovery, nearby = true).second)
        assertNotEquals(invitation, first.credential)
        assertNotEquals(discovery, second.credential)
        assertNotEquals(first.credential, second.credential)
        assertNull(access.authenticate(member, invitation, 1))
        assertNull(access.authenticate(secondId, first.credential, 1))
        assertNotNull(access.authenticate(member, first.credential, 1))
        assertEquals("denied", join(secret = invitation).first)
    }

    @Test fun `rejoining cannot reset individual permissions with the invitation`() {
        val guest = requireNotNull(join().second)
        guest.permissions = JamPermissions(false, true, true)
        assertEquals("denied", join(secret = invitation).first)
        val resumed = requireNotNull(join(secret = guest.credential, accepting = false, now = 7).second)
        assertEquals(JamPermissions(false, true, true), resumed.permissions)
        assertEquals(7L, resumed.lastSeen)
    }

    @Test fun `locked rooms reject both invitation and discovered admission but retain existing guests`() {
        assertEquals("locked", join(accepting = false).first)
        assertEquals("locked", join(secret = discovery, nearby = true, accepting = false).first)
        assertTrue(access.members.isEmpty())
        val guest = requireNotNull(join().second)
        assertNotNull(access.authenticate(member, guest.credential, 1))
    }

    @Test fun `removal revokes credentials and prevents silent rejoin`() {
        val credential = requireNotNull(join().second).credential
        access.remove(member)
        assertTrue(access.wasRemoved(member))
        assertNull(access.authenticate(member, credential, 1))
        assertEquals("removed", join(secret = invitation).first)
        assertEquals("removed", join(secret = credential).first)
        assertEquals("removed", join(secret = discovery, nearby = true).first)
    }

    @Test fun `only authenticated heartbeats extend the lease and capacity remains bounded`() {
        val first = requireNotNull(join().second)
        for (i in 1 until JamHostAccess.MAX_GUESTS) assertEquals("", join(i.toString(16).padStart(32, '0')).first)
        assertEquals("full", join("f".repeat(32)).first)
        assertNull(access.authenticate(member, invitation, JamHostAccess.LEASE_MS))
        assertNotNull(access.authenticate(member, first.credential, JamHostAccess.LEASE_MS))
        assertTrue(access.expire(JamHostAccess.LEASE_MS + 1))
        assertEquals(listOf(member), access.members.keys.toList())
        assertTrue(access.expire(2 * JamHostAccess.LEASE_MS + 1))
        assertTrue(access.members.isEmpty())
    }

    @Test fun `a sleeping guest can recover with its credential even after admission closes`() {
        val credential = requireNotNull(join(defaults = JamPermissions(false, true, true)).second).credential
        assertTrue(access.expire(JamHostAccess.LEASE_MS + 1))
        assertTrue(access.canResume(member, credential))
        assertFalse(access.canResume(member, invitation))
        access.defaults(JamPermissions(true, false, false))
        val resumed = requireNotNull(join(secret = credential, accepting = false, now = 70_000).second)
        assertEquals(JamPermissions(true, false, false), resumed.permissions)
        access.remove(member)
        assertFalse(access.canResume(member, credential))
        assertEquals("removed", join(secret = credential).first)
    }
}
