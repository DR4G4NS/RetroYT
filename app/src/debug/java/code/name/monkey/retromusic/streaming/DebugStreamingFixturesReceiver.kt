package code.name.monkey.retromusic.streaming

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Debug source set only. The manifest requires android.permission.DUMP, held by adb shell.
 * No network content, user library, credentials or release behavior is changed by this receiver.
 */
class DebugStreamingFixturesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DebugStreamingFixtures.ACTION) return
        val pending = goAsync()
        val application = context.applicationContext
        val enabled = intent.getBooleanExtra(DebugStreamingFixtures.ENABLED, false)
        val receiverScope = CoroutineScope(Dispatchers.IO)
        receiverScope.launch {
            try {
                if (enabled) createFixtures(application)
                val preferences = application.getSharedPreferences(
                    DebugStreamingFixtures.PREFERENCES, Context.MODE_PRIVATE
                )
                if (!preferences.edit().putBoolean(DebugStreamingFixtures.ENABLED, enabled).commit()) {
                    throw IOException("Cannot persist the debug fixture mode")
                }
                Log.i(TAG, "Local streaming fixtures enabled=$enabled")
            } catch (failure: Exception) {
                Log.e(TAG, "Cannot configure local streaming fixtures", failure)
            } finally {
                pending.finish()
                receiverScope.cancel()
            }
        }
    }

    private fun createFixtures(context: Context) {
        val directory = File(context.filesDir, DebugStreamingFixtures.DIRECTORY)
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Cannot create the debug fixture directory")
        }
        DebugStreamingFixtures.catalogue.forEachIndexed { index, track ->
            val file = File(directory, "${track.id}.wav")
            val seconds = (track.durationMs / 1_000).toInt()
            val dataSize = seconds * DebugStreamingFixtures.SAMPLE_RATE * 2
            if (file.isFile && file.length() == 44L + dataSize) return@forEachIndexed
            writeWave(file, seconds, 220 * (index + 1))
        }
    }

    private fun writeWave(file: File, durationSeconds: Int, frequencyHz: Int) {
        val sampleRate = DebugStreamingFixtures.SAMPLE_RATE
        val byteRate = sampleRate * 2 // One channel, signed 16-bit little endian PCM.
        val dataSize = byteRate * durationSeconds
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII)); put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16); putShort(1); putShort(1); putInt(sampleRate); putInt(byteRate)
            putShort(2); putShort(16); put("data".toByteArray(Charsets.US_ASCII)); putInt(dataSize)
        }.array()
        // Generate one continuous integer-frequency second, then reuse it; no large sample array.
        val oneSecond = ByteBuffer.allocate(byteRate).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(sampleRate) { sample ->
                putShort((sin(2.0 * PI * frequencyHz * sample / sampleRate) * 1_200).toInt().toShort())
            }
        }.array()
        val temporary = File(file.path + ".new")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(header)
                repeat(durationSeconds) { output.write(oneSecond) }
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) throw IOException("Cannot install a debug audio fixture")
        } finally {
            temporary.delete()
        }
    }

    companion object {
        private const val TAG = "StreamingFixtures"
    }
}
