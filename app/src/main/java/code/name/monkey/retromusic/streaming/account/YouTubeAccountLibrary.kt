package code.name.monkey.retromusic.streaming.account

import android.util.Log
import code.name.monkey.retromusic.BuildConfig
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingUrls
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.Locale
import java.net.URI
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class AccountPlaylistKind { NORMAL, LIKED_MUSIC }

data class AccountPlaylist(
    val id: String, val title: String, val itemCount: Int?,
    val thumbnailUrl: String? = null, val kind: AccountPlaylistKind = AccountPlaylistKind.NORMAL
) {
    val youtubeMusicUrl: String get() = "https://music.youtube.com/playlist?list=$id"
}

data class AccountLibraryPage(val playlists: List<AccountPlaylist>, val nextPageToken: String?)
data class AccountPlaylistTracksPage(
    val tracks: List<StreamingTrack>, val nextPageToken: String?, val truncated: Boolean = false
)
data class AccountPlaylistImport(val tracks: List<StreamingTrack>, val truncated: Boolean)

data class AccountImportProgress(
    val playlistId: String,
    val localPlaylistId: String? = null,
    val savedTrackCount: Int = 0,
    val pages: Int = 0,
    val running: Boolean = false,
    val complete: Boolean = false,
    val failure: AccountFailure? = null
) {
    val status: AccountImportStatus get() = when {
        running -> AccountImportStatus.RUNNING
        complete -> AccountImportStatus.COMPLETE
        pages > 0 || savedTrackCount > 0 -> AccountImportStatus.PARTIAL
        else -> AccountImportStatus.FAILED
    }
}

enum class AccountImportStatus { RUNNING, COMPLETE, PARTIAL, FAILED }

enum class AccountFailure { CANCELLED, PROVIDER, NETWORK, TIMEOUT, ACCESS_DENIED, SESSION_EXPIRED, INVALID_RESPONSE }

/** Deliberately carries no HTTP body, URL, account identifier, or authorization header. */
internal class AccountAccessException(
    val failure: AccountFailure,
    val rejectedProjection: Boolean = false
) : IOException("Account request failed")

/** A dedicated client. Account headers never enter NewPipe, media requests, or diagnostics. */
internal class YouTubeAccountLibrary {
    private val projectedRequests = AccountProjectedRequests()
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    suspend fun playlists(token: String, pageToken: String? = null): AccountLibraryPage {
        if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_prepare:playlists")
        validateContinuation(pageToken)
        val url = BROWSE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("alt", "json")
            .addQueryParameter("prettyPrint", "false")
            .addQueryParameter("fields", YouTubeMusicResponseProjection.playlistsFields)
            .apply {
                pageToken?.let {
                    addQueryParameter("ctoken", it)
                    addQueryParameter("continuation", it)
                }
            }
            .build()
        val body = if (pageToken == null) browseBody(browseId = "FEmusic_liked_playlists")
            else browseBody(continuation = pageToken)
        return projectedRequests.request(url) { request(token, it, body, YouTubeMusicLibraryParser::parse) }
    }

    suspend fun playlistTracks(token: String, playlistId: String, pageToken: String?): AccountPlaylistTracksPage {
        if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_prepare:tracks")
        if (!AccountLibraryParser.isPlaylistId(playlistId)) {
            throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        }
        validateContinuation(pageToken)
        val body = if (pageToken == null) browseBody(browseId = "VL${playlistId.removePrefix("VL")}")
            else browseBody(continuation = pageToken)
        val url = BROWSE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("alt", "json")
            .addQueryParameter("prettyPrint", "false")
            .addQueryParameter("fields", YouTubeMusicResponseProjection.tracksFields)
            .build()
        return projectedRequests.request(url) { target ->
            request(token, target, body, { json -> YouTubeMusicLibraryParser.parseTracks(json, playlistId) })
        }
    }

    suspend fun homeRecommendations(token: String): List<StreamingTrack> {
        val url = BROWSE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("prettyPrint", "false")
            .addQueryParameter("fields", "contents")
            .build()
        return projectedRequests.request(url) {
            request(token, it, browseBody(browseId = "FEmusic_home"),
                YouTubeMusicLibraryParser::parseHomeRecommendations)
        }
    }

    suspend fun recommendations(token: String, videoId: String): List<StreamingTrack> {
        if (!StreamingUrls.isVideoId(videoId)) return emptyList()
        val body = JsonParser.parseString(browseBody()).asJsonObject.apply {
            addProperty("videoId", videoId)
            // Start the music radio queue rather than asking for a one-song watch panel.
            addProperty("playlistId", "RDAMVM$videoId")
            addProperty("isAudioOnly", true)
            addProperty("enablePersistentPlaylistPanel", true)
        }.toString()
        val url = "$BASE_URL/next".toHttpUrl().newBuilder()
            .addQueryParameter("prettyPrint", "false")
            .addQueryParameter("fields", "contents")
            .build()
        return projectedRequests.request(url) {
            request(token, it, body, YouTubeMusicLibraryParser::parseRecommendations)
        }.filterNot { it.id == videoId }
    }

    suspend fun mix(token: String, seedId: String, cursor: YouTubeMixCursor?): YouTubeMixPage =
        request(token, "https://youtubei.googleapis.com/youtubei/v1/next?prettyPrint=false".toHttpUrl(),
            YouTubeAccountMix.body(seedId, cursor), { YouTubeAccountMix.parse(it, seedId, cursor) }, youtubeMix = true)

    suspend fun setFavorite(token: String, videoId: String, favorite: Boolean) {
        if (!StreamingUrls.isVideoId(videoId)) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        val endpoint = if (favorite) "like/like" else "like/removelike"
        val body = JsonParser.parseString(browseBody()).asJsonObject.apply {
            add("target", JsonObject().apply { addProperty("videoId", videoId) })
        }.toString()
        request(token, "$BASE_URL/$endpoint".toHttpUrl(), body, YouTubeFavoriteResponseParser::confirmed)
    }

    suspend fun lyrics(token: String, videoId: String): String? {
        if (!StreamingUrls.isVideoId(videoId)) return null
        val nextBody = JsonParser.parseString(browseBody()).asJsonObject.apply {
            addProperty("videoId", videoId)
            addProperty("isAudioOnly", true)
        }.toString()
        val browseId = request(token, "$BASE_URL/next".toHttpUrl(), nextBody,
            YouTubeAccountLyricsParser::lyricsBrowseId) ?: return null
        return request(token, BROWSE_URL.toHttpUrl(), browseBody(browseId = browseId),
            YouTubeAccountLyricsParser::lyricsText)
    }

    private fun browseBody(browseId: String? = null, continuation: String? = null) = JsonObject().apply {
        val client = JsonObject().apply {
            addProperty("clientName", "ANDROID_MUSIC")
            addProperty("clientVersion", CLIENT_VERSION)
            addProperty("hl", Locale.getDefault().language.takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "en")
        }
        add("context", JsonObject().apply {
            add("client", client)
            add("user", JsonObject())
        })
        browseId?.let { addProperty("browseId", it) }
        continuation?.let { addProperty("continuation", it) }
    }.toString()

    private fun validateContinuation(token: String?) {
        if (token != null && (token.length !in 1..16_384 || token.any { it.code !in 0x21..0x7e })) {
            throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        }
    }

    private suspend fun <T> request(token: String, url: HttpUrl, body: String, parse: (String) -> T,
                                   youtubeMix: Boolean = false): T {
        if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_begin")
        if (!isValidAccountToken(token)) throw AccountAccessException(AccountFailure.PROVIDER)
        val call = client.newCall(Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("Origin", if (youtubeMix) "https://www.youtube.com" else "https://music.youtube.com")
            .header("X-YouTube-Client-Name", if (youtubeMix) "7" else "21")
            .header("X-YouTube-Client-Version", if (youtubeMix) YouTubeAccountMix.CLIENT_VERSION else CLIENT_VERSION)
            .apply {
                if (youtubeMix) header("User-Agent", "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version")
                if (!youtubeMix) {
                    header("X-GOOG-API-FORMAT-VERSION", "2")
                    header("X-Goog-Request-Time", (System.currentTimeMillis() / 1000).toString())
                }
            }
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_enqueued")
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_network:${accountLibraryExceptionKind(e)}")
                    if (continuation.isActive) continuation.resumeWithException(
                        AccountAccessException(if (e is java.net.SocketTimeoutException) AccountFailure.TIMEOUT else AccountFailure.NETWORK)
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val page = response.use {
                            if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_callback_http:${it.code}")
                            val reason = if (!it.isSuccessful) {
                                try {
                                    accountLibraryErrorReason(it.peekBody(64_000).string())
                                } catch (_: Exception) { "UNKNOWN" }
                            } else null
                            if (!it.isSuccessful && BuildConfig.DEBUG) {
                                Log.d("RetroGmsCoreAuth", "library_http:${it.code}:$reason")
                            }
                            when {
                                it.code == 401 -> throw AccountAccessException(AccountFailure.SESSION_EXPIRED)
                                it.code == 403 -> throw AccountAccessException(AccountFailure.ACCESS_DENIED)
                                it.code == 400 -> throw AccountAccessException(AccountFailure.INVALID_RESPONSE,
                                    rejectedProjection = reason == "INVALID_ARGUMENT" && url.queryParameter("fields") != null)
                                !it.isSuccessful -> throw AccountAccessException(AccountFailure.NETWORK)
                            }
                            val body = it.body ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
                            val declaredLength = body.contentLength()
                            if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_body_declared:$declaredLength")
                            if (declaredLength > MAX_RESPONSE_BYTES) {
                                if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_body_oversized:declared")
                                throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
                            }
                            val source = body.source()
                            if (source.request(MAX_RESPONSE_BYTES + 1)) {
                                if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_body_oversized:streamed")
                                throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
                            }
                            val receivedBytes = source.buffer.size
                            val content = source.readString(Charsets.UTF_8)
                            if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", "library_body_received:$receivedBytes")
                            try {
                                val parsed = parse(content)
                                if (BuildConfig.DEBUG && parsed is YouTubeMixPage) {
                                    Log.d("RetroGmsCoreAuth", "mix_page:tracks=${parsed.tracks.size}:next=${parsed.next != null}")
                                }
                                if (BuildConfig.DEBUG && parsed is AccountLibraryPage &&
                                    parsed.playlists.isEmpty() && parsed.nextPageToken != null) {
                                    Log.d("RetroGmsCoreAuth", "library_empty_schema:${accountLibraryResponseShape(content)}")
                                    Log.d("RetroGmsCoreAuth", "library_empty_rows:${YouTubeMusicLibraryParser.debugLibraryRowShape(content)}")
                                }
                                if (BuildConfig.DEBUG && parsed is AccountPlaylistTracksPage && parsed.tracks.isEmpty()) {
                                    Log.d("RetroGmsCoreAuth", "playlist_empty_schema:${accountLibraryResponseShape(content)}")
                                    Log.d("RetroGmsCoreAuth", "playlist_empty_rows:${YouTubeMusicLibraryParser.debugPlaylistRowShape(content)}")
                                }
                                parsed
                            } catch (e: Exception) {
                                if (BuildConfig.DEBUG) {
                                    val failure = (e as? AccountAccessException)?.failure ?: AccountFailure.INVALID_RESPONSE
                                    Log.d("RetroGmsCoreAuth", "library_parse:$failure:${accountLibraryResponseShape(content)}")
                                }
                                throw e
                            }
                        }
                        if (continuation.isActive) continuation.resume(page)
                    } catch (e: Exception) {
                        val failure = accountLibraryReadFailure(e)
                        if (BuildConfig.DEBUG) {
                            Log.d("RetroGmsCoreAuth", "library_failed:$failure:${accountLibraryExceptionKind(e)}")
                        }
                        if (continuation.isActive) continuation.resumeWithException(
                            e as? AccountAccessException ?: AccountAccessException(failure)
                        )
                    }
                }
            })
        }
    }

    private companion object {
        const val BASE_URL = "https://music.youtube.com/youtubei/v1"
        const val BROWSE_URL = "$BASE_URL/browse"
        const val CLIENT_VERSION = "7.21.50"
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024
    }
}

internal fun isValidAccountToken(token: String): Boolean =
    token.length in 1..16_384 && token.all { it.code in 0x21..0x7e }

internal fun accountLibraryReadFailure(error: Exception): AccountFailure = when (error) {
    is AccountAccessException -> error.failure
    is IOException -> AccountFailure.NETWORK
    else -> AccountFailure.INVALID_RESPONSE
}

/** Classify known exceptions without logging freeform messages or provider-defined class names. */
internal fun accountLibraryExceptionKind(error: Exception): String = when (error) {
    is AccountAccessException -> "ACCOUNT"
    is java.net.SocketTimeoutException -> "SOCKET_TIMEOUT"
    is java.net.UnknownHostException -> "UNKNOWN_HOST"
    is java.net.ConnectException -> "CONNECT"
    is javax.net.ssl.SSLException -> "TLS"
    is IOException -> "IO"
    is com.google.gson.JsonParseException -> "JSON"
    is IllegalArgumentException -> "ARGUMENT"
    is IllegalStateException -> "STATE"
    is SecurityException -> "SECURITY"
    else -> "OTHER"
}

/** Only fixed public API reason identifiers may reach debug logs, never provider messages. */
internal fun accountLibraryErrorReason(json: String): String {
    val allowed = setOf(
        "accessNotConfigured", "quotaExceeded", "dailyLimitExceeded", "forbidden",
        "insufficientPermissions", "youtubeSignupRequired", "accountDelegationForbidden",
        "authError", "invalidCredentials", "keyInvalid", "rateLimitExceeded", "backendError"
    )
    return try {
        val error = JsonParser.parseString(json).asJsonObject.getAsJsonObject("error")
        val reason = error.getAsJsonArray("errors")?.firstNotNullOfOrNull { entry ->
            val reason = entry.asJsonObject.get("reason")
            reason?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString?.takeIf { it in allowed }
        }
        reason ?: error.get("status")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.takeIf { it in setOf(
                "PERMISSION_DENIED", "UNAUTHENTICATED", "INVALID_ARGUMENT", "NOT_FOUND",
                "RESOURCE_EXHAUSTED", "UNAVAILABLE", "FAILED_PRECONDITION"
            ) } ?: "UNKNOWN"
    } catch (_: Exception) { "UNKNOWN" }
}

/** Structural diagnostics only. Account/profile/playlist fields and all JSON values are omitted. */
internal fun accountLibraryResponseShape(json: String): String {
    val text = json.trimStart()
    val xssi = text.startsWith(")]}'")
    val payload = if (xssi) text.substringAfter('\n', "") else text
    val html = payload.startsWith("<")
    val structures = setOf(
        "contents", "content", "items", "tabs", "secondaryContents", "header", "data", "response", "browseResponse",
        "singleColumnWatchNextResults", "twoColumnWatchNextResults", "playlist",
        "continuationContents", "continuationItems", "onResponseReceivedActions", "onResponseReceivedCommands",
        "onResponseReceivedEndpoints", "appendContinuationItemsAction", "reloadContinuationItemsCommand"
    )
    val rendererName = Regex("[a-zA-Z][a-zA-Z0-9]{0,79}(?:Renderer|Continuation)")
    val paths = linkedSetOf<String>()
    var nodes = 0
    fun walk(value: JsonElement, path: String, depth: Int) {
        if (depth > 20 || ++nodes > 1_000 || paths.size >= 16) return
        when {
            value.isJsonObject -> value.asJsonObject.entrySet().take(100).forEach { (key, child) ->
                if (paths.size >= 16 || nodes >= 1_000) return@forEach
                if (key in structures || rendererName.matches(key)) {
                    val childPath = if (path.isEmpty()) key else "$path.$key"
                    if (rendererName.matches(key)) paths.add(childPath)
                    walk(child, childPath, depth + 1)
                }
            }
            value.isJsonArray -> value.asJsonArray.take(10).forEach { walk(it, "$path[]", depth + 1) }
        }
    }
    // Avoid recursively decoding an excessively deep response for a debug-only diagnostic.
    var depth = 0
    var quoted = false
    var escaped = false
    var depthLimited = false
    for (char in payload) {
        if (quoted) {
            if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
        } else if (char == '"') quoted = true else if (char == '{' || char == '[') {
            if (++depth > 64) { depthLimited = true; break }
        } else if (char == '}' || char == ']') depth--
    }
    val root = if (depthLimited) null else try { JsonParser.parseString(payload) } catch (_: Exception) { null }
    root?.let { walk(it, "", 0) }
    val rootObject = root?.takeIf { it.isJsonObject }?.asJsonObject
    return "json=${root != null},object=${root?.isJsonObject == true},xssi=$xssi,html=$html," +
        "chars=${json.length},depthLimited=$depthLimited,hasContents=${rootObject?.has("contents") == true}," +
        "hasError=${rootObject?.has("error") == true},hasResponseContext=${rootObject?.has("responseContext") == true}," +
        "paths=${paths.joinToString("|")}"
}

internal object AccountLibraryParser {
    private val playlistId = Regex("[A-Za-z0-9_-]{1,150}")
    fun isPlaylistId(value: String): Boolean = playlistId.matches(value)

    fun parse(json: String): AccountLibraryPage {
        try {
            val root = JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
                ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            if (root.has("error")) throw AccountAccessException(AccountFailure.ACCESS_DENIED)
            val items = root.get("items")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            val playlists = items.take(50).mapNotNull { element ->
                val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val id = item.get("id").text()?.takeIf { playlistId.matches(it) } ?: return@mapNotNull null
                val snippet = item.get("snippet")?.takeIf { it.isJsonObject }?.asJsonObject
                val title = snippet?.get("title").text()?.trim()?.take(300)
                    ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val details = item.get("contentDetails")?.takeIf { it.isJsonObject }?.asJsonObject
                val count = details?.get("itemCount").text()?.toLongOrNull()
                    ?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
                AccountPlaylist(id, title, count)
            }.distinctBy { it.id }
            val next = root.get("nextPageToken").text()?.takeIf {
                it.length in 1..4096 && it.all { char -> char.code in 0x21..0x7e }
            }
            return AccountLibraryPage(playlists, next)
        } catch (e: AccountAccessException) {
            throw e
        } catch (_: Exception) {
            throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        }
    }

    fun parseTracks(json: String): AccountPlaylistTracksPage {
        try {
            val root = JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
                ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            if (root.has("error")) throw AccountAccessException(AccountFailure.ACCESS_DENIED)
            val items = root.get("items")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            val tracks = items.take(50).mapNotNull { element ->
                val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val snippet = item.get("snippet")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return@mapNotNull null
                val details = item.get("contentDetails")?.takeIf { it.isJsonObject }?.asJsonObject
                val resource = snippet.get("resourceId")?.takeIf { it.isJsonObject }?.asJsonObject
                val id = (details?.get("videoId").text() ?: resource?.get("videoId").text())
                    ?.takeIf(StreamingUrls::isVideoId) ?: return@mapNotNull null
                val title = snippet.get("title").text()?.trim()?.take(512)
                    ?.takeIf { it.isNotBlank() && it != "Private video" && it != "Deleted video" }
                    ?: return@mapNotNull null
                val artist = (snippet.get("videoOwnerChannelTitle").text()
                    ?: snippet.get("channelTitle").text()).orEmpty().trim().take(256)
                val thumbnails = snippet.get("thumbnails")?.takeIf { it.isJsonObject }?.asJsonObject
                val thumbnail = listOf("medium", "high", "default").firstNotNullOfOrNull { quality ->
                    thumbnails?.get(quality)?.takeIf { it.isJsonObject }?.asJsonObject
                        ?.get("url").text()?.takeIf(::isThumbnail)
                }
                StreamingTrack(id, title, artist, 0, thumbnail)
            }.distinctBy { it.id }
            val next = root.get("nextPageToken").text()?.takeIf {
                it.length in 1..4096 && it.all { char -> char.code in 0x21..0x7e }
            }
            return AccountPlaylistTracksPage(tracks, next)
        } catch (e: AccountAccessException) {
            throw e
        } catch (_: Exception) {
            throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        }
    }

    private fun isThumbnail(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && uri.userInfo == null && uri.rawQuery == null &&
            uri.port == -1 && (uri.host == "i.ytimg.com" || uri.host == "img.youtube.com")
    }.getOrDefault(false)

    private fun JsonElement?.text(): String? =
        this?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.let {
            if (it.isString || it.isNumber) it.asString else null
        }
}
