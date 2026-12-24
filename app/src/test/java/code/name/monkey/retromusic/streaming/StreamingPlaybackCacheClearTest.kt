package code.name.monkey.retromusic.streaming

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.util.TreeSet

@OptIn(UnstableApi::class)
class StreamingPlaybackCacheClearTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun coldClearOpensTheExistingIndexAndRemovesPriorProcessResources() {
        val resources = resources("old-audio", "old-video")
        val files = resources.values.toList()
        var opens = 0
        val cleared = clearStreamingPlaybackCache {
            opens++
            cache(resources)
        }
        assertTrue(cleared)
        assertEquals(1, opens)
        assertTrue(resources.isEmpty())
        assertTrue(files.none(File::exists))
    }

    @Test fun silentFileDeletionFailureDoesNotHideFailureOrPreventOtherResourcesBeingCleared() {
        val resources = resources("locked-audio", "old-video", "old-audio")
        val files = resources.toMap()
        val cleared = clearStreamingPlaybackCache { cache(resources, failedKey = "locked-audio") }
        assertFalse(cleared)
        // SimpleCache removes the span from its index even if the backing file could not be deleted.
        assertTrue(resources.isEmpty())
        assertTrue(files.getValue("locked-audio").exists())
        assertFalse(files.getValue("old-video").exists())
        assertFalse(files.getValue("old-audio").exists())
    }

    @Test fun unavailableCacheCannotReportSuccessfulCleanup() {
        assertFalse(clearStreamingPlaybackCache { null })
    }

    private fun resources(vararg keys: String): MutableMap<String, File> =
        keys.associateWithTo(linkedMapOf()) { temporaryFolder.newFile(it).apply { writeText("cached bytes") } }

    private fun cache(resources: MutableMap<String, File>, failedKey: String? = null): Cache =
        Proxy.newProxyInstance(Cache::class.java.classLoader, arrayOf(Cache::class.java)) { _, method, args ->
            when (method.name) {
                "getKeys" -> resources.keys.toSet()
                "getCachedSpans" -> {
                    val key = args!![0] as String
                    TreeSet<CacheSpan>().apply {
                        resources[key]?.let { add(CacheSpan(key, 0, it.length(), 0, it)) }
                    }
                }
                "removeResource" -> {
                    val key = args!![0] as String
                    val file = resources.remove(key)
                    if (key != failedKey) file?.delete()
                    null
                }
                else -> error("Unexpected cache operation: ${method.name}")
            }
        } as Cache
}
