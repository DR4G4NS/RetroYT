package code.name.monkey.retromusic.streaming.jam

import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingUrls
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.SecureRandom

internal data class JamInvite(val address: String, val port: Int, val secret: String) {
    override fun toString() = "retroyt-jam://$address:$port/$secret"

    companion object {
        fun parse(value: String): JamInvite? = runCatching {
            require(value.length <= 160)
            val uri = URI(value.trim())
            require(uri.scheme == "retroyt-jam" && uri.userInfo == null && uri.query == null && uri.fragment == null)
            require(isPrivateIpv4(uri.host.orEmpty()) && uri.port in 1024..65535)
            val token = uri.path.removePrefix("/")
            require(token.matches(Regex("[a-f0-9]{64}")))
            JamInvite(uri.host, uri.port, token)
        }.getOrNull()
    }
}

/** Literal RFC1918 addresses only: invites can never cause DNS or public network requests. */
internal fun isPrivateIpv4(address: String): Boolean {
    val parts = address.split('.')
    if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } ||
            (it.length > 1 && it.startsWith('0')) }) return false
    val bytes = parts.map { it.toIntOrNull() ?: return false }
    if (bytes.any { it !in 0..255 }) return false
    return bytes[0] == 10 || (bytes[0] == 172 && bytes[1] in 16..31) ||
        (bytes[0] == 192 && bytes[1] == 168)
}

internal fun jamToken(bytes: Int = 32): String = ByteArray(bytes).also(SecureRandom()::nextBytes)
    .joinToString("") { "%02x".format(it.toInt() and 255) }

internal enum class JamCommand { JOIN, STATE, LEAVE, ADD, PLAY, PAUSE, NEXT, PREVIOUS, CONNECT, REMOVE, MOVE, SELECT, SEEK }
internal data class JamRequest(val command: JamCommand, val secret: String, val member: String,
                               val requestId: String, val track: StreamingTrack? = null, val knownRevision: Long = -1,
                               val profile: JamProfile? = null, val queueRevision: Long = -1,
                               val entry: String = "", val before: String = "", val positionMs: Long = 0)
data class JamMember(val id: String, val name: String, val avatar: ByteArray, val host: Boolean,
                     val permissions: JamPermissions = if (host) JamPermissions.HOST else JamPermissions()) {
    override fun equals(other: Any?): Boolean = other is JamMember && id == other.id && name == other.name &&
        host == other.host && permissions == other.permissions && avatar.contentEquals(other.avatar)
    override fun hashCode(): Int = 31 * (31 * (31 * (31 * id.hashCode() + name.hashCode()) + avatar.contentHashCode()) +
        host.hashCode()) + permissions.hashCode()
}
internal data class JamSnapshot(val tracks: List<StreamingTrack> = emptyList(), val index: Int = -1,
                                val playing: Boolean = false, val guests: Int = 0, val allowControls: Boolean = false,
                                val members: List<JamMember> = emptyList(),
                                val defaultPermissions: JamPermissions = JamPermissions(),
                                val acceptingGuests: Boolean = true, val queueRevision: Long = 0,
                                val entries: List<JamQueueEntry> = emptyList(), val positionMs: Long = 0,
                                val buffering: Boolean = false, val playWhenReady: Boolean = playing)
internal data class JamReply(val error: String = "", val snapshot: JamSnapshot = JamSnapshot(),
                            val revision: Long = 0, val unchanged: Boolean = false,
                            val sessionSecret: String = "")

/** Versioned, length-delimited messages; neither artwork URLs nor account credentials cross the LAN. */
internal object JamProtocol {
    const val VERSION = "3"
    // v3 distinguishes buffered intent from audible playback. Old clients fail closed.
    private const val MAGIC = 0x52594a33
    const val MAX_QUEUE = 1_000
    private const val MAX_RESPONSE = 2 * 1024 * 1024
    private const val MAX_REQUEST = 32_768
    const val MAX_AVATAR = 16_384

    fun readRequest(input: InputStream): JamRequest = readFrame(input, MAX_REQUEST) { stream ->
        val command = JamCommand.entries.getOrNull(stream.readUnsignedByte()) ?: error("Command")
        val secret = stream.readUTF().also { require(it.matches(Regex("[a-f0-9]{64}"))) }
        val member = stream.readUTF().also { require(it.matches(Regex("[a-f0-9]{32}"))) }
        val requestId = stream.readUTF().also { require(it.matches(Regex("[a-f0-9]{32}"))) }
        val revision = stream.readLong().also { require(it >= -1) }
        val track = if (command == JamCommand.ADD) readTrack(stream) else null
        val profile = if (command == JamCommand.JOIN || command == JamCommand.CONNECT) readProfile(stream) else null
        val queueRevision = stream.readLong().also { require(it >= -1) }
        val entry = readEntryId(stream)
        val before = readEntryId(stream)
        val position = stream.readLong().also { require(it in 0..86_400_000L) }
        JamRequest(command, secret, member, requestId, track, revision, profile, queueRevision, entry, before, position)
    }

    fun writeRequest(output: OutputStream, request: JamRequest) = writeFrame(output, MAX_REQUEST) {
        writeByte(request.command.ordinal)
        writeUTF(request.secret)
        writeUTF(request.member)
        writeUTF(request.requestId)
        writeLong(request.knownRevision)
        if (request.command == JamCommand.ADD) writeTrack(this, requireNotNull(request.track))
        if (request.command == JamCommand.JOIN || request.command == JamCommand.CONNECT)
            writeProfile(this, requireNotNull(request.profile))
        require(request.queueRevision >= -1 && request.positionMs in 0..86_400_000L)
        writeLong(request.queueRevision)
        writeEntryId(this, request.entry)
        writeEntryId(this, request.before)
        writeLong(request.positionMs)
    }

    fun readReply(input: InputStream): JamReply = readFrame(input, MAX_RESPONSE) { stream ->
        val error = stream.readUTF().also { require(it.length <= 32) }
        val revision = stream.readLong().also { require(it >= 0) }
        val unchanged = stream.readBoolean()
        val guests = stream.readInt().also { require(it in 0..12) }
        val allowControls = stream.readBoolean()
        val playing = stream.readBoolean()
        val index = stream.readInt()
        val count = stream.readInt().also { require(it in 0..MAX_QUEUE) }
        require(index in -1 until count)
        val tracks = List(count) { readTrack(stream) }
        val memberCount = stream.readUnsignedByte().also { require(it <= 13) }
        val members = List(memberCount) {
            val id = stream.readUTF().also { require(it.matches(Regex("[a-f0-9]{32}"))) }
            val host = stream.readBoolean()
            val profile = readProfile(stream)
            JamMember(id, profile.name, profile.avatar, host, readPermissions(stream))
        }
        require(members.map { it.id }.distinct().size == members.size)
        val sessionSecret = stream.readUTF().also {
            require(it.isEmpty() || it.matches(Regex("[a-f0-9]{64}")))
        }
        val defaults = readPermissions(stream)
        val acceptingGuests = stream.readBoolean()
        val queueRevision = stream.readLong().also { require(it >= 0) }
        val entryCount = stream.readInt().also { require(it == 0 || it == count) }
        val entries = List(entryCount) {
            val key = readEntryId(stream).also { require(it.isNotEmpty()) }
            val addedBy = readEntryId(stream).also { require(it.isNotEmpty()) }
            val name = stream.readUTF().also { require(it.length <= 40) }
            JamQueueEntry(key, addedBy, name)
        }
        require(entries.map { it.key }.distinct().size == entries.size)
        val positionMs = stream.readLong().also { require(it in 0..86_400_000L) }
        val buffering = stream.readBoolean()
        val playWhenReady = stream.readBoolean()
        JamReply(error, JamSnapshot(tracks, index, playing, guests, allowControls, members, defaults,
            acceptingGuests, queueRevision, entries, positionMs, buffering, playWhenReady),
            revision, unchanged, sessionSecret)
    }

    fun writeReply(output: OutputStream, reply: JamReply) = writeFrame(output, MAX_RESPONSE) {
        writeUTF(reply.error)
        writeLong(reply.revision)
        writeBoolean(reply.unchanged)
        writeInt(reply.snapshot.guests)
        writeBoolean(reply.snapshot.allowControls)
        writeBoolean(reply.snapshot.playing)
        writeInt(reply.snapshot.index)
        writeInt(reply.snapshot.tracks.size)
        reply.snapshot.tracks.forEach { writeTrack(this, it) }
        require(reply.snapshot.members.size <= 13)
        writeByte(reply.snapshot.members.size)
        reply.snapshot.members.forEach { member ->
            writeUTF(member.id)
            writeBoolean(member.host)
            writeProfile(this, JamProfile(member.name, member.avatar))
            writePermissions(this, member.permissions)
        }
        require(reply.sessionSecret.isEmpty() || reply.sessionSecret.matches(Regex("[a-f0-9]{64}")))
        writeUTF(reply.sessionSecret)
        writePermissions(this, reply.snapshot.defaultPermissions)
        writeBoolean(reply.snapshot.acceptingGuests)
        writeLong(reply.snapshot.queueRevision)
        require(reply.snapshot.entries.isEmpty() || reply.snapshot.entries.size == reply.snapshot.tracks.size)
        writeInt(reply.snapshot.entries.size)
        reply.snapshot.entries.forEach { entry ->
            require(entry.key.isNotEmpty() && entry.addedBy.isNotEmpty())
            writeEntryId(this, entry.key)
            writeEntryId(this, entry.addedBy)
            writeUTF(entry.name.take(40))
        }
        writeLong(reply.snapshot.positionMs.coerceIn(0, 86_400_000L))
        writeBoolean(reply.snapshot.buffering)
        writeBoolean(reply.snapshot.playWhenReady)
    }

    private fun readEntryId(input: DataInputStream): String = input.readUTF().also {
        require(it.isEmpty() || it.matches(Regex("[a-f0-9]{32}")))
    }

    private fun writeEntryId(output: DataOutputStream, value: String) {
        require(value.isEmpty() || value.matches(Regex("[a-f0-9]{32}")))
        output.writeUTF(value)
    }

    private fun readPermissions(input: DataInputStream) = JamPermissions(
        input.readBoolean(), input.readBoolean(), input.readBoolean())

    private fun writePermissions(output: DataOutputStream, value: JamPermissions) {
        output.writeBoolean(value.add)
        output.writeBoolean(value.editQueue)
        output.writeBoolean(value.playback)
    }

    private fun readProfile(input: DataInputStream): JamProfile {
        val name = input.readUTF().also { require(it.length <= 40) }
        val count = input.readInt().also { require(it in 0..MAX_AVATAR) }
        return JamProfile(name, ByteArray(count).also(input::readFully))
    }

    private fun writeProfile(output: DataOutputStream, profile: JamProfile) {
        require(profile.avatar.size <= MAX_AVATAR)
        output.writeUTF(profile.name.take(40))
        output.writeInt(profile.avatar.size)
        output.write(profile.avatar)
    }

    private fun readTrack(input: DataInputStream): StreamingTrack {
        val id = input.readUTF().also { require(StreamingUrls.isVideoId(it)) }
        val title = input.readUTF().also { require(it.length <= 160) }
        val artist = input.readUTF().also { require(it.length <= 100) }
        val duration = input.readLong().also { require(it in 0..86_400_000L) }
        return StreamingTrack(id, title, artist, duration, "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    }

    private fun writeTrack(output: DataOutputStream, track: StreamingTrack) {
        require(StreamingUrls.isVideoId(track.id))
        output.writeUTF(track.id)
        output.writeUTF(track.title.take(160))
        output.writeUTF(track.artist.take(100))
        output.writeLong(track.durationMs.coerceIn(0L, 86_400_000L))
    }

    private fun <T> readFrame(input: InputStream, limit: Int, read: (DataInputStream) -> T): T {
        val stream = DataInputStream(input)
        val size = stream.readInt()
        require(size in 4..limit)
        val bytes = ByteArray(size)
        stream.readFully(bytes)
        val body = DataInputStream(ByteArrayInputStream(bytes))
        require(body.readInt() == MAGIC)
        return read(body).also { require(body.available() == 0) }
    }

    private fun writeFrame(output: OutputStream, limit: Int, write: DataOutputStream.() -> Unit) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply { writeInt(MAGIC); write() }
        require(bytes.size() <= limit)
        DataOutputStream(output).apply { writeInt(bytes.size()); bytes.writeTo(this); flush() }
    }
}
