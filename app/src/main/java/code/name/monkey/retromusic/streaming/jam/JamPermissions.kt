package code.name.monkey.retromusic.streaming.jam

/** Separate capabilities: adding a song never grants access to playback or someone else's queue. */
data class JamPermissions(
    val add: Boolean = true,
    val editQueue: Boolean = false,
    val playback: Boolean = false
) {
    internal fun allows(command: JamCommand): Boolean = when (command) {
        JamCommand.ADD -> add
        JamCommand.MOVE, JamCommand.REMOVE -> editQueue
        JamCommand.PLAY, JamCommand.PAUSE, JamCommand.NEXT, JamCommand.PREVIOUS,
        JamCommand.SELECT, JamCommand.SEEK -> playback
        JamCommand.STATE, JamCommand.LEAVE -> true
        JamCommand.JOIN, JamCommand.CONNECT -> false
    }

    companion object { val HOST = JamPermissions(true, true, true) }
}

/** Entry identity survives moves and distinguishes two copies of the same video. */
data class JamQueueEntry(val key: String, val addedBy: String, val name: String)

internal object JamQueuePolicy {
    fun validate(command: JamCommand, entries: List<JamQueueEntry>, revision: Long,
                 expectedRevision: Long, entry: String, before: String): String {
        if (command != JamCommand.REMOVE && command != JamCommand.MOVE && command != JamCommand.SELECT &&
            command != JamCommand.SEEK) return ""
        if (revision != expectedRevision) return "queue_changed"
        if (entries.none { it.key == entry }) return "queue_changed"
        if (command == JamCommand.MOVE && (before == entry ||
                (before.isNotEmpty() && entries.none { it.key == before }))) return "queue_changed"
        return ""
    }
}
