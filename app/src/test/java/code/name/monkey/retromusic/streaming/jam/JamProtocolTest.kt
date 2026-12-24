package code.name.monkey.retromusic.streaming.jam

import code.name.monkey.retromusic.streaming.StreamingTrack
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException

class JamProtocolTest {
    private val secret = "a".repeat(64)
    private val member = "b".repeat(32)
    private val requestId = "c".repeat(32)
    private val track = StreamingTrack("dQw4w9WgXcQ", "Canción 演奏", "Artist", 123_000L, null)

    @Test fun `invites accept only private IPv4 literal addresses and full secrets`() {
        listOf("192.168.1.23", "10.1.0.20", "172.16.1.1", "172.31.255.254").forEach {
            val invite = "retroyt-jam://$it:45123/$secret"
            assertEquals(invite, JamInvite.parse(invite).toString())
        }
        listOf("127.0.0.1", "8.8.8.8", "0.0.0.0", "172.15.1.1", "172.32.0.1", "192.168.1.256",
            "192.168.01.2", "10.0.0.1.example.com", "localhost", "[::1]").forEach {
            assertNull(it, JamInvite.parse("retroyt-jam://$it:45123/$secret"))
        }
        listOf("http://192.168.1.1:45123/$secret", "retroyt-jam://192.168.1.1:80/$secret",
            "retroyt-jam://user@192.168.1.1:45123/$secret", "retroyt-jam://192.168.1.1:45123/$secret?x=1",
            "retroyt-jam://192.168.1.1:45123/$secret#x", "retroyt-jam://192.168.1.1:45123/1234")
            .forEach { assertNull(it, JamInvite.parse(it)) }
    }

    @Test fun `all commands round trip and queue metadata uses canonical artwork only`() {
        JamCommand.entries.forEach { command ->
            val request = JamRequest(command, secret, member, requestId,
                if (command == JamCommand.ADD) track.copy(thumbnailUrl = "https://private.invalid/user") else null, 42,
                if (command == JamCommand.JOIN || command == JamCommand.CONNECT) JamProfile("Guest", byteArrayOf()) else null)
            val bytes = ByteArrayOutputStream().also { JamProtocol.writeRequest(it, request) }.toByteArray()
            val decoded = JamProtocol.readRequest(ByteArrayInputStream(bytes))
            assertEquals(command, decoded.command)
            assertEquals(42L, decoded.knownRevision)
            assertEquals(request.secret, decoded.secret)
            assertEquals(request.member, decoded.member)
            assertEquals(request.requestId, decoded.requestId)
            if (command == JamCommand.ADD) {
                assertEquals(track.title, decoded.track?.title)
                assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", decoded.track?.thumbnailUrl)
                assertFalse(String(bytes).contains("private.invalid"))
            }
        }
    }

    @Test fun `reply preserves repeated tracks and current slot`() {
        val value = JamReply(snapshot = JamSnapshot(listOf(track, track), 1, true, 12, false), revision = 22)
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, value) }
        val decoded = JamProtocol.readReply(ByteArrayInputStream(bytes.toByteArray()))
        assertEquals(2, decoded.snapshot.tracks.size)
        assertEquals(1, decoded.snapshot.index)
        assertEquals(12, decoded.snapshot.guests)
        assertFalse(decoded.snapshot.allowControls)
        assertTrue(decoded.snapshot.playing)
        assertEquals(22L, decoded.revision)
    }

    @Test fun `idle polling carries no queue payload`() {
        val reply = JamReply(revision = 123, unchanged = true)
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, reply) }.toByteArray()
        assertTrue(bytes.size < 64)
        assertEquals(reply, JamProtocol.readReply(ByteArrayInputStream(bytes)))
    }

    @Test fun `buffering does not claim audible playback and preserves pause intent`() {
        val value = JamReply(snapshot = JamSnapshot(listOf(track), 0, playing = false,
            buffering = true, playWhenReady = true))
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, value) }
        val decoded = JamProtocol.readReply(ByteArrayInputStream(bytes.toByteArray()))
        assertFalse(decoded.snapshot.playing)
        assertTrue(decoded.snapshot.buffering)
        assertTrue(decoded.snapshot.playWhenReady)
    }

    @Test fun `maximum queue with multibyte text fits a bounded frame`() {
        val longTrack = track.copy(title = "演".repeat(160), artist = "歌".repeat(100))
        val reply = JamReply(snapshot = JamSnapshot(List(JamProtocol.MAX_QUEUE) { longTrack }, 999))
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, reply) }.toByteArray()
        assertTrue(bytes.size < 2 * 1024 * 1024)
        assertEquals(1_000, JamProtocol.readReply(ByteArrayInputStream(bytes)).snapshot.tracks.size)
    }

    @Test fun `oversized negative and truncated input fails before unbounded allocation`() {
        listOf(-1, 0, 3, Int.MAX_VALUE, 32_769).forEach { length ->
            val bytes = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(length) }
            assertThrows(IllegalArgumentException::class.java) { JamProtocol.readRequest(ByteArrayInputStream(bytes.toByteArray())) }
        }
        val bytes = ByteArrayOutputStream().also {
            DataOutputStream(it).apply { writeInt(100); writeInt(0x52594a31) }
        }
        assertThrows(EOFException::class.java) { JamProtocol.readRequest(ByteArrayInputStream(bytes.toByteArray())) }
    }

    @Test fun `trailing payload protocol mismatch and invalid identifiers are rejected`() {
        val original = ByteArrayOutputStream().also {
            JamProtocol.writeRequest(it, JamRequest(JamCommand.STATE, secret, member, requestId))
        }.toByteArray()
        val extra = original + byteArrayOf(1)
        java.nio.ByteBuffer.wrap(extra).putInt(extra.size - 4)
        assertThrows(IllegalArgumentException::class.java) { JamProtocol.readRequest(ByteArrayInputStream(extra)) }
        val version = original.copyOf().also { it[7] = 0 }
        assertThrows(IllegalArgumentException::class.java) { JamProtocol.readRequest(ByteArrayInputStream(version)) }
        assertThrows(IllegalArgumentException::class.java) {
            JamProtocol.writeRequest(ByteArrayOutputStream(), JamRequest(JamCommand.ADD, secret, member, requestId,
                track.copy(id = "../../etc")))
        }
    }

    @Test fun `reply cannot target a slot outside its declared queue`() {
        val bytes = ByteArrayOutputStream().also {
            JamProtocol.writeReply(it, JamReply(snapshot = JamSnapshot(listOf(track), 9)))
        }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { JamProtocol.readReply(ByteArrayInputStream(bytes)) }
    }

    @Test fun `roster round trips host guest names and bounded avatar bytes`() {
        val members = (0..12).map { index ->
            JamMember(index.toString(16).padStart(32, '0'), "Persona $index", ByteArray(16_384) { index.toByte() }, index == 0)
        }
        val reply = JamReply(snapshot = JamSnapshot(guests = 12, members = members))
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, reply) }.toByteArray()
        val result = JamProtocol.readReply(ByteArrayInputStream(bytes)).snapshot.members
        assertEquals(members, result)
        assertEquals(1, result.count { it.host })
        assertTrue(bytes.size < 256_000)
    }

    @Test fun `join profiles reject avatars above the byte budget`() {
        assertThrows(IllegalArgumentException::class.java) {
            JamProtocol.writeRequest(ByteArrayOutputStream(), JamRequest(JamCommand.JOIN, secret, member, requestId,
                profile = JamProfile("Guest", ByteArray(16_385))))
        }
    }

    @Test fun `roster forbids duplicate member identities`() {
        val person = JamMember(member, "Guest", byteArrayOf(), false)
        val bytes = ByteArrayOutputStream().also {
            JamProtocol.writeReply(it, JamReply(snapshot = JamSnapshot(members = listOf(person, person))))
        }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { JamProtocol.readReply(ByteArrayInputStream(bytes)) }
    }

    @Test fun `discovery connect preserves the profile and existing command ordinals`() {
        assertEquals(listOf("JOIN", "STATE", "LEAVE", "ADD", "PLAY", "PAUSE", "NEXT", "PREVIOUS"),
            JamCommand.entries.take(8).map { it.name })
        val profile = JamProfile("Invitado 演奏", byteArrayOf(1, 2, 3, 4))
        val request = JamRequest(JamCommand.CONNECT, secret, member, requestId, profile = profile)
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeRequest(it, request) }.toByteArray()
        val decoded = JamProtocol.readRequest(ByteArrayInputStream(bytes))
        assertEquals(JamCommand.CONNECT, decoded.command)
        assertEquals(profile.name, decoded.profile?.name)
        assertArrayEquals(profile.avatar, decoded.profile?.avatar)
        assertEquals(secret, decoded.secret)
        assertThrows(IllegalArgumentException::class.java) {
            JamProtocol.writeRequest(ByteArrayOutputStream(), request.copy(profile = null))
        }
    }

    @Test fun `connect reply carries a guest credential with the roster`() {
        val person = JamMember(member, "Guest", byteArrayOf(1, 2), false)
        val reply = JamReply(snapshot = JamSnapshot(listOf(track), 0, members = listOf(person)),
            revision = 17, sessionSecret = secret)
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, reply) }.toByteArray()
        val decoded = JamProtocol.readReply(ByteArrayInputStream(bytes))
        assertEquals(secret, decoded.sessionSecret)
        assertEquals(listOf(person), decoded.snapshot.members)
        assertEquals(track.title, decoded.snapshot.tracks.single().title)
        assertEquals(17L, decoded.revision)
    }

    @Test fun `bootstrap secret accepts empty default and rejects malformed values`() {
        val normal = ByteArrayOutputStream().also { JamProtocol.writeReply(it, JamReply()) }.toByteArray()
        assertEquals("", JamProtocol.readReply(ByteArrayInputStream(normal)).sessionSecret)
        listOf("a".repeat(63), "a".repeat(65), "g".repeat(64), "A".repeat(64)).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) {
                JamProtocol.writeReply(ByteArrayOutputStream(), JamReply(sessionSecret = invalid))
            }
        }
        val forged = ByteArrayOutputStream().also {
            JamProtocol.writeReply(it, JamReply(sessionSecret = secret))
        }.toByteArray().also { bytes ->
            // Locate the credential explicitly; v2 also carries capabilities and queue entries.
            val offset = bytes.toList().windowed(64).indexOfFirst { it.all { byte -> byte == 'a'.code.toByte() } }
            assertTrue(offset >= 0)
            bytes[offset] = 'g'.code.toByte()
        }
        assertThrows(IllegalArgumentException::class.java) { JamProtocol.readReply(ByteArrayInputStream(forged)) }
    }

    @Test fun `per-person capabilities and duplicate entry attribution round trip`() {
        val guest = JamMember(member, "Guest", byteArrayOf(), false, JamPermissions(false, true, true))
        val entries = listOf(JamQueueEntry("1".repeat(32), member, "Guest"),
            JamQueueEntry("2".repeat(32), "3".repeat(32), "Host"))
        val snapshot = JamSnapshot(listOf(track, track), 1, members = listOf(guest), entries = entries,
            acceptingGuests = false, queueRevision = 72, defaultPermissions = JamPermissions(true, false, true))
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, JamReply(snapshot = snapshot)) }.toByteArray()
        val decoded = JamProtocol.readReply(ByteArrayInputStream(bytes)).snapshot
        assertEquals(entries, decoded.entries)
        assertEquals(guest, decoded.members.single())
        assertEquals(72L, decoded.queueRevision)
        assertFalse(decoded.acceptingGuests)
        assertEquals(snapshot.defaultPermissions, decoded.defaultPermissions)
    }

    @Test fun `queue edits preserve stable IDs expected revision and seek position`() {
        val request = JamRequest(JamCommand.MOVE, secret, member, requestId, queueRevision = 99,
            entry = "d".repeat(32), before = "e".repeat(32), positionMs = 2_700)
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeRequest(it, request) }.toByteArray()
        assertEquals(request, JamProtocol.readRequest(ByteArrayInputStream(bytes)))
        for (bad in listOf("../bad", "a".repeat(33), "g".repeat(32))) {
            assertThrows(IllegalArgumentException::class.java) {
                JamProtocol.writeRequest(ByteArrayOutputStream(), request.copy(entry = bad))
            }
        }
    }

    @Test fun `entry metadata cannot describe a different sized queue or duplicate entry identities`() {
        val entry = JamQueueEntry(member, member, "Guest")
        assertThrows(IllegalArgumentException::class.java) {
            JamProtocol.writeReply(ByteArrayOutputStream(), JamReply(snapshot = JamSnapshot(listOf(track, track), entries = listOf(entry))))
        }
        val duplicate = ByteArrayOutputStream().also {
            JamProtocol.writeReply(it, JamReply(snapshot = JamSnapshot(listOf(track, track), entries = listOf(entry, entry))))
        }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { JamProtocol.readReply(ByteArrayInputStream(duplicate)) }
    }

    @Test fun `unchanged polls carry host progress without a full queue`() {
        val reply = JamReply(revision = 5, unchanged = true, snapshot = JamSnapshot(positionMs = 27_000))
        val bytes = ByteArrayOutputStream().also { JamProtocol.writeReply(it, reply) }.toByteArray()
        assertTrue(bytes.size < 64)
        val decoded = JamProtocol.readReply(ByteArrayInputStream(bytes))
        assertEquals(27_000L, decoded.snapshot.positionMs)
        assertTrue(decoded.unchanged)
        assertTrue(decoded.snapshot.tracks.isEmpty())
    }
}
