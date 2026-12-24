package code.name.monkey.retromusic.metadata

import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.security.MessageDigest

/** Local tags/artwork stay authoritative; these optional requests only enrich detail screens. */
class MusicMetadataRepository(
    private val keys: LastFmKeyAccess,
    private val http: MetadataHttp,
    private val directory: File,
    private val networkAllowed: () -> Boolean = { true },
    private val now: () -> Long = System::currentTimeMillis,
    private val musicBrainzIntervalMs: Long = 1000
) {
    private val mutex = Mutex()
    private val gson = Gson()
    private var lastMusicBrainzRequest = Long.MIN_VALUE
    private data class Cached(val savedAt: Long, val lifetimeMs: Long, val allowStale: Boolean, val value: MusicMetadata)
    private data class Fetched(val value: MusicMetadata, val cacheable: Boolean = true, val maxAgeMs: Long? = null, val allowStale: Boolean = true)

    suspend fun artist(name: String, language: String?): MusicMetadata = lookup("artist", name, null, language)
    suspend fun album(artist: String, album: String): MusicMetadata = lookup("album", artist, album, null)

    private suspend fun lookup(kind: String, artist: String, album: String?, language: String?): MusicMetadata =
        withContext(Dispatchers.IO) {
            if (artist.isBlank() || artist.length > 512 || (album != null && (album.isBlank() || album.length > 512))) {
                return@withContext MusicMetadata()
            }
            mutex.withLock {
                val public = cached(gson.toJson(listOf("mb", kind, artist, album))) {
                    musicBrainz(kind, artist, album)
                } ?: MusicMetadata()
                // Reading the encrypted key and all cache I/O happen off the main thread.
                val key = keys.read()?.takeIf(::isLastFmKey) ?: return@withLock public
                val extra = cached(gson.toJson(listOf("lf", digest(key), kind, artist, album, language))) {
                    lastFm(key, artist, album, language)
                } ?: return@withLock public
                val description = if (album == null && !language.isNullOrBlank() && extra.descriptionHtml.isNullOrBlank()) {
                    // Keep the default-language response's cache policy independent of the translation.
                    cached(gson.toJson(listOf("lf", digest(key), kind, artist, album, null))) {
                        lastFm(key, artist, album, null)
                    }?.descriptionHtml ?: extra.descriptionHtml
                } else extra.descriptionHtml
                public.copy(descriptionHtml = description,
                    listeners = extra.listeners, playCount = extra.playCount,
                    sources = (public.sources + extra.sources).distinct())
            }
        }

    private suspend fun cached(identity: String, fetch: suspend () -> Fetched?): MusicMetadata? {
        val file = File(directory, digest(identity) + ".json")
        val cached = try {
            if (file.length() in 1..MAX_CACHE_ENTRY) gson.fromJson(file.readText(), Cached::class.java) else null
        } catch (_: Exception) { null }
        val age = cached?.let { now() - it.savedAt }
        val lifetime = cached?.lifetimeMs ?: DAY
        if (cached != null && age != null && age in 0 until lifetime) return cached.value
        if (!networkAllowed()) return cached?.takeIf { age != null && (age < lifetime || it.allowStale) && age in 0 until 7 * DAY }?.value
        val fresh = try { fetch() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        if (fresh != null) {
            if (!fresh.cacheable) { file.delete(); return fresh.value }
            try {
                directory.mkdirs()
                val lifetimeMs = minOf(fresh.maxAgeMs ?: DAY, if (fresh.value == MusicMetadata()) 30 * 60 * 1000L else DAY)
                file.writeText(gson.toJson(Cached(now(), lifetimeMs, fresh.allowStale, fresh.value)))
                directory.listFiles()?.sortedBy { it.lastModified() }?.dropLast(128)?.forEach(File::delete)
            } catch (_: Exception) { /* Optional cache failures must not prevent local browsing. */ }
            return fresh.value
        }
        return cached?.takeIf { age != null && (age < lifetime || it.allowStale) && age in 0 until 7 * DAY }?.value
    }

    private suspend fun musicBrainz(kind: String, artist: String, album: String?): Fetched? {
        val waited = now() - lastMusicBrainzRequest
        if (lastMusicBrainzRequest != Long.MIN_VALUE && waited < musicBrainzIntervalMs) {
            delay((musicBrainzIntervalMs - waited).coerceAtMost(musicBrainzIntervalMs))
        }
        lastMusicBrainzRequest = now()
        val entity = if (kind == "artist") "artist" else "release-group"
        val query = if (album == null) "artist:\"${escapeQuery(artist)}\"" else
            "releasegroup:\"${escapeQuery(album)}\" AND artist:\"${escapeQuery(artist)}\""
        val url = "https://musicbrainz.org/ws/2/$entity".toHttpUrl().newBuilder()
            .addQueryParameter("query", query).addQueryParameter("fmt", "json")
            .addQueryParameter("limit", "5").build()
        val response = http.response(url) ?: return null
        val value = if (album == null) MusicMetadataParser.artist(response.json, artist) else MusicMetadataParser.album(response.json, artist, album)
        return value?.let { Fetched(it, response.cacheable, response.maxAgeMs, response.allowStale) }
    }

    private suspend fun lastFm(key: String, artist: String, album: String?, language: String?): Fetched? {
        val url = "https://ws.audioscrobbler.com/2.0/".toHttpUrl().newBuilder()
            .addQueryParameter("method", if (album == null) "artist.getinfo" else "album.getinfo")
            .addQueryParameter("artist", artist).addQueryParameter("api_key", key).addQueryParameter("format", "json")
            .apply { album?.let { addQueryParameter("album", it) }; language?.let { addQueryParameter("lang", it) } }.build()
        val response = http.response(url) ?: return null
        return MusicMetadataParser.lastFm(response.json, album != null)?.let { Fetched(it, response.cacheable, response.maxAgeMs, response.allowStale) }
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
        const val MAX_CACHE_ENTRY = 256 * 1024L
        fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
        fun escapeQuery(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
    }
}
