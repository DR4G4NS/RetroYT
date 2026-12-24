package code.name.monkey.retromusic.streaming

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

/** Public Music radio, rather than the general YouTube watch-page recommendation graph. */
internal object YouTubeMusicRadio {
    private const val ENDPOINT = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
    private val musicTypes = setOf("MUSIC_VIDEO_TYPE_ATV", "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC")

    fun fetch(seedId: String, continuation: String?): StreamingSearchResultsPage {
        require(StreamingUrls.isVideoId(seedId))
        val client = JsonObject().apply {
            addProperty("clientName", "WEB_REMIX")
            addProperty("clientVersion", YoutubeParsingHelper.getYoutubeMusicClientVersion())
            addProperty("hl", NewPipe.getPreferredLocalization().localizationCode)
            addProperty("gl", NewPipe.getPreferredContentCountry().countryCode)
            addProperty("platform", "DESKTOP")
            addProperty("utcOffsetMinutes", 0)
        }
        val body = JsonObject().apply {
            add("context", JsonObject().apply { add("client", client) })
            addProperty("videoId", seedId)
            addProperty("playlistId", "RDAMVM$seedId")
            addProperty("enablePersistentPlaylistPanel", true)
            addProperty("isAudioOnly", true)
            addProperty("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
            addProperty("params", "wAEB")
            continuation?.let { addProperty("continuation", it) }
        }
        val response = NewPipe.getDownloader().postWithContentTypeJson(ENDPOINT,
            YoutubeParsingHelper.getYoutubeMusicHeaders(), body.toString().toByteArray(Charsets.UTF_8))
        return parse(YoutubeParsingHelper.getValidJsonResponseBody(response), seedId)
    }

    internal fun parse(json: String, seedId: String): StreamingSearchResultsPage {
        // NewPipeDownloader already bounds the HTTP body; this also bounds fixtures/custom callers.
        if (json.length > 8 * 1024 * 1024) throw ParsingException("Music radio response too large")
        val root = try { JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject }
        catch (failure: RuntimeException) { throw ParsingException("Invalid Music radio response", failure) }
            ?: throw ParsingException("Missing Music radio response")
        if (root.has("error")) throw ParsingException("Music radio provider error")
        val panel = root.obj("continuationContents")?.obj("playlistPanelContinuation")
            ?: root.obj("contents")?.obj("singleColumnMusicWatchNextResultsRenderer")
                ?.obj("tabbedRenderer")?.obj("watchNextTabbedResultsRenderer")
                ?.array("tabs")?.take(10)?.asSequence()?.mapNotNull { tab ->
                    tab.obj("tabRenderer")?.obj("content")?.obj("musicQueueRenderer")
                        ?.obj("content")?.obj("playlistPanelRenderer")
                }?.firstOrNull()
            ?: throw ParsingException("Missing Music radio playlist")
        val tracks = panel.array("contents").orEmpty().asSequence().take(500).mapNotNull { entry ->
            val renderer = entry.obj("playlistPanelVideoRenderer")
                ?: entry.obj("playlistPanelVideoWrapperRenderer")?.obj("primaryRenderer")
                    ?.obj("playlistPanelVideoRenderer") ?: return@mapNotNull null
            track(renderer)?.takeIf { it.id != seedId }
        }.distinctBy { it.id }.toList()
        val next = panel.array("continuations").orEmpty().asSequence().take(10).mapNotNull { value ->
            value.obj("nextRadioContinuationData")?.string("continuation")
                ?: value.obj("nextContinuationData")?.string("continuation")
        }.firstOrNull { it.length in 1..16_384 && it.all { character -> character.code in 0x21..0x7e } }
        return StreamingSearchResultsPage(tracks, next)
    }

    private fun track(renderer: JsonObject): StreamingTrack? {
        if (renderer.get("unplayableText") != null || renderer.get("isPlayable")?.let {
                it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && !it.asBoolean
            } == true) return null
        val endpoint = renderer.obj("navigationEndpoint")?.obj("watchEndpoint")
        val id = renderer.string("videoId") ?: endpoint?.string("videoId") ?: return null
        if (!StreamingUrls.isVideoId(id)) return null
        val type = endpoint?.obj("watchEndpointMusicSupportedConfigs")
            ?.obj("watchEndpointMusicConfig")?.string("musicVideoType")
        // UGC includes independent music releases/covers. Keep those music entries while excluding
        // podcasts, owned/private uploads and unknown non-Music endpoint types.
        if (type !in musicTypes) return null
        val title = renderer.get("title").text()?.trim()?.take(512)?.takeIf { it.isNotBlank() } ?: return null
        val artist = renderer.get("shortBylineText").text()?.trim()?.take(256)
            ?: renderer.get("longBylineText").text()?.trim()?.take(256).orEmpty()
        val length = renderer.get("lengthText").text()
        val duration = length?.split(':')?.takeIf { it.size in 2..3 }?.fold(0L) { total, part ->
            val number = part.toLongOrNull()?.takeIf { it in 0..999 } ?: return null
            total * 60 + number
        }?.takeIf { it <= Long.MAX_VALUE / 1000 }?.times(1000) ?: 0
        val thumbnail = renderer.obj("thumbnail")?.array("thumbnails").orEmpty()
            .take(20).mapNotNull { item ->
                val url = item.string("url")?.takeIf(StreamingUrls::isHttps) ?: return@mapNotNull null
                val width = item.number("width").coerceIn(0, 16_384)
                val height = item.number("height").coerceIn(0, 16_384)
                url to width.toLong() * height
            }.maxByOrNull { it.second }?.first
        return StreamingTrack(id, title, artist, duration, thumbnail).takeUnless {
            type == "MUSIC_VIDEO_TYPE_UGC" && StreamingMusicDiscovery.isClearlyNonMusic(it)
        }
    }

    private fun JsonElement?.obj(key: String): JsonObject? = if (this?.isJsonObject == true)
        asJsonObject.get(key)?.takeIf { it.isJsonObject }?.asJsonObject else null
    private fun JsonElement?.array(key: String): List<JsonElement>? = if (this?.isJsonObject == true)
        asJsonObject.get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.toList() else null
    private fun JsonElement?.string(key: String): String? = if (this?.isJsonObject == true)
        asJsonObject.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString else null
    private fun JsonElement?.number(key: String): Int = if (this?.isJsonObject == true) runCatching {
        asJsonObject.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0
    }.getOrDefault(0) else 0
    private fun JsonElement?.text(): String? {
        if (this?.isJsonObject != true) return null
        return string("simpleText") ?: array("runs")?.take(30)?.mapNotNull { it.string("text") }?.joinToString("")
    }
}
