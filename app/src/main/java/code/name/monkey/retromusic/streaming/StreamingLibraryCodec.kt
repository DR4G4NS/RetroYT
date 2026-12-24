package code.name.monkey.retromusic.streaming

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.URI
import java.util.Locale

/** Explicit fields prevent Gson reflection from admitting nulls or retaining unexpected URLs. */
internal object StreamingLibraryCodec {
    private val gson = Gson()
    private val whitespace = Regex("\\s+")
    private val playlistId = Regex("[A-Za-z0-9_-]{1,80}")
    private const val VERSION = 1

    fun encode(snapshot: StreamingLibrarySnapshot): String = encode(snapshot, null)

    fun encode(snapshot: StreamingLibrarySnapshot, queueGeneration: String?): String = gson.toJson(JsonObject().apply {
        if (queueGeneration != null) addProperty("queueGeneration", queueGeneration)
        addProperty("version", VERSION)
        add("favorites", tracksJson(snapshot.favorites))
        add("pendingFavoriteChanges", JsonArray().apply {
            snapshot.pendingFavoriteChanges.forEach { change -> add(JsonObject().apply {
                addProperty("videoId", change.videoId)
                addProperty("accountKey", change.accountKey)
                addProperty("favorite", change.favorite)
                addProperty("revision", change.revision)
                change.failure?.let { addProperty("failure", it.name) }
            }) }
        })
        add("recentlyPlayed", JsonArray().apply {
            snapshot.recentlyPlayed.forEach { entry -> add(JsonObject().apply {
                add("track", trackJson(entry.track))
                addProperty("lastPlayedAtMs", entry.lastPlayedAtMs)
            }) }
        })
        add("searchHistory", JsonArray().apply { snapshot.searchHistory.forEach(::add) })
        add("playlists", JsonArray().apply {
            snapshot.playlists.forEach { playlist -> add(JsonObject().apply {
                addProperty("id", playlist.id)
                addProperty("name", playlist.name)
                add("tracks", tracksJson(playlist.tracks))
                addProperty("createdAtMs", playlist.createdAtMs)
                addProperty("updatedAtMs", playlist.updatedAtMs)
                addProperty("trackCount", playlist.trackCount)
                playlist.remoteImport?.let { remote -> add("remoteImport", JsonObject().apply {
                    addProperty("remotePlaylistId", remote.remotePlaylistId)
                    addProperty("accountKey", remote.accountKey)
                    remote.nextPageToken?.let { addProperty("nextPageToken", it) }
                    add("pageTrackCounts", JsonArray().apply { remote.pageTrackCounts.forEach(::add) })
                    add("pageIds", JsonArray().apply { remote.pageIds.forEach(::add) })
                    addProperty("complete", remote.complete)
                    addProperty("failed", remote.failed)
                }) }
            }) }
        })
        add("playback", JsonObject().apply {
            add("tracks", tracksJson(snapshot.playback.tracks))
            addProperty("index", snapshot.playback.index)
            addProperty("positionMs", snapshot.playback.positionMs)
            addProperty("repeatMode", snapshot.playback.repeatMode)
            addProperty("shuffleEnabled", snapshot.playback.shuffleEnabled)
            addProperty("shuffleMode", snapshot.playback.shuffleMode.name)
            addProperty("shuffleSeed", snapshot.playback.shuffleSeed)
            add("shuffleOrder", JsonArray().apply { snapshot.playback.shuffleOrder.forEach(::add) })
            snapshot.playback.queueFeed?.let { feed -> add("queueFeed", JsonObject().apply {
                addProperty("playlistId", feed.playlistId)
                addProperty("source", feed.source.name)
                feed.nextOffset?.let { addProperty("nextOffset", it) }
                feed.nextPageToken?.let { addProperty("nextPageToken", it) }
                feed.accountKey?.let { addProperty("accountKey", it) }
                addProperty("pageOffset", feed.pageOffset)
                feed.anchorTrackId?.let { addProperty("anchorTrackId", it) }
            }) }
        })
    })

    /** A newer format is preserved and reported, rather than overwritten by an older app. */
    fun decode(encoded: String): StreamingLibrarySnapshot? = try {
        val root = JsonParser.parseString(encoded).takeIf(JsonElement::isJsonObject)?.asJsonObject
        if (root == null || root.long("version") == null) null else {
            if (root.long("version") != VERSION.toLong()) {
                throw IOException("Unsupported streaming library version")
            }
            val recentIds = mutableSetOf<String>()
            val queryKeys = mutableSetOf<String>()
            val playlistIds = mutableSetOf<String>()
            val playlistNames = mutableSetOf<String>()
            val playback = root.obj("playback")
            StreamingLibrarySnapshot(
                isLoaded = true,
                favorites = parseTracks(root.array("favorites"), StreamingLibraryLimits.FAVORITES),
                pendingFavoriteChanges = parseFavoriteChanges(root.array("pendingFavoriteChanges")),
                recentlyPlayed = root.array("recentlyPlayed").asSequence().mapNotNull { element ->
                    val entry = element.objectOrNull() ?: return@mapNotNull null
                    val track = parseTrack(entry.get("track")) ?: return@mapNotNull null
                    if (!recentIds.add(track.id)) return@mapNotNull null
                    StreamingHistoryEntry(track, (entry.long("lastPlayedAtMs") ?: 0L).coerceAtLeast(0))
                }.take(StreamingLibraryLimits.RECENTLY_PLAYED).toList(),
                searchHistory = root.array("searchHistory").asSequence().mapNotNull {
                    it.stringOrNull()?.let(::normalizeQuery)?.takeIf(String::isNotBlank)
                }.filter { queryKeys.add(it.lowercase(Locale.ROOT)) }
                    .take(StreamingLibraryLimits.SEARCH_HISTORY).toList(),
                playlists = root.array("playlists").asSequence().mapNotNull { element ->
                    val item = element.objectOrNull() ?: return@mapNotNull null
                    val id = item.string("id")?.takeIf(playlistId::matches) ?: return@mapNotNull null
                    val name = item.string("name")?.let(::normalizeName)
                        ?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    if (!playlistIds.add(id) || !playlistNames.add(name.lowercase(Locale.ROOT))) {
                        return@mapNotNull null
                    }
                    val created = (item.long("createdAtMs") ?: 0L).coerceAtLeast(0)
                    val remote = parseRemoteImport(item.obj("remoteImport"))
                    val tracks = parseTracks(item.array("tracks"), if (remote != null) {
                        StreamingLibraryLimits.IMPORT_PREVIEW
                    } else StreamingLibraryLimits.PLAYLIST_TRACKS)
                    StreamingPlaylist(
                        id, name, tracks,
                        created, (item.long("updatedAtMs") ?: created).coerceAtLeast(created),
                        trackCount = remote?.pageTrackCounts?.sum() ?: tracks.size,
                        remoteImport = remote
                    )
                }.take(StreamingLibraryLimits.PLAYLISTS).toList(),
                playback = sanitizePlayback(StreamingPlaybackSnapshot(
                    // Preserve duplicate queue entries and their original indices.
                    tracks = playback?.array("tracks")?.map { element ->
                        parseTrack(element) ?: StreamingTrack("", "", "", 0, null)
                    } ?: emptyList(),
                    index = playback?.long("index")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                    positionMs = playback?.long("positionMs") ?: 0,
                    repeatMode = playback?.long("repeatMode")?.takeIf { it in 0L..2L }?.toInt() ?: 0,
                    shuffleEnabled = playback?.get("shuffleEnabled")?.let {
                        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
                    } ?: false,
                    shuffleMode = playback?.string("shuffleMode")?.let { value ->
                        StreamingShuffleMode.entries.firstOrNull { it.name == value }
                    } ?: if (playback?.get("shuffleEnabled")?.let {
                        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
                    } == true) StreamingShuffleMode.RANDOM else StreamingShuffleMode.OFF,
                    shuffleSeed = playback?.long("shuffleSeed") ?: 0L,
                    shuffleOrder = playback?.array("shuffleOrder")?.mapNotNull { element ->
                        element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                            ?.asString?.toIntOrNull()
                    } ?: emptyList(),
                    queueFeed = parseQueueFeed(playback?.obj("queueFeed"))
                ))
            )
        }
    } catch (_: RuntimeException) {
        null
    } catch (_: StackOverflowError) {
        // A badly damaged or excessively nested local file must not crash app startup.
        null
    }

    fun normalizeQuery(query: String): String = query.trim().replace(whitespace, " ").take(200)

    fun normalizeName(name: String): String = name.trim().replace(whitespace, " ").take(80)

    fun sanitizeTrack(track: StreamingTrack): StreamingTrack? {
        if (!StreamingUrls.isVideoId(track.id)) return null
        return track.copy(
            title = track.title.trim().take(512).ifBlank { track.id },
            artist = track.artist.trim().take(256),
            durationMs = track.durationMs.coerceAtLeast(0),
            thumbnailUrl = track.thumbnailUrl?.takeIf(::isPersistentThumbnail)
        )
    }

    fun sanitizePlayback(snapshot: StreamingPlaybackSnapshot): StreamingPlaybackSnapshot {
        val selectedIndex = snapshot.index.coerceIn(0, (snapshot.tracks.size - 1).coerceAtLeast(0))
        var index = 0
        val tracks = snapshot.tracks.take(StreamingLibraryLimits.QUEUE).mapIndexedNotNull { original, track ->
            sanitizeTrack(track)?.also { if (original < selectedIndex) index++ }
        }
        if (tracks.isEmpty()) return StreamingPlaybackSnapshot(
            repeatMode = snapshot.repeatMode.takeIf { it in 0..2 } ?: 0,
            shuffleEnabled = snapshot.shuffleMode != StreamingShuffleMode.OFF,
            shuffleMode = snapshot.shuffleMode,
            shuffleSeed = snapshot.shuffleSeed
        )
        index = index.coerceIn(0, tracks.lastIndex)
        val duration = tracks[index].durationMs
        // If the selected track was invalid, the replacement must begin from its own start.
        val selectedSurvived = selectedIndex < StreamingLibraryLimits.QUEUE &&
            sanitizeTrack(snapshot.tracks[selectedIndex]) != null
        val position = if (selectedSurvived) snapshot.positionMs.coerceAtLeast(0) else 0
        return StreamingPlaybackSnapshot(
            tracks = tracks, index = index,
            positionMs = if (duration > 0) position.coerceAtMost(duration) else position,
            repeatMode = snapshot.repeatMode.takeIf { it in 0..2 } ?: 0,
            shuffleEnabled = snapshot.shuffleMode != StreamingShuffleMode.OFF,
            shuffleMode = snapshot.shuffleMode,
            shuffleSeed = snapshot.shuffleSeed,
            shuffleOrder = snapshot.shuffleOrder.takeIf { order ->
                tracks.size == snapshot.tracks.size && order.size == tracks.size &&
                    order.toSet().size == tracks.size && order.all { it in tracks.indices }
            }.orEmpty(),
            queueFeed = sanitizeQueueFeed(snapshot.queueFeed)
        )
    }

    fun encodeTrackPage(tracks: List<StreamingTrack>): String = gson.toJson(tracksJson(tracks))

    fun decodeTrackPage(encoded: String): List<StreamingTrack> {
        val root = try { JsonParser.parseString(encoded) } catch (_: RuntimeException) {
            throw IOException("Invalid playlist page")
        }
        if (!root.isJsonArray || root.asJsonArray.size() > StreamingLibraryLimits.IMPORT_PAGE_TRACKS) {
            throw IOException("Invalid playlist page")
        }
        val tracks = parseTracks(root.asJsonArray, StreamingLibraryLimits.IMPORT_PAGE_TRACKS)
        if (tracks.size != root.asJsonArray.size()) throw IOException("Invalid playlist page")
        return tracks
    }

    private fun parseRemoteImport(item: JsonObject?): StreamingRemoteImport? {
        item ?: return null
        val id = item.string("remotePlaylistId")?.takeIf {
            it.matches(Regex("[A-Za-z0-9_-]{1,150}"))
        } ?: return null
        val accountKey = item.string("accountKey")?.takeIf {
            it.matches(Regex("[a-f0-9]{64}"))
        } ?: return null
        val next = item.string("nextPageToken")
        if (next != null && (next.length !in 1..16_384 || next.any { it.code !in 0x21..0x7e })) return null
        val counts = item.array("pageTrackCounts")
        if (counts.size() > StreamingLibraryLimits.IMPORT_PAGES) return null
        val sizes = counts.map { element ->
            element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asString?.toIntOrNull()?.takeIf { it in 0..StreamingLibraryLimits.IMPORT_PAGE_TRACKS }
                ?: return null
        }
        val complete = item.get("complete")?.let {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
        } ?: false
        if (complete && next != null) return null
        val pageIds = item.array("pageIds").map { element ->
            element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asString?.toIntOrNull()?.takeIf { it in 0 until StreamingLibraryLimits.IMPORT_PAGE_FILES }
                ?: return null
        }
        if (pageIds.isNotEmpty() && (pageIds.size != sizes.size || pageIds.toSet().size != pageIds.size)) return null
        val failed = item.get("failed")?.let {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
        } ?: false
        return StreamingRemoteImport(id, accountKey, next, sizes, complete, pageIds, failed && !complete)
    }

    private fun parseQueueFeed(item: JsonObject?): StreamingQueueFeed? {
        item ?: return null
        val source = item.string("source")?.let { value -> StreamingQueueFeedSource.entries.firstOrNull { it.name == value } }
            ?: return null
        val anchor = item.string("anchorTrackId")
        if (anchor != null && !StreamingUrls.isVideoId(anchor)) return null
        return sanitizeQueueFeed(StreamingQueueFeed(
            playlistId = item.string("playlistId") ?: return null,
            source = source,
            nextOffset = item.long("nextOffset")?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt(),
            nextPageToken = item.string("nextPageToken"), accountKey = item.string("accountKey"),
            pageOffset = item.long("pageOffset")?.takeIf { it in 0..StreamingLibraryLimits.IMPORT_PAGE_TRACKS.toLong() }?.toInt() ?: 0,
            anchorTrackId = anchor
        ))
    }

    private fun sanitizeQueueFeed(feed: StreamingQueueFeed?): StreamingQueueFeed? {
        feed ?: return null
        if (!feed.playlistId.matches(Regex("[A-Za-z0-9_-]{1,150}"))) return null
        return when (feed.source) {
            StreamingQueueFeedSource.LOCAL -> feed.takeIf { it.nextOffset != null && it.nextOffset >= 0 &&
                (it.anchorTrackId == null || StreamingUrls.isVideoId(it.anchorTrackId)) }
                ?.copy(nextPageToken = null, accountKey = null, pageOffset = 0)
            StreamingQueueFeedSource.ACCOUNT -> feed.takeIf {
                it.anchorTrackId == null &&
                it.accountKey?.matches(Regex("[a-f0-9]{64}")) == true &&
                    it.pageOffset in 0..StreamingLibraryLimits.IMPORT_PAGE_TRACKS &&
                    (it.nextPageToken?.let { token -> token.length in 1..16_384 && token.all { char -> char.code in 0x21..0x7e } }
                        ?: (it.pageOffset > 0))
            }?.copy(nextOffset = null)
            StreamingQueueFeedSource.AUTOPLAY -> feed.validated()
        }
    }

    private fun isPersistentThumbnail(url: String): Boolean {
        if (url.length > 2048 || !StreamingUrls.isHttps(url)) return false
        return runCatching {
            val uri = URI(url)
            val host = uri.host.lowercase(Locale.ROOT)
            listOf("ytimg.com", "ggpht.com", "googleusercontent.com").any {
                host == it || host.endsWith(".$it")
            } && uri.rawQuery.orEmpty().split('&').none {
                it.substringBefore('=').lowercase(Locale.ROOT) in
                    setOf("expire", "signature", "sig", "lsig")
            }
        }.getOrDefault(false)
    }

    private fun parseFavoriteChanges(array: JsonArray): List<StreamingFavoriteChange> {
        val keys = HashSet<Pair<String, String>>()
        return array.asSequence().mapNotNull { element ->
            val item = element.objectOrNull() ?: return@mapNotNull null
            val videoId = item.string("videoId")?.takeIf(StreamingUrls::isVideoId) ?: return@mapNotNull null
            val accountKey = item.string("accountKey")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
                ?: return@mapNotNull null
            val favorite = item.get("favorite")?.takeIf {
                it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
            }?.asBoolean ?: return@mapNotNull null
            val revision = item.long("revision")?.takeIf { it > 0 && it < Long.MAX_VALUE }
                ?: return@mapNotNull null
            if (!keys.add(accountKey to videoId)) return@mapNotNull null
            StreamingFavoriteChange(videoId, accountKey, favorite, revision,
                item.string("failure")?.let { value -> StreamingFavoriteSyncFailure.entries.firstOrNull { it.name == value } })
        }.take(StreamingLibraryLimits.FAVORITE_CHANGES).toList()
    }

    private fun parseTracks(array: JsonArray, limit: Int): List<StreamingTrack> {
        val ids = mutableSetOf<String>()
        return array.asSequence().mapNotNull(::parseTrack).filter { ids.add(it.id) }.take(limit).toList()
    }

    private fun parseTrack(element: JsonElement?): StreamingTrack? {
        val item = element?.objectOrNull() ?: return null
        return sanitizeTrack(StreamingTrack(
            id = item.string("id") ?: return null,
            title = item.string("title").orEmpty(),
            artist = item.string("artist").orEmpty(),
            durationMs = item.long("durationMs") ?: 0L,
            thumbnailUrl = item.string("thumbnailUrl")
        ))
    }

    private fun tracksJson(tracks: List<StreamingTrack>): JsonArray = JsonArray().apply {
        tracks.forEach { add(trackJson(it)) }
    }

    private fun trackJson(track: StreamingTrack): JsonObject = JsonObject().apply {
        addProperty("id", track.id)
        addProperty("title", track.title)
        addProperty("artist", track.artist)
        addProperty("durationMs", track.durationMs)
        track.thumbnailUrl?.let { addProperty("thumbnailUrl", it) }
    }

    private fun JsonElement.objectOrNull(): JsonObject? = takeIf { isJsonObject }?.asJsonObject
    private fun JsonElement.stringOrNull(): String? =
        takeIf { isJsonPrimitive && asJsonPrimitive.isString }?.asString
    private fun JsonObject.obj(key: String): JsonObject? = get(key)?.objectOrNull()
    private fun JsonObject.string(key: String): String? = get(key)?.stringOrNull()
    private fun JsonObject.long(key: String): Long? = get(key)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isNumber
    }?.asString?.toLongOrNull()
    private fun JsonObject.array(key: String): JsonArray =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
}
