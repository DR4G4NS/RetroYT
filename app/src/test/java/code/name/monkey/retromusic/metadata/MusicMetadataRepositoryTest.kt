package code.name.monkey.retromusic.metadata

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class MusicMetadataRepositoryTest {
    private val artistJson = """{"artists":[{"name":"Example","score":100,"type":"Group","country":"MX"}]}"""
    private val albumJson = """{"release-groups":[{"id":"12345678-1234-1234-1234-123456789abc","title":"Record","score":100,"primary-type":"Album","first-release-date":"2020","artist-credit":[{"artist":{"name":"Example"}}]}]}"""
    private class Keys(var value: String? = null) : LastFmKeyAccess {
        override fun read() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }
    private fun response(request: okhttp3.Request, body: String, code: Int = 200): Response = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .body(body.toResponseBody("application/json".toMediaType())).build()

    @Test fun noKeyNeverContactsLastFmAndCachesPublicMetadata() = runBlocking {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            assertEquals("musicbrainz.org", it.request().url.host)
            assertNull(it.request().url.queryParameter("api_key"))
            requests.incrementAndGet()
            response(it.request(), artistJson)
        }.build()
        val repo = MusicMetadataRepository(Keys(), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), musicBrainzIntervalMs = 0)
        assertEquals("MX", repo.artist("Example", "es").facts.last().value)
        assertNull(repo.artist("Example", "es").listeners)
        assertEquals(1, requests.get())
    }

    @Test fun byokEnrichesPublicMetadataAndRemovingItStopsLastFmIncludingCachedStats() = runBlocking {
        val keys = Keys("a".repeat(32))
        val lastFm = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            val request = it.request()
            if (request.url.host == "musicbrainz.org") response(request, artistJson) else {
                assertEquals(keys.value, request.url.queryParameter("api_key"))
                lastFm.incrementAndGet()
                response(request, """{"artist":{"bio":{"content":"Biography"},"stats":{"listeners":"123","playcount":"oops"}}}""")
            }
        }.build()
        val directory = Files.createTempDirectory("metadata-test").toFile()
        val repo = MusicMetadataRepository(keys, MetadataHttp(client, "RetroYT-test"), directory, musicBrainzIntervalMs = 0)
        val rich = repo.artist("Example", "es")
        assertEquals("Biography", rich.descriptionHtml)
        assertEquals(123L, rich.listeners)
        assertNull(rich.playCount)
        assertEquals(listOf("MusicBrainz", "Last.fm"), rich.sources)
        assertFalse(directory.walk().filter { it.isFile }.any { it.name.contains(keys.value!!) || it.readText().contains(keys.value!!) })
        keys.clear()
        val basic = repo.artist("Example", "es")
        assertNull(basic.descriptionHtml)
        assertNull(basic.listeners)
        assertEquals(1, lastFm.get())
    }

    @Test fun missingTranslationRetriesWithoutLanguageAndCachesFallback() = runBlocking {
        for (bio in listOf("""{"content":""}""", """{"content":"   "}""", "{}")) {
            val languages = mutableListOf<String?>()
            var allowed = true
            val client = OkHttpClient.Builder().addInterceptor {
                val request = it.request()
                if (request.url.host == "musicbrainz.org") response(request, artistJson) else {
                    val language = request.url.queryParameter("lang")
                    languages.add(language)
                    response(request, if (language != null)
                        """{"artist":{"bio":$bio,"stats":{"listeners":"123","playcount":"456"}}}""" else
                        """{"artist":{"bio":{"content":"English biography"},"stats":{"listeners":"999"}}}""")
                }
            }.build()
            val repo = MusicMetadataRepository(Keys("a".repeat(32)), MetadataHttp(client, "RetroYT-test"),
                Files.createTempDirectory("metadata-test").toFile(), networkAllowed = { allowed }, musicBrainzIntervalMs = 0)
            val rich = repo.artist("Example", "es")
            assertEquals("English biography", rich.descriptionHtml)
            assertEquals(123L, rich.listeners)
            assertEquals(456L, rich.playCount)
            assertEquals(listOf("MusicBrainz", "Last.fm"), rich.sources)
            assertEquals(listOf("es", null), languages)
            assertEquals(rich, repo.artist("Example", "es"))
            assertEquals("English biography", repo.artist("Example", null).descriptionHtml)
            allowed = false
            assertEquals(rich, repo.artist("Example", "es"))
            assertEquals(listOf("es", null), languages)
        }
    }

    @Test fun failedBiographyFallbackPreservesLocalizedStatistics() = runBlocking {
        val languages = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor {
            val request = it.request()
            if (request.url.host == "musicbrainz.org") response(request, artistJson) else {
                val language = request.url.queryParameter("lang")
                languages.add(language)
                if (language == null) response(request, "{}", 503) else
                    response(request, """{"artist":{"bio":{"content":""},"stats":{"listeners":"123","playcount":"456"}}}""")
            }
        }.build()
        val repo = MusicMetadataRepository(Keys("a".repeat(32)), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), musicBrainzIntervalMs = 0)
        val rich = repo.artist("Example", "es")
        assertNull(rich.descriptionHtml)
        assertEquals(123L, rich.listeners)
        assertEquals(456L, rich.playCount)
        assertFalse(rich.facts.isEmpty())
        assertEquals(listOf("es", null), languages)
    }

    @Test fun missingBiographyWithoutLanguageDoesNotRetry() = runBlocking {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            val request = it.request()
            if (request.url.host == "musicbrainz.org") response(request, artistJson) else {
                assertNull(request.url.queryParameter("lang"))
                requests.incrementAndGet()
                response(request, """{"artist":{"bio":{"content":""},"stats":{"listeners":"123"}}}""")
            }
        }.build()
        val repo = MusicMetadataRepository(Keys("a".repeat(32)), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), musicBrainzIntervalMs = 0)
        assertNull(repo.artist("Example", null).descriptionHtml)
        assertEquals(1, requests.get())
    }

    @Test fun albumMatchesArtistAndProvidesCoverArchiveFallback() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { response(it.request(), albumJson) }.build()
        val repo = MusicMetadataRepository(Keys(), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), musicBrainzIntervalMs = 0)
        assertEquals("https://coverartarchive.org/release-group/12345678-1234-1234-1234-123456789abc/front-500",
            repo.album("Example", "Record").coverUrl)
        assertTrue(repo.album("Different artist", "Record").facts.isEmpty())
    }

    @Test fun punctuationInArtistAndAlbumNamesCannotReuseAnotherAlbumsCache() = runBlocking {
        val requests = AtomicInteger()
        val first = albumJson.replace("Example", "A:B").replace("Record", "C")
        val second = albumJson.replace("Example", "A").replace("Record", "B:C")
            .replace("123456789abc", "123456789abd")
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            response(it.request(), if (it.request().url.queryParameter("query")!!.contains("releasegroup:\"C\"")) first else second)
        }.build()
        val repo = MusicMetadataRepository(Keys(), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), musicBrainzIntervalMs = 0)
        assertNotEquals(repo.album("A:B", "C").coverUrl, repo.album("A", "B:C").coverUrl)
        assertEquals(2, requests.get())
    }

    @Test fun equallyNamedArtistsAreNotSilentlyMisidentified() {
        val json = com.google.gson.JsonParser.parseString("""{"artists":[{"name":"Example","score":100,"country":"MX"},{"name":"Example","score":100,"country":"US"}]}""").asJsonObject
        assertEquals(MusicMetadata(), MusicMetadataParser.artist(json, "Example"))
    }

    @Test fun failuresRemainOptionalAndNeverInventStatistics() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { response(it.request(), "invalid", 503) }.build()
        val repo = MusicMetadataRepository(Keys("invalid"), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), musicBrainzIntervalMs = 0)
        assertEquals(MusicMetadata(), repo.artist("Example", "es"))
    }

    @Test fun disabledNetworkMakesNoRequests() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("network disabled") }.build()
        val repo = MusicMetadataRepository(Keys("a".repeat(32)), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), networkAllowed = { false })
        assertEquals(MusicMetadata(), repo.artist("Example", "es"))
    }

    @Test fun concurrentRequestsForSameArtistShareTheCachedResult() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            response(it.request(), artistJson)
        }.build()
        val repo = MusicMetadataRepository(Keys(), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), musicBrainzIntervalMs = 0)
        coroutineScope { List(5) { async { repo.artist("Example", "es") } }.awaitAll() }
        assertEquals(1, calls.get())
    }

    @Test fun expiredCacheIsUsedWhenProviderFailsButNotAfterSevenDays() = runBlocking {
        var clock = 1L
        var failed = false
        val client = OkHttpClient.Builder().addInterceptor {
            response(it.request(), if (failed) "{}" else artistJson, if (failed) 500 else 200)
        }.build()
        val repo = MusicMetadataRepository(Keys(), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), now = { clock }, musicBrainzIntervalMs = 0)
        assertFalse(repo.artist("Example", null).facts.isEmpty())
        failed = true
        clock += 2 * 24 * 60 * 60 * 1000L
        assertFalse(repo.artist("Example", null).facts.isEmpty())
        clock += 6 * 24 * 60 * 60 * 1000L
        assertTrue(repo.artist("Example", null).facts.isEmpty())
    }

    @Test fun providerCanProhibitCaching() = runBlocking {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            response(it.request(), artistJson).newBuilder().header("Cache-Control", "no-store").build()
        }.build()
        val directory = Files.createTempDirectory("metadata-test").toFile()
        val repo = MusicMetadataRepository(Keys(), MetadataHttp(client, "RetroYT-test"), directory, musicBrainzIntervalMs = 0)
        assertFalse(repo.artist("Example", null).facts.isEmpty())
        assertFalse(repo.artist("Example", null).facts.isEmpty())
        assertEquals(2, requests.get())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun explicitExpiryIsRespectedAndExpiredDataIsNotShownOffline() = runBlocking {
        var clock = 1L
        var allowed = true
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            response(it.request(), artistJson).newBuilder().header("Cache-Control", "max-age=60, must-revalidate").build()
        }.build()
        val repo = MusicMetadataRepository(Keys(), MetadataHttp(client, "RetroYT-test"),
            Files.createTempDirectory("metadata-test").toFile(), networkAllowed = { allowed }, now = { clock }, musicBrainzIntervalMs = 0)
        assertFalse(repo.artist("Example", null).facts.isEmpty())
        clock += 59_000
        assertFalse(repo.artist("Example", null).facts.isEmpty())
        assertEquals(1, requests.get())
        clock += 2_000
        allowed = false
        assertTrue(repo.artist("Example", null).facts.isEmpty())
        allowed = true
        assertFalse(repo.artist("Example", null).facts.isEmpty())
        assertEquals(2, requests.get())
    }
}
