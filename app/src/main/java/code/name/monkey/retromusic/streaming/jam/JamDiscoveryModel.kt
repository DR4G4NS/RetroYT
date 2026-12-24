package code.name.monkey.retromusic.streaming.jam

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A nearby host advertises a public session ID; its private control token is exchanged later. */
data class JamNearbySession(val id: String, val name: String, val address: String, val port: Int) {
    companion object {
        private const val DEFAULT_NAME = "RetroYT"

        fun parse(address: String, port: Int, attributes: Map<String, ByteArray>): JamNearbySession? {
            if (!isPrivateIpv4(address) || port !in 1024..65535) return null
            if (attributes["v"]?.contentEquals(JamProtocol.VERSION.toByteArray(Charsets.US_ASCII)) != true) return null
            val sessionId = attributes["sid"] ?: return null
            if (sessionId.size != 64 || sessionId.any { byte ->
                    byte.toInt() !in '0'.code..'9'.code && byte.toInt() !in 'a'.code..'f'.code
                }) return null
            val nameBytes = attributes["name"] ?: byteArrayOf()
            if (nameBytes.size > 160) return null
            val decoded = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(nameBytes)).toString()
            } catch (_: CharacterCodingException) {
                return null
            }
            val name = decoded.map { if (Character.isISOControl(it)) ' ' else it }.joinToString("")
                .trim().take(40).let {
                    // The label limit must not leave half of a supplementary Unicode character.
                    if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
                }.trim().ifBlank { DEFAULT_NAME }
            return JamNearbySession(String(sessionId, Charsets.US_ASCII), name, address, port)
        }
    }
}
