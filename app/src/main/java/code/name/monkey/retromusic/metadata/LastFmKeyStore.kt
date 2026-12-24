package code.name.monkey.retromusic.metadata

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface LastFmKeyAccess {
    fun read(): String?
    fun save(value: String)
    fun clear()
}

/** Never uses SharedPreferences, saved UI state, or the app's backup/export directories. */
class LastFmKeyStore internal constructor(
    private val file: File,
    private val secretKey: () -> SecretKey
) : LastFmKeyAccess {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "lastfm-key-v1"), ::androidKey)

    @Synchronized override fun read(): String? = try {
        val bytes = AtomicFile(file).readFully()
        if (bytes.size !in 30..256 || bytes[0] != 1.toByte()) null else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            cipher.updateAAD(AAD)
            cipher.doFinal(bytes.copyOfRange(13, bytes.size)).toString(Charsets.UTF_8)
                .takeIf(::isLastFmKey)
        }
    } catch (_: Exception) { null }

    @Synchronized override fun save(value: String) {
        val key = value.trim()
        require(isLastFmKey(key)) { "Invalid Last.fm key" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(AAD)
        val encrypted = byteArrayOf(1) + cipher.iv + cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(encrypted); atomic.finishWrite(output) }
        catch (failure: Exception) { atomic.failWrite(output); throw failure }
    }

    @Synchronized override fun clear() { AtomicFile(file).delete() }

    private companion object {
        val AAD = "RetroYT.LastFmKey.v1".toByteArray(Charsets.UTF_8)
        @Synchronized fun androidKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val alias = "retroyt.lastfm.v1"
            (store.getKey(alias, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            }.generateKey()
        }
    }
}

fun isLastFmKey(value: String): Boolean = value.matches(Regex("[a-fA-F0-9]{32}"))
