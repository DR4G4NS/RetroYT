package code.name.monkey.retromusic.streaming.jam

import java.security.MessageDigest

/** Host-owned identities. A shared invitation is never a playback credential. */
internal class JamHostAccess {
    data class Guest(val profile: JamProfile, val credential: String,
                     var permissions: JamPermissions, var lastSeen: Long)
    val members = LinkedHashMap<String, Guest>()
    private val sleeping = LinkedHashMap<String, Guest>()
    private val removed = LinkedHashSet<String>()

    fun join(id: String, profile: JamProfile, secret: String, invitation: String, discovery: String,
             nearby: Boolean, accepting: Boolean, defaults: JamPermissions, now: Long): Pair<String, Guest?> {
        if (id in removed) return "removed" to null
        (members[id] ?: sleeping[id])?.let { existing ->
            if (!sameSecret(secret, existing.credential)) return "denied" to null
            if (id !in members && members.size >= MAX_GUESTS) return "full" to null
            sleeping.remove(id)
            members[id] = existing
            existing.lastSeen = now
            return "" to existing
        }
        if (!sameSecret(secret, if (nearby) discovery else invitation)) return "denied" to null
        if (!accepting) return "locked" to null
        if (members.size >= MAX_GUESTS) return "full" to null
        val guest = Guest(profile, jamToken(), defaults, now)
        members[id] = guest
        return "" to guest
    }

    fun authenticate(id: String, secret: String, now: Long): Guest? = members[id]?.takeIf {
        sameSecret(secret, it.credential)
    }?.also { it.lastSeen = now }

    fun wasRemoved(id: String) = id in removed
    fun canResume(id: String, secret: String) = sleeping[id]?.let { sameSecret(secret, it.credential) } == true

    fun defaults(permissions: JamPermissions) {
        (members.values + sleeping.values).forEach { it.permissions = permissions }
    }

    fun remove(id: String) {
        members.remove(id)
        sleeping.remove(id)
        removed.add(id)
        while (removed.size > 256) removed.remove(removed.first())
    }

    fun removeAll() { (members.keys + sleeping.keys).toSet().forEach(::remove) }

    fun expire(now: Long): Boolean {
        val expired = members.filterValues { now - it.lastSeen > LEASE_MS }
        expired.forEach { (id, guest) -> members.remove(id); sleeping[id] = guest }
        sleeping.entries.removeAll { now - it.value.lastSeen > RESUME_MS }
        while (sleeping.size > 128) sleeping.remove(sleeping.keys.first())
        return expired.isNotEmpty()
    }

    private fun sameSecret(actual: String, expected: String) = actual.isNotEmpty() && expected.isNotEmpty() &&
        MessageDigest.isEqual(actual.toByteArray(Charsets.US_ASCII), expected.toByteArray(Charsets.US_ASCII))

    companion object {
        const val MAX_GUESTS = 12
        const val LEASE_MS = 60_000L
        const val RESUME_MS = 300_000L
    }
}
