package code.name.monkey.retromusic.streaming.account

import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingUrls
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI

/** Dedicated readers keep library imports separate from personalized home and radio shelves. */
internal object YouTubeMusicLibraryParser {
    private const val MAX_RESPONSE_CHARS = 8 * 1024 * 1024
    private const val MAX_ROWS = 1_000
    private const val MAX_PLAYLISTS = 1_000
    private const val MAX_TRACKS = 1_000
    private val countText = Regex("^([0-9][0-9,.\\s]*)\\s+(?:songs?|tracks?|canciones?|temas?)$", RegexOption.IGNORE_CASE)
    private val durationText = Regex("[0-9]{1,3}:[0-5][0-9](?::[0-5][0-9])?")
    private val debugRendererName = Regex("[a-zA-Z][a-zA-Z0-9]{0,79}(?:Renderer|Continuation)")

    internal fun debugLibraryRowShape(json: String): String = debugRowShape(json, tracks = false)
    internal fun debugPlaylistRowShape(json: String): String = debugRowShape(json, tracks = true)

    /** Only schema categories, bounded counts and structural flags may leave the response. */
    private fun debugRowShape(json: String, tracks: Boolean): String = try {
        val page = readPage(readRoot(json), tracks)
        val profiles = LinkedHashMap<String, DebugRowProfile>()
        var rendererCount = 0
        var supportedCount = 0
        var titleCount = 0
        var navigationCount = 0
        var vlCount = 0
        var playlistCount = 0
        var videoCount = 0
        for (row in page.rows.take(MAX_ROWS)) {
            val entry = row.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.take(20)
                ?.firstOrNull { debugRendererName.matches(it.key) && it.value.isJsonObject } ?: continue
            val card = entry.value.asJsonObject
            val onTap = card.obj("onTap")
            val onTapEndpoints = debugOnTapEndpoints(onTap)
            val endpoints = listOfNotNull(card.obj("navigationEndpoint")) + onTapEndpoints +
                (listOfNotNull(card.get("title")) + card.flexTexts()).flatMap { text ->
                    text.runs().mapNotNull { it.obj("navigationEndpoint") }
                }
            val title = card.has("title") || card.has("primaryText") || card.flexTexts().firstOrNull() != null
            val navigation = endpoints.isNotEmpty()
            val vl = endpoints.any { it.path("browseEndpoint", "browseId").text()?.startsWith("VL") == true }
            val playlist = endpoints.any { it.obj("watchPlaylistEndpoint") != null }
            val video = endpoints.any { it.path("watchEndpoint", "videoId") != null }
            rendererCount++
            val supported = if (tracks) entry.key in setOf("musicResponsiveListItemRenderer", "musicTwoColumnItemRenderer") else
                entry.key in setOf("musicTwoRowItemRenderer", "musicResponsiveListItemRenderer", "musicTwoColumnItemRenderer")
            if (supported) supportedCount++
            if (title) titleCount++
            if (navigation) navigationCount++
            if (vl) vlCount++
            if (playlist) playlistCount++
            if (video) videoCount++
            val profile = profiles[entry.key] ?: if (profiles.size < 8) DebugRowProfile().also {
                profiles[entry.key] = it
            } else null
            profile?.apply {
                count++
                hasTitle = hasTitle || card.has("title")
                hasFlexColumns = hasFlexColumns || card.has("flexColumns")
                hasNavigation = hasNavigation || navigation
                browseIdHasVLprefix = browseIdHasVLprefix || vl
                hasWatchPlaylist = hasWatchPlaylist || playlist
                hasOnTap = hasOnTap || onTap != null
                onTapWrapperKnown = onTapWrapperKnown || onTap?.let { value ->
                    listOf("innertubeCommand", "command", "performOnceCommand", "serialCommand", "parallelCommand")
                        .any(value::has)
                } == true
                onTapBrowseHasVLprefix = onTapBrowseHasVLprefix || onTapEndpoints.any {
                    it.path("browseEndpoint", "browseId").text()?.startsWith("VL") == true
                }
                hasOnTapWatchPlaylist = hasOnTapWatchPlaylist || onTapEndpoints.any { it.obj("watchPlaylistEndpoint") != null }
                hasPrimaryText = hasPrimaryText || card.has("primaryText")
                hasSecondaryText = hasSecondaryText || card.has("secondaryText")
                hasVideoEndpoint = hasVideoEndpoint || video
            }
        }
        "source=${page.source},rows=${page.rows.size.coerceAtMost(MAX_ROWS)},renderers=$rendererCount," +
            "supported=$supportedCount,title=$titleCount,navigation=$navigationCount,vl=$vlCount,playlist=$playlistCount,video=$videoCount," +
            "profiles=${profiles.entries.joinToString("|") { (name, profile) -> "$name{$profile}" }}"
    } catch (_: Exception) { "shape=invalid" }

    private data class DebugRowProfile(
        var count: Int = 0,
        var hasTitle: Boolean = false,
        var hasFlexColumns: Boolean = false,
        var hasNavigation: Boolean = false,
        var browseIdHasVLprefix: Boolean = false,
        var hasWatchPlaylist: Boolean = false,
        var hasOnTap: Boolean = false,
        var onTapWrapperKnown: Boolean = false,
        var onTapBrowseHasVLprefix: Boolean = false,
        var hasOnTapWatchPlaylist: Boolean = false,
        var hasPrimaryText: Boolean = false,
        var hasSecondaryText: Boolean = false,
        var hasVideoEndpoint: Boolean = false
    )

    /** Diagnostic-only unwrapping of fixed command fields; it never executes an endpoint. */
    private fun debugOnTapEndpoints(onTap: JsonObject?): List<JsonObject> {
        val endpoints = ArrayList<JsonObject>()
        var visited = 0
        fun walk(command: JsonObject, depth: Int) {
            if (depth > 4 || ++visited > 20) return
            endpoints.add(command)
            for (name in listOf("innertubeCommand", "command", "performOnceCommand")) {
                command.obj(name)?.let { walk(it, depth + 1) }
            }
            for (name in listOf("serialCommand", "parallelCommand")) {
                command.path(name, "commands").arrayOrNull().orEmpty().take(5).forEach { child ->
                    child.takeIf { it.isJsonObject }?.asJsonObject?.let { walk(it, depth + 1) }
                }
            }
        }
        onTap?.let { walk(it, 0) }
        return endpoints
    }

    fun parse(json: String): AccountLibraryPage = sanitized {
        val page = readPage(readRoot(json), tracks = false)
        val playlists = LinkedHashMap<String, AccountPlaylist>()
        for (row in page.rows.take(MAX_ROWS)) {
            val item = row.obj("musicTwoRowItemRenderer")
                ?: row.obj("musicResponsiveListItemRenderer")
                ?: row.obj("musicTwoColumnItemRenderer") ?: continue
            val titleData = item.get("title") ?: item.flexTexts().firstOrNull()
            val title = titleData.displayText(300) ?: continue
            val id = (listOfNotNull(item.obj("navigationEndpoint")) + titleData.runs().mapNotNull { it.obj("navigationEndpoint") })
                .firstNotNullOfOrNull(::playlistId) ?: continue
            val count = item.get("itemCount").text()?.toLongOrNull()
                ?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
                ?: (item.get("subtitle") ?: item.flexTexts().getOrNull(1)).runs().firstNotNullOfOrNull { run ->
                    countText.matchEntire(run.getOrNull("text").text().orEmpty().trim())
                        ?.groupValues?.get(1)?.filter(Char::isDigit)?.toLongOrNull()
                        ?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
                }
            val thumbnail = sequenceOf(
                item.path("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails"),
                item.path("thumbnailRenderer", "musicThumbnailRenderer", "thumbnail", "thumbnails")
            ).flatMap { it.arrayOrNull().orEmpty().asReversed().asSequence() }
                .firstNotNullOfOrNull { entry -> entry.getOrNull("url").text()?.takeIf(::isThumbnail) }
            playlists.putIfAbsent(id, AccountPlaylist(id, title, count, thumbnail))
            if (playlists.size == MAX_PLAYLISTS) break
        }
        AccountLibraryPage(playlists.values.toList(), page.next)
    }

    /** Unavailable and malformed rows are omitted; imported metadata contains no playback URLs. */
    fun parseTracks(json: String, playlistId: String? = null): AccountPlaylistTracksPage = sanitized {
        val page = readPage(readRoot(json), tracks = true)
        parseTrackRows(page.rows, page.next, page.overflow, playlistId = playlistId)
    }

    /** Home and autoplay are separate responses: library import never traverses these shelves. */
    fun parseHomeRecommendations(json: String): List<StreamingTrack> = sanitized {
        parseRecommendationRows(readRoot(json), home = true)
    }

    fun parseRecommendations(json: String): List<StreamingTrack> = sanitized {
        parseRecommendationRows(readRoot(json), home = false)
    }

    private fun parseRecommendationRows(root: JsonObject, home: Boolean): List<StreamingTrack> {
        val contents = root.obj("contents") ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        val collected = ArrayList<JsonElement>()
        var visited = 0
        val rowTypes = if (home) setOf("musicResponsiveListItemRenderer", "musicTwoColumnItemRenderer", "musicTwoRowItemRenderer")
            else setOf("playlistPanelVideoRenderer", "musicResponsiveListItemRenderer")
        val containers = if (home) listOf("singleColumnBrowseResultsRenderer", "twoColumnBrowseResultsRenderer",
            "sectionListRenderer", "musicCarouselShelfRenderer", "musicShelfRenderer", "musicCardShelfRenderer")
            else listOf("singleColumnMusicWatchNextResultsRenderer", "tabbedRenderer", "watchNextTabbedResultsRenderer",
                "musicQueueRenderer", "playlistPanelRenderer", "playlistPanelVideoWrapperRenderer", "primaryRenderer")
        fun collect(value: JsonElement?, depth: Int) {
            if (value == null || depth > 20 || ++visited > 3_000 || collected.size >= 300) return
            if (value.isJsonArray) {
                value.asJsonArray.take(300).forEach { collect(it, depth + 1) }
                return
            }
            if (!value.isJsonObject) return
            val item = value.asJsonObject
            if (rowTypes.any(item::has)) {
                collected.add(item)
                return
            }
            // Only fixed content containers can contribute tracks; action menus, ads, lyrics and
            // endpoints must never be mistaken for playable recommendations.
            containers.forEach { collect(item.get(it), depth + 1) }
            for (key in listOf("contents", "content")) collect(item.get(key), depth + 1)
            item.array("tabs")?.take(10)?.mapNotNull { it.obj("tabRenderer") }?.let { tabs ->
                val selected = tabs.filter { it.get("selected").boolean() == true }
                (selected.ifEmpty { tabs.take(1) }).forEach { collect(it.get("content"), depth + 1) }
            }
        }
        collect(contents, 0)
        return parseTrackRows(collected, recommendations = true).tracks.take(60)
    }

    internal fun parseTrackRows(
        rows: List<JsonElement>, next: String? = null, overflow: Boolean = false, recommendations: Boolean = false,
        playlistId: String? = null
    ): AccountPlaylistTracksPage {
        val tracks = ArrayList<StreamingTrack>()
        val recommendedIds = HashSet<String>()
        var truncated = overflow
        for (row in rows) {
            val responsive = row.obj("musicResponsiveListItemRenderer")
            val panel = if (recommendations) row.obj("playlistPanelVideoRenderer") else null
            val native = if (recommendations) null else row.musicListItem()
            val endpoint = native.path("onTap", "innertubeCommand", "watchEndpoint")
            val owner = endpoint.getOrNull("playlistId").text()
            if (playlistId != null && owner != null && owner.removePrefix("VL") != playlistId.removePrefix("VL")) continue
            val item = responsive ?: row.obj("musicTwoColumnItemRenderer") ?: panel ?: native
                ?: (if (recommendations) row.obj("musicTwoRowItemRenderer") else null) ?: continue
            if (item.get("musicItemRendererDisplayPolicy").text() == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" ||
                item.get("isPlayable").boolean() == false || item.has("unplayableText")) continue
            val columns = item.flexTexts()
            val subtitle = if (panel != null) item.get("longBylineText") ?: item.get("shortBylineText")
                else if (responsive == null) item.get("subtitle") else null
            val titleData = columns.firstOrNull { text -> text.runs().any { videoId(it.obj("navigationEndpoint")) != null } }
                ?: columns.firstOrNull() ?: item.get("title")
            val id = sequenceOf(
                endpoint.getOrNull("videoId").text(),
                panel?.get("videoId").text(),
                item.obj("playlistItemData")?.get("videoId").text(),
                item.path("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint", "videoId").text(),
                videoId(item.obj("navigationEndpoint")),
                titleData.runs().firstNotNullOfOrNull { videoId(it.obj("navigationEndpoint")) }
            ).filterNotNull().firstOrNull(StreamingUrls::isVideoId) ?: continue
            val title = (if (native != null) titleData.nativeText(512) else titleData.displayText(512))?.takeUnless {
                it in setOf("Private video", "Deleted video", "Song deleted", "Video privado", "Video eliminado")
            } ?: continue
            val artistColumn = columns.firstOrNull { text -> text.runs().any {
                pageType(it.obj("navigationEndpoint")) in setOf("MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL", "MUSIC_PAGE_TYPE_UNKNOWN")
            } } ?: columns.getOrNull(1) ?: subtitle
            val byline = artistColumn.runs()
            // Home subtitles can begin with a localized media type ("Song · Artist · Album").
            // Follow the artist endpoint before using plain text as a discovery seed.
            val artistStart = byline.indexOfFirst { run ->
                pageType(run.obj("navigationEndpoint")) in setOf("MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL")
            }.coerceAtLeast(0)
            val artistRuns = byline.drop(artistStart).takeWhile { run ->
                run.getOrNull("text").text()?.trim() !in setOf("•", "·") &&
                    pageType(run.obj("navigationEndpoint")) !in setOf("MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK")
            }
            val nativeParts = if (native != null) subtitle.nativeText(1024)?.split('•', '·')
                ?.map { it.trim() }.orEmpty() else emptyList()
            val artist = (artistRuns.joinToString("") { it.getOrNull("text").text().orEmpty() }
                .takeIf(String::isNotBlank) ?: artistColumn.getOrNull("simpleText").text()
                ?: nativeParts.firstOrNull()?.takeUnless { durationMillis(it) != null })?.trim()?.take(256).orEmpty()
            val duration = item.array("fixedColumns").orEmpty().mapNotNull {
                it.obj("musicResponsiveListItemFixedColumnRenderer")?.get("text")
            }.plus(columns).firstNotNullOfOrNull { durationMillis(it.displayText(16)) }
                ?: durationMillis(item.get("lengthText").displayText(16))
                ?: subtitle.runs().firstNotNullOfOrNull { durationMillis(it.getOrNull("text").text()?.trim()) }
                ?: nativeParts.lastOrNull()?.let(::durationMillis) ?: 0L
            val thumbnail = sequenceOf(
                item.path("thumbnail", "thumbnails"),
                item.path("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails"),
                item.path("thumbnailRenderer", "musicThumbnailRenderer", "thumbnail", "thumbnails")
            ).flatMap { it.arrayOrNull().orEmpty().asReversed().asSequence() }
                .firstNotNullOfOrNull { entry -> entry.getOrNull("url").text()?.takeIf(::isThumbnail) }
                // The video ID was validated above; this stable URL carries no credentials.
                ?: "https://i.ytimg.com/vi/$id/mqdefault.jpg"
            // Playlist rows are occurrences, even when two rows refer to one video.
            // readPage selects a single shelf; only aggregated recommendation shelves
            // deduplicate recordings that are discovered through several renderers.
            if (recommendations && !recommendedIds.add(id)) continue
            if (tracks.size == MAX_TRACKS) {
                truncated = true
                break
            }
            tracks.add(StreamingTrack(id, title, artist, duration, thumbnail))
        }
        return AccountPlaylistTracksPage(tracks, next, truncated)
    }

    private data class PageRows(val rows: List<JsonElement>, val next: String?, val source: String = "emptySection", val overflow: Boolean = false)

    // Android Music also sends a section per song. Never descend into action menus, spotlight
    // headers or arbitrary commands: only the primary list item can supply a playlist occurrence.
    private fun JsonElement.musicListItem(): JsonObject? =
        path("elementRenderer", "newElement", "type", "componentType", "model", "musicListItemWrapperModel")
            .obj("musicListItemData")

    private fun JsonElement?.nativeText(limit: Int): String? =
        (text() ?: getOrNull("content").text() ?: displayText(limit))?.trim()?.take(limit)?.takeIf(String::isNotBlank)

    private fun nativeRows(section: JsonObject, key: String): PageRows? {
        val contents = section.array(key) ?: return null
        val items = contents.asSequence().take(MAX_ROWS + 1).flatMap { row ->
            row.obj("itemSectionRenderer")?.array("contents")?.asSequence() ?: sequenceOf(row)
        }.filter { it.musicListItem() != null }.take(MAX_ROWS + 1).toList()
        if (items.isEmpty()) return null
        return PageRows(items, nextToken(section, contents), "musicListItemData",
            overflow = contents.size > MAX_ROWS + 1 || items.size > MAX_ROWS)
    }

    private fun readPage(root: JsonObject, tracks: Boolean): PageRows {
        root.obj("continuationContents")?.let { continuation ->
            val keys = if (tracks) listOf("musicPlaylistShelfContinuation", "musicShelfContinuation", "sectionListContinuation")
                else listOf("gridContinuation", "musicShelfContinuation", "sectionListContinuation")
            keys.firstNotNullOfOrNull { key -> continuation.obj(key)?.let { container ->
                if (key == "sectionListContinuation") {
                    (if (tracks) nativeRows(container, "contents") else null) ?: findContainer(container, tracks)
                }
                else rows(container, if (key == "gridContinuation") "items" else "contents", key)
            } }?.let { return it }
        }
        for (name in listOf("onResponseReceivedActions", "onResponseReceivedCommands", "onResponseReceivedEndpoints")) {
            root.array(name)?.take(20)?.firstNotNullOfOrNull { action ->
                val command = action.obj("appendContinuationItemsAction") ?: action.obj("reloadContinuationItemsCommand")
                command?.let { (if (tracks) nativeRows(it, "continuationItems") else null)
                    ?: rows(it, "continuationItems", "appendOrReloadAction") }
            }?.let { return it }
        }
        return findContainer(root.obj("contents"), tracks)
            ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
    }

    private fun findContainer(value: JsonElement?, tracks: Boolean, depth: Int = 0): PageRows? {
        if (depth > 12 || value == null || !value.isJsonObject) return null
        val container = value.asJsonObject
        val direct = if (tracks) listOf("musicPlaylistShelfRenderer", "musicShelfRenderer")
            else listOf("gridRenderer", "musicShelfRenderer", "musicPlaylistShelfRenderer")
        direct.firstNotNullOfOrNull { key -> container.obj(key)?.let { rows(it, if (key == "gridRenderer") "items" else "contents", key) } }
            ?.let { return it }
        container.obj("twoColumnBrowseResultsRenderer")?.let { twoColumn ->
            if (tracks) findContainer(twoColumn.get("secondaryContents"), tracks, depth + 1)?.let {
                return it.copy(source = "twoColumn.secondaryContents.${it.source}")
            }
            tabs(twoColumn, tracks, depth + 1)?.let { return it.copy(source = "twoColumn.${it.source}") }
        }
        container.obj("singleColumnBrowseResultsRenderer")?.let { tabs(it, tracks, depth + 1)?.let { page ->
            return page.copy(source = "singleColumn.${page.source}")
        } }
        for (name in listOf("sectionListRenderer", "sectionListContinuation", "itemSectionRenderer")) {
            container.obj(name)?.let { section ->
                val contents = section.array("contents") ?: return@let
                // The playlist shelf takes precedence over a secondary suggestions shelf.
                val preferred = if (tracks) contents.filter { it.obj("musicPlaylistShelfRenderer") != null } else emptyList()
                preferred.firstNotNullOfOrNull { findContainer(it, tracks, depth + 1) }
                    ?.let { return it.copy(source = "$name.${it.source}") }
                if (tracks) nativeRows(section, "contents")?.let { return it.copy(source = "$name.${it.source}") }
                contents.take(50).firstNotNullOfOrNull { findContainer(it, tracks, depth + 1) }
                    ?.let { return it.copy(source = "$name.${it.source}") }
                if (contents.isEmpty() || contents.any { it.obj("musicEmptyStateRenderer") != null }) return PageRows(emptyList(), null)
            }
        }
        // sectionListContinuation is already unwrapped by continuationContents.
        if (container.has("contents") && !container.has("tabs")) {
            container.array("contents")?.take(50)?.firstNotNullOfOrNull { findContainer(it, tracks, depth + 1) }?.let { return it }
        }
        return null
    }

    private fun tabs(container: JsonObject, tracks: Boolean, depth: Int): PageRows? {
        val tabs = container.array("tabs")?.take(10)?.mapNotNull { it.obj("tabRenderer") } ?: return null
        val selected = tabs.filter { it.get("selected").boolean() == true }
        return (selected + tabs).firstNotNullOfOrNull { tab ->
            findContainer(tab.get("content"), tracks, depth + 1)?.let { page ->
                page.copy(source = "tab${tabs.indexOf(tab)}.selected${tab.get("selected").boolean() == true}.${page.source}")
            }
        }
    }

    private fun rows(container: JsonObject, key: String, source: String): PageRows? {
        val items = container.array(key) ?: return null
        return PageRows(items.take(MAX_ROWS + 1), nextToken(container, items), source, overflow = items.size > MAX_ROWS + 1)
    }

    private fun nextToken(container: JsonObject, items: List<JsonElement>): String? =
        container.array("continuations").orEmpty().take(10).firstNotNullOfOrNull { entry ->
            continuation(entry.path("nextContinuationData", "continuation").text())
                ?: continuation(entry.path("nextRadioContinuationData", "continuation").text())
        } ?: items.asReversed().take(10).firstNotNullOfOrNull { entry ->
            val endpoint = entry.path("continuationItemRenderer", "continuationEndpoint")
            continuation(endpoint.path("continuationCommand", "token").text())
                ?: endpoint.path("commandExecutorCommand", "commands").arrayOrNull().orEmpty().take(10)
                    .firstNotNullOfOrNull { command ->
                        if (command.path("continuationCommand", "request").text() == "CONTINUATION_REQUEST_TYPE_BROWSE")
                            continuation(command.path("continuationCommand", "token").text()) else null
                    }
        }

    private fun playlistId(endpoint: JsonObject?): String? {
        val browseId = endpoint?.obj("browseEndpoint")?.get("browseId").text()
        val id = if (browseId?.startsWith("VL") == true) browseId.removePrefix("VL")
            else endpoint?.obj("watchPlaylistEndpoint")?.get("playlistId").text()
        return id?.takeIf(AccountLibraryParser::isPlaylistId)
    }

    private fun videoId(endpoint: JsonObject?): String? = endpoint?.obj("watchEndpoint")?.get("videoId").text()?.takeIf(StreamingUrls::isVideoId)
    private fun pageType(endpoint: JsonObject?): String? = endpoint.path("browseEndpoint", "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType").text()
    private fun continuation(value: String?): String? = value?.takeIf { it.length in 1..16_384 && it.all { char -> char.code in 0x21..0x7e } }

    private fun durationMillis(value: String?): Long? {
        if (value == null || !durationText.matches(value)) return null
        val parts = value.split(':').map(String::toLong)
        return parts.fold(0L) { seconds, part -> seconds * 60 + part } * 1000
    }

    private fun isThumbnail(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.rawQuery == null &&
            uri.rawFragment == null && uri.host in setOf("i.ytimg.com", "img.youtube.com")
    }.getOrDefault(false)

    internal fun readRoot(json: String): JsonObject {
        if (json.length > MAX_RESPONSE_CHARS) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in json) {
            if (quoted) {
                if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
            } else if (char == '"') quoted = true else if (char == '{' || char == '[') {
                if (++depth > 64) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            } else if (char == '}' || char == ']') depth--
        }
        val root = JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
            ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        if (root.has("error")) throw AccountAccessException(AccountFailure.ACCESS_DENIED)
        return root
    }

    private inline fun <T> sanitized(block: () -> T): T = try { block() } catch (e: AccountAccessException) {
        throw e
    } catch (_: Exception) { throw AccountAccessException(AccountFailure.INVALID_RESPONSE) }

    private fun JsonElement?.getOrNull(key: String): JsonElement? = if (this?.isJsonObject == true) asJsonObject.get(key) else null
    private fun JsonElement?.obj(key: String): JsonObject? = getOrNull(key)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonElement?.array(key: String): List<JsonElement>? = getOrNull(key).arrayOrNull()
    private fun JsonElement?.arrayOrNull(): List<JsonElement>? = this?.takeIf { it.isJsonArray }?.asJsonArray?.toList()
    private fun JsonElement?.path(vararg names: String): JsonElement? = names.fold(this) { value, name -> value.getOrNull(name) }
    private fun JsonElement?.text(): String? = this?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.let { if (it.isString || it.isNumber) it.asString else null }
    private fun JsonElement?.boolean(): Boolean? = this?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.let { if (it.isBoolean) it.asBoolean else null }
    private fun JsonElement?.runs(): List<JsonElement> = array("runs").orEmpty().take(50)
    private fun JsonElement?.displayText(limit: Int): String? = (getOrNull("simpleText").text()
        ?: runs().joinToString("") { it.getOrNull("text").text().orEmpty() }).trim().take(limit).takeIf(String::isNotBlank)
    private fun JsonObject.flexTexts(): List<JsonElement> = array("flexColumns").orEmpty().take(10).mapNotNull {
        it.obj("musicResponsiveListItemFlexColumnRenderer")?.get("text")
    }
}
