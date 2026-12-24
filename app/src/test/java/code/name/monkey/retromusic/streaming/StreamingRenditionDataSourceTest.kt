package code.name.monkey.retromusic.streaming

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@OptIn(UnstableApi::class)
class StreamingRenditionDataSourceTest {
    @Test fun cachedRangesAndSignedUrlRefreshKeepTheOffsetAndRejectChangedBytes() {
        val loader = Executors.newSingleThreadExecutor()
        try {
            loader.submit {
                val cache = StreamingPlaybackCache(RuntimeEnvironment.getApplication())
                val bytes = ByteArray(128) { it.toByte() }
                val id = "abcdefghijk"
                var offline = false
                var version = 1
                var signature = 0
                var resolutions = 0
                var status = 0
                var changeVersion = false
                val opens = mutableListOf<Long>()
                val repo = object : StreamingRepository {
                    private fun url() = "https://rr1.googlevideo.com/videoplayback?itag=22&clen=128&lmt=$version&sig=$signature"
                    override suspend fun search(query: String) = emptyList<StreamingTrack>()
                    override fun resolveAudioBlocking(videoId: String): ResolvedStreamingAudio {
                        resolutions++
                        return ResolvedStreamingAudio(url(), "audio/mp4")
                    }
                    override fun resolveVideoBlocking(videoId: String, quality: StreamingQuality): ResolvedStreamingVideo {
                        resolutions++
                        return ResolvedStreamingVideo(url(), "video/mp4")
                    }
                    override fun invalidate(videoId: String) {
                        signature++
                        if (changeVersion) version++
                    }
                }
                val http = DataSource.Factory {
                    val delegate = ByteArrayDataSource(bytes)
                    object : DataSource by delegate {
                        override fun open(dataSpec: DataSpec): Long {
                            opens.add(dataSpec.position)
                            if (status != 0) {
                                val failure = status
                                status = 0
                                throw InvalidResponseCodeException(failure, null, null, emptyMap(), dataSpec, byteArrayOf())
                            }
                            return delegate.open(dataSpec)
                        }
                    }
                }
                fun load(kind: String, offset: Long, size: Int) {
                    val source = StreamingRenditionDataSource(http, cache, repo, id, "fixture", kind,
                        kind == "video", { if (offline) StreamingQuality.DATA_SAVER else StreamingQuality.HIGH },
                        { true }, { offline }) {}
                    val spec = DataSpec.Builder().setUri(Uri.parse(StreamingUrls.watchUrl(id)))
                        .setPosition(offset).setLength(size.toLong()).build()
                    val output = ByteArray(size)
                    try {
                        source.open(spec)
                        var count = 0
                        while (count < size) {
                            val read = source.read(output, count, size - count)
                            assertTrue(read > 0)
                            count += read
                        }
                        assertArrayEquals(bytes.copyOfRange(offset.toInt(), offset.toInt() + size), output)
                    } finally { source.close() }
                }
                for ((kind, expired) in listOf("audio" to 403, "video" to 410)) {
                    load(kind, 0, 32)
                    val first = resolutions
                    load(kind, 0, 16)
                    assertEquals(first, resolutions)
                    opens.clear()
                    status = expired
                    load(kind, 0, 128)
                    assertEquals(listOf(32L, 32L), opens)
                    val complete = resolutions
                    offline = true
                    opens.clear()
                    load(kind, 0, 128)
                    assertEquals(complete, resolutions)
                    assertTrue(opens.isEmpty())
                    offline = false
                }
                assertTrue(cache.clear())
                load("audio", 0, 32)
                changeVersion = true
                status = 403
                try {
                    load("audio", 0, 128)
                    fail("Changed bytes cannot continue at the previous offset")
                } catch (_: StreamingRenditionChanged) { }
            }.get(45, TimeUnit.SECONDS)
        } finally { loader.shutdownNow() }
    }
}
