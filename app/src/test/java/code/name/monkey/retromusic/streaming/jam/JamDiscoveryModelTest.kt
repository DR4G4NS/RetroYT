package code.name.monkey.retromusic.streaming.jam

import org.junit.Assert.*
import org.junit.Test

class JamDiscoveryModelTest {
    private val sessionId = "1a".repeat(32)
    private fun attributes(name: String = "Sala de Ana") = mapOf(
        "v" to JamProtocol.VERSION.toByteArray(), "sid" to sessionId.toByteArray(), "name" to name.toByteArray())

    @Test fun `private hosts preserve their public session identity and endpoint`() {
        for (address in listOf("10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.1.2")) {
            for (port in listOf(1024, 45123, 65535)) {
                assertEquals(JamNearbySession(sessionId, "Sala de Ana", address, port),
                    JamNearbySession.parse(address, port, attributes()))
            }
        }
    }

    @Test fun `public loopback hostnames and out of range ports are rejected`() {
        for (address in listOf("8.8.8.8", "127.0.0.1", "0.0.0.0", "172.15.0.1", "172.32.0.1",
            "192.168.0.256", "192.168.01.2", "localhost", "10.0.0.1.example.com", "::1", "")) {
            assertNull(address, JamNearbySession.parse(address, 45123, attributes()))
        }
        for (port in listOf(-1, 0, 80, 1023, 65536, Int.MAX_VALUE)) {
            assertNull(JamNearbySession.parse("192.168.1.2", port, attributes()))
        }
    }

    @Test fun `advertisements require the exact version and a complete lowercase public ID`() {
        assertNull(JamNearbySession.parse("10.0.0.1", 45123, attributes() - "v"))
        assertNull(JamNearbySession.parse("10.0.0.1", 45123, attributes() - "sid"))
        for (version in listOf("", "0", "1", "2", "03", "3\u0000")) {
            assertNull(JamNearbySession.parse("10.0.0.1", 45123,
                attributes() + ("v" to version.toByteArray())))
        }
        for (id in listOf("a".repeat(63), "a".repeat(65), "A".repeat(64), "g".repeat(64), "é".repeat(32))) {
            assertNull(JamNearbySession.parse("10.0.0.1", 45123,
                attributes() + ("sid" to id.toByteArray())))
        }
    }

    @Test fun `unicode labels are decoded strictly sanitized and bounded`() {
        val unicode = "Música 演奏 🎵"
        assertEquals(unicode, JamNearbySession.parse("10.0.0.1", 45123, attributes(unicode))?.name)
        assertEquals("Ana Luis", JamNearbySession.parse("10.0.0.1", 45123, attributes(" \u0000Ana\nLuis\t "))?.name)
        assertEquals("a".repeat(40), JamNearbySession.parse("10.0.0.1", 45123, attributes("a".repeat(160)))?.name)
        assertNull(JamNearbySession.parse("10.0.0.1", 45123, attributes("a".repeat(161))))
        assertNull(JamNearbySession.parse("10.0.0.1", 45123,
            attributes() + ("name" to byteArrayOf(0xc3.toByte(), 0x28))))
        assertEquals("a".repeat(39), JamNearbySession.parse("10.0.0.1", 45123,
            attributes("a".repeat(39) + "🎵"))?.name)
    }

    @Test fun `missing or blank names use the brand and unknown attributes are ignored`() {
        for (attributes in listOf(attributes() - "name", attributes(""), attributes(" \n\u0000\t"))) {
            assertEquals("RetroYT", JamNearbySession.parse("10.0.0.1", 45123, attributes)?.name)
        }
        val known = JamNearbySession.parse("10.0.0.1", 45123, attributes())
        assertEquals(known, JamNearbySession.parse("10.0.0.1", 45123,
            attributes() + ("future" to byteArrayOf(0xff.toByte()))))
    }
}
