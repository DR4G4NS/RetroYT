package code.name.monkey.retromusic.streaming.jam

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class JamRole { NONE, HOST, GUEST }

data class JamState(
    val role: JamRole = JamRole.NONE,
    val connecting: Boolean = false,
    val invitation: String = "",
    val tracks: List<StreamingTrack> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val playWhenReady: Boolean = false,
    val guests: Int = 0,
    val allowControls: Boolean = false,
    val members: List<JamMember> = emptyList(),
    val memberId: String = "",
    val permissions: JamPermissions = JamPermissions(),
    val defaultPermissions: JamPermissions = JamPermissions(),
    val acceptingGuests: Boolean = true,
    val queueRevision: Long = 0,
    val entries: List<JamQueueEntry> = emptyList(),
    val positionMs: Long = 0,
    val error: Int? = null,
    val message: Int? = null
) {
    val active get() = role != JamRole.NONE
    val canAdd get() = active && (role == JamRole.HOST || permissions.add)
    val canEditQueue get() = active && (role == JamRole.HOST || permissions.editQueue)
    val canControlPlayback get() = active && (role == JamRole.HOST || permissions.playback)
}

/** State and explicit commands only. JamService owns every socket, job and media controller. */
class JamRepository(private val context: Context) {
    internal val mutableState = MutableStateFlow(JamState())
    val state = mutableState.asStateFlow()

    fun host() = start("host")
    fun join(invitation: String): Boolean {
        if (JamInvite.parse(invitation) == null) return false
        start("join", invitation)
        return true
    }
    fun joinNearby(session: JamNearbySession) {
        val target = JamInvite(session.address, session.port, session.id).toString()
        if (JamInvite.parse(target) != null) start("connect", target)
    }
    fun stop() {
        if (state.value.active || state.value.connecting)
            context.startService(Intent(context, JamService::class.java).setAction("stop"))
    }
    fun add(track: StreamingTrack) {
        if (!state.value.active) return
        if (!state.value.canAdd) {
            mutableState.value = state.value.copy(error = R.string.jam_add_disabled, message = null)
            return
        }
        command("add", Intent().putExtra("id", track.id).putExtra("title", track.title.take(160))
            .putExtra("artist", track.artist.take(100)).putExtra("duration", track.durationMs))
    }
    fun playPause() = command(if (state.value.playWhenReady) "pause" else "play")
    fun next() = command("next")
    fun previous() = command("previous")
    fun defaults(permissions: JamPermissions) = hostCommand("defaults", permissionExtras(permissions))
    fun permissions(member: String, permissions: JamPermissions) = hostCommand("permissions",
        permissionExtras(permissions).putExtra("member", member))
    fun acceptingGuests(enabled: Boolean) = hostCommand("admission", Intent().putExtra("enabled", enabled))
    fun removeMember(member: String) = hostCommand("remove_member", Intent().putExtra("member", member))
    fun removeAllMembers() = hostCommand("remove_all")
    fun remove(entry: String, revision: Long = state.value.queueRevision) = queueCommand("remove", entry, revision = revision)
    /** Empty before means move to the end. Stable entry IDs avoid removing the wrong duplicate. */
    fun move(entry: String, before: String, revision: Long = state.value.queueRevision) = queueCommand("move", entry, before, revision)
    fun select(entry: String, revision: Long = state.value.queueRevision) = queueCommand("select", entry, revision = revision)
    fun seek(positionMs: Long, entry: String = state.value.entries.getOrNull(state.value.index)?.key.orEmpty(),
             revision: Long = state.value.queueRevision) = command("seek", Intent().putExtra("position", positionMs.coerceAtLeast(0))
        .putExtra("entry", entry).putExtra("queueRevision", revision))
    fun clearFeedback() { mutableState.value = state.value.copy(error = null, message = null) }

    private fun queueCommand(action: String, entry: String, before: String = "", revision: Long = state.value.queueRevision) = command(action,
        Intent().putExtra("entry", entry).putExtra("before", before).putExtra("queueRevision", revision))

    private fun permissionExtras(value: JamPermissions) = Intent().putExtra("add", value.add)
        .putExtra("edit", value.editQueue).putExtra("playback", value.playback)

    private fun hostCommand(action: String, extras: Intent = Intent()) {
        if (state.value.role == JamRole.HOST) command(action, extras)
    }

    private fun start(action: String, invitation: String = "") {
        if (state.value.active || state.value.connecting) return
        mutableState.value = JamState(connecting = true)
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, JamService::class.java)
                .setAction(action).putExtra("invitation", invitation))
        }.onFailure { mutableState.value = JamState(error = code.name.monkey.retromusic.R.string.jam_start_failed) }
    }

    private fun command(action: String, extras: Intent = Intent()) {
        if (!state.value.active) return
        context.startService(extras.setClass(context, JamService::class.java).setAction(action))
    }
}
