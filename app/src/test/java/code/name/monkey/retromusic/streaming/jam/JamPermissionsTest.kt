package code.name.monkey.retromusic.streaming.jam

import org.junit.Assert.*
import org.junit.Test

class JamPermissionsTest {
    @Test fun `guest defaults add music without changing queue or playback`() {
        val guest = JamPermissions()
        assertTrue(guest.allows(JamCommand.ADD))
        for (command in listOf(JamCommand.MOVE, JamCommand.REMOVE, JamCommand.PLAY, JamCommand.PAUSE,
            JamCommand.NEXT, JamCommand.PREVIOUS, JamCommand.SELECT, JamCommand.SEEK)) assertFalse(command.name, guest.allows(command))
        assertTrue(guest.allows(JamCommand.STATE))
        assertTrue(guest.allows(JamCommand.LEAVE))
    }

    @Test fun `queue and playback grants are independent of adding music`() {
        val editor = JamPermissions(false, true, false)
        assertTrue(editor.allows(JamCommand.MOVE))
        assertTrue(editor.allows(JamCommand.REMOVE))
        assertFalse(editor.allows(JamCommand.ADD))
        assertFalse(editor.allows(JamCommand.SELECT))
        val dj = JamPermissions(false, false, true)
        assertTrue(dj.allows(JamCommand.SEEK))
        assertTrue(dj.allows(JamCommand.SELECT))
        assertFalse(dj.allows(JamCommand.REMOVE))
        assertFalse(dj.allows(JamCommand.ADD))
    }

    @Test fun `guest state exposes its own grants and host is always allowed`() {
        val guest = JamState(role = JamRole.GUEST, permissions = JamPermissions(false, true, false))
        assertFalse(guest.canAdd)
        assertTrue(guest.canEditQueue)
        assertFalse(guest.canControlPlayback)
        val host = guest.copy(role = JamRole.HOST)
        assertTrue(host.canAdd)
        assertTrue(host.canEditQueue)
        assertTrue(host.canControlPlayback)
        assertFalse(host.copy(role = JamRole.NONE).canAdd)
    }
}
