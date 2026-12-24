package code.name.monkey.retromusic.streaming.account

import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingUrls
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import java.util.Locale

/** Only provider navigation metadata, never an OAuth token or a media URL. */
internal data class YouTubeMixCursor(val playlistId: String, val videoId: String,
                                    val index: Int, val params: String? = null, val continuation: String? = null) {
    fun validated(): YouTubeMixCursor? = takeIf {
        playlistId.matches(Regex("RD[A-Za-z0-9_-]{1,148}")) && StreamingUrls.isVideoId(videoId) &&
            index in 0..1_000_000 && (params == null ||
            (params.length in 1..4096 && params.all { it.code in 0x21..0x7e })) &&
            (continuation == null || (continuation.length in 1..4096 && continuation.all { it.code in 0x21..0x7e }))
    }

    fun encode(): String = PREFIX + json().toString().encodeUtf8().base64Url()

    fun json() = JsonObject().apply {
        addProperty("playlistId", playlistId)
        addProperty("videoId", videoId)
        addProperty("playlistIndex", index)
        params?.let { addProperty("params", it) }
        continuation?.let { addProperty("continuation", it) }
    }

    companion object {
        private const val PREFIX = "ytmix:"
        fun decode(value: String?): YouTubeMixCursor? = try {
            if (value == null || !value.startsWith(PREFIX) || value.length > 16_384) null else {
                val json = value.removePrefix(PREFIX).decodeBase64()?.utf8() ?: throw IllegalArgumentException()
                val root = YouTubeMusicLibraryParser.readRoot(json)
                YouTubeMixCursor(root.string("playlistId").orEmpty(), root.string("videoId").orEmpty(),
                    root.integer("playlistIndex") ?: -1, root.string("params"), root.string("continuation")).validated()
            }
        } catch (_: Exception) { null }
    }
}

internal data class YouTubeMixPage(val tracks: List<StreamingTrack>, val next: YouTubeMixCursor?)

/** YouTube's watch mix, separate from YouTube Music's RDAMVM radio and Home shelves. */
internal object YouTubeAccountMix {
    const val CLIENT_VERSION = "7.20260311.12.00"
    fun body(seedId: String, cursor: YouTubeMixCursor?, locale: Locale = Locale.getDefault()): String {
        require(StreamingUrls.isVideoId(seedId))
        require(cursor == null || cursor.validated() != null)
        val request = cursor?.continuation?.let { JsonObject().apply { addProperty("continuation", it) } }
            ?: cursor?.json() ?: YouTubeMixCursor("RD$seedId", seedId, 0).json()
        return request.apply {
            add("context", JsonObject().apply {
                add("client", JsonObject().apply {
                    addProperty("clientName", "TVHTML5")
                    addProperty("clientVersion", CLIENT_VERSION)
                    addProperty("hl", locale.language.takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "en")
                    locale.country.takeIf { it.matches(Regex("[A-Z]{2}")) }?.let { addProperty("gl", it) }
                })
                add("user", JsonObject())
            })
        }.toString()
    }

    fun parse(json: String, seedId: String, cursor: YouTubeMixCursor? = null): YouTubeMixPage = try {
        val root = YouTubeMusicLibraryParser.readRoot(json)
        val continuation = root.obj("continuationContents")?.obj("horizontalListContinuation")
        val contents = root.obj("contents")
        val watch = contents?.obj("singleColumnWatchNextResults") ?: contents?.obj("twoColumnWatchNextResults")
        val playlist = if (continuation != null && cursor != null) JsonObject().apply {
            addProperty("playlistId", cursor.playlistId)
        } else watch?.obj("playlist")?.obj("playlist")
            ?: watch?.obj("playlist")?.obj("playlistPanelRenderer")
            ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        val tvList = continuation ?: tvQueue(watch, playlist)
        val rows = playlist.getAsJsonArray("contents")?.toList()?.take(500)
            ?: tvList?.let { tvRows(it, playlist) }
            ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        val selected = rows.indexOfFirst { it.obj("playlistPanelVideoRenderer")?.get("selected")?.asBoolean == true }
        val current = if (continuation != null) -1 else selected.takeIf { it >= 0 }
            ?: playlist.integer("localCurrentIndex")?.takeIf { it in rows.indices }
            ?: playlist.integer("currentIndex")?.takeIf { it in rows.indices } ?: -1
        // A subsequent watch request includes previous songs: only consume the suffix after it.
        val future = (if (current >= 0) rows.drop(current + 1) else rows).take(60)
        val tracks = YouTubeMusicLibraryParser.parseTrackRows(future, recommendations = true).tracks
            .filterNot { it.id == seedId }
        val lastId = tracks.lastOrNull()?.id
        val endpoint = future.asReversed().firstOrNull {
            it.obj("playlistPanelVideoRenderer")?.string("videoId") == lastId
        }?.obj("playlistPanelVideoRenderer")?.obj("navigationEndpoint")?.obj("watchEndpoint")
        val nextToken = tvList?.getAsJsonArray("continuations")?.take(10)?.firstNotNullOfOrNull {
            it.obj("nextRadioContinuationData")?.string("continuation") }
        val next = endpoint?.let {
            YouTubeMixCursor(it.string("playlistId") ?: playlist.string("playlistId").orEmpty(),
                it.string("videoId").orEmpty(), it.integer("index") ?: -1, it.string("params"), nextToken).validated()
        }
        YouTubeMixPage(tracks, next)
    } catch (error: AccountAccessException) { throw error }
      catch (_: Exception) { throw AccountAccessException(AccountFailure.INVALID_RESPONSE) }

    /** TV's OAuth-capable watch endpoint puts its queue in a pivot shelf. Only accept
     * tiles whose watch endpoint belongs to this exact mix, never adjacent suggestions. */
    private fun tvQueue(watch: JsonObject?, playlist: JsonObject): JsonObject? {
        val id = playlist.string("playlistId") ?: return null
        val sections = watch?.obj("pivot")?.obj("sectionListRenderer")?.getAsJsonArray("contents") ?: return null
        return sections.take(50).firstNotNullOfOrNull { section ->
            val list = section.obj("shelfRenderer")?.obj("content")?.obj("horizontalListRenderer")
            list?.takeIf { candidate -> candidate.getAsJsonArray("items")?.take(500)?.any {
                it.obj("tileRenderer")?.obj("onSelectCommand")?.obj("watchEndpoint")?.string("playlistId") == id
            } == true }
        }
    }

    private fun tvRows(list: JsonObject, playlist: JsonObject): List<JsonElement>? {
        val id = playlist.string("playlistId") ?: return null
        val tiles = list.getAsJsonArray("items")?.take(500) ?: return null
        val firstIndex = (playlist.integer("currentIndex") ?: 0) - (playlist.integer("localCurrentIndex") ?: 0)
        val rows = tiles.mapIndexedNotNull { position, row ->
            val tile = row.obj("tileRenderer") ?: return@mapIndexedNotNull null
            val endpoint = tile.obj("onSelectCommand")?.obj("watchEndpoint")?.deepCopy() ?: return@mapIndexedNotNull null
            if (endpoint.string("playlistId") != id) return@mapIndexedNotNull null
            // Some authenticated queues omit the per-tile index. The panel still supplies
            // the global/current local indices, so retain the position within this mix.
            if (!endpoint.has("index")) endpoint.addProperty("index", firstIndex + position)
            val metadata = tile.obj("metadata")?.obj("tileMetadataRenderer") ?: return@mapIndexedNotNull null
            val header = tile.obj("header")?.obj("tileHeaderRenderer")
            JsonObject().apply {
                add("playlistPanelVideoRenderer", JsonObject().apply {
                    addProperty("videoId", endpoint.string("videoId"))
                    add("title", metadata.get("title"))
                    add("shortBylineText", metadata.getAsJsonArray("lines")?.firstOrNull()
                        .obj("lineRenderer")?.getAsJsonArray("items")?.firstOrNull()
                        .obj("lineItemRenderer")?.get("text"))
                    add("thumbnail", header?.get("thumbnail"))
                    add("lengthText", header?.getAsJsonArray("thumbnailOverlays")?.firstNotNullOfOrNull {
                        it.obj("thumbnailOverlayTimeStatusRenderer")?.get("text") })
                    addProperty("selected", endpoint.integer("index") == playlist.integer("currentIndex"))
                    add("navigationEndpoint", JsonObject().apply { add("watchEndpoint", endpoint) })
                })
            }
        }
        return rows
    }
}

private fun JsonElement?.obj(key: String): JsonObject? = if (this?.isJsonObject == true)
    asJsonObject.get(key)?.takeIf { it.isJsonObject }?.asJsonObject else null
private fun JsonObject.string(key: String): String? = get(key)
    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
private fun JsonObject.integer(key: String): Int? = get(key)
    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull()
