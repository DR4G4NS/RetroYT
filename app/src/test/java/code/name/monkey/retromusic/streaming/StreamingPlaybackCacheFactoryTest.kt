package code.name.monkey.retromusic.streaming

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(UnstableApi::class)
class StreamingPlaybackCacheFactoryTest {
    @Test fun nativeSourceConstructionBindsTheCustomWriteSinkToThePlaybackCache() {
        val cache = Proxy.newProxyInstance(Cache::class.java.classLoader,
            arrayOf(Cache::class.java)) { _, method, _ ->
            error("Construction should not read the cache index: ${method.name}")
        } as Cache
        val upstream = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long = error("Construction should not open upstream")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = error("Unexpected upstream read")
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        val previousLogLevel = Log.getLogLevel()
        try {
            // The real 256 KiB sink warns through android.util.Log, which is mocked on the host.
            Log.setLogLevel(Log.LOG_LEVEL_OFF)
            val source = streamingPlaybackCacheSourceFactory(cache, DataSource.Factory { upstream })
                .createDataSource()
            // An upstream makes Media3 construct its actual write sink here. Omitting setCache
            // on that custom factory throws before this assertion, as it did on the device.
            assertNotNull(source)
            source.close()
        } finally {
            Log.setLogLevel(previousLogLevel)
        }
    }
}
