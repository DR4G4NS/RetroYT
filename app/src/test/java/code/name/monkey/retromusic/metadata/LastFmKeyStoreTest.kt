package code.name.monkey.retromusic.metadata

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LastFmKeyStoreTest {
    @Test fun encryptedKeySurvivesRecreationAndCanBeRemoved() {
        val file = Files.createTempDirectory("byok").resolve("key").toFile()
        val cipherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = LastFmKeyStore(file) { cipherKey }
        val apiKey = "a".repeat(32)
        assertNull(store.read())
        store.save(apiKey)
        assertFalse(file.readBytes().toString(Charsets.UTF_8).contains(apiKey))
        assertEquals(apiKey, LastFmKeyStore(file) { cipherKey }.read())
        val firstCiphertext = file.readBytes()
        store.save(apiKey)
        assertFalse(firstCiphertext.contentEquals(file.readBytes()))
        store.clear()
        assertNull(store.read())
        assertFalse(file.exists())
    }

    @Test fun corruptedOrUnavailableKeyDisablesLastFmInsteadOfCrashing() {
        val file = Files.createTempDirectory("byok").resolve("key").toFile()
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = LastFmKeyStore(file) { key }
        store.save("b".repeat(32))
        val changed = file.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        file.writeBytes(changed)
        assertNull(store.read())
        assertNull(LastFmKeyStore(file) { error("keystore unavailable") }.read())
    }

    @Test fun invalidInputDoesNotOverwriteExistingKey() {
        val file = Files.createTempDirectory("byok").resolve("key").toFile()
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = LastFmKeyStore(file) { key }
        store.save("c".repeat(32))
        try { store.save("not a key"); fail() } catch (_: IllegalArgumentException) { }
        assertEquals("c".repeat(32), store.read())
    }
}
