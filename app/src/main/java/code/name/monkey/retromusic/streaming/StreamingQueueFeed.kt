package code.name.monkey.retromusic.streaming

import android.os.Bundle
import code.name.monkey.retromusic.streaming.account.YouTubeMixCursor
import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull

enum class StreamingQueueFeedSource { LOCAL, ACCOUNT, AUTOPLAY }

/** Repeat-one holds the current entry; repeat-all still finishes loading its finite playlist. */
internal fun streamingQueueFeedAllowed(source: StreamingQueueFeedSource, repeatMode: Int): Boolean =
    repeatMode != androidx.media3.common.Player.REPEAT_MODE_ONE &&
        (source != StreamingQueueFeedSource.AUTOPLAY || repeatMode == androidx.media3.common.Player.REPEAT_MODE_OFF)

/** Metadata cursor only; expiring audio URLs and OAuth credentials never enter the queue. */
data class StreamingQueueFeed(
    val playlistId: String,
    val source: StreamingQueueFeedSource,
    val nextOffset: Int? = null,
    val nextPageToken: String? = null,
    val accountKey: String? = null,
    val pageOffset: Int = 0,
    val anchorTrackId: String? = null
) {
    fun validated(): StreamingQueueFeed? {
        if (!playlistId.matches(playlistIdPattern)) return null
        return when (source) {
            StreamingQueueFeedSource.LOCAL -> takeIf {
                nextOffset != null && nextOffset >= 0 && nextPageToken == null &&
                    accountKey == null && pageOffset == 0 &&
                    (anchorTrackId == null || StreamingUrls.isVideoId(anchorTrackId))
            }
            StreamingQueueFeedSource.ACCOUNT -> takeIf {
                nextOffset == null && accountKey?.matches(accountKeyPattern) == true &&
                    anchorTrackId == null &&
                    pageOffset in 0..StreamingLibraryLimits.QUEUE &&
                    (nextPageToken != null || pageOffset > 0) &&
                    (nextPageToken == null || (nextPageToken.length in 1..16_384 &&
                        nextPageToken.all { character -> character.code in 0x21..0x7e }))
            }
            StreamingQueueFeedSource.AUTOPLAY -> takeIf {
                StreamingUrls.isVideoId(playlistId) && nextOffset == null &&
                    ((accountKey == null && nextPageToken?.startsWith("ytmix:") != true) || (accountKey?.matches(accountKeyPattern) == true &&
                        YouTubeMixCursor.decode(nextPageToken) != null)) &&
                    anchorTrackId == null && pageOffset == 0 &&
                    (nextPageToken == null || (nextPageToken.length in 1..16_384 &&
                        nextPageToken.all { character -> character.code in 0x21..0x7e }))
            }
        }
    }

    internal fun toBundle(): Bundle = Bundle().apply {
        putString("playlist", playlistId)
        putString("source", source.name)
        nextOffset?.let { putInt("offset", it) }
        putString("page", nextPageToken)
        putString("account", accountKey)
        putInt("page_offset", pageOffset)
        putString("anchor", anchorTrackId)
    }

    companion object {
        private val playlistIdPattern = Regex("[A-Za-z0-9_-]{1,150}")
        private val accountKeyPattern = Regex("[a-f0-9]{64}")

        fun autoplay(trackId: String): StreamingQueueFeed? =
            StreamingQueueFeed(trackId, StreamingQueueFeedSource.AUTOPLAY).validated()

        internal fun fromBundle(bundle: Bundle?): StreamingQueueFeed? {
            if (bundle == null) return null
            val source = StreamingQueueFeedSource.entries.firstOrNull { it.name == bundle.getString("source") }
                ?: return null
            return StreamingQueueFeed(
                bundle.getString("playlist").orEmpty(), source,
                bundle.takeIf { it.containsKey("offset") }?.getInt("offset"),
                bundle.getString("page"), bundle.getString("account"), bundle.getInt("page_offset", 0),
                bundle.getString("anchor")
            ).validated()
        }
    }
}

/** Keep radio discovery outside the finite queue: consumed tracks remain excluded after pruning. */
internal object StreamingAutoplayPlanner {
    fun freshCandidates(tracks: List<StreamingTrack>, queuedIds: Set<String>, recentIds: Set<String>,
                        maximum: Int, queuedTracks: List<StreamingTrack> = emptyList(),
                        seed: StreamingTrack? = null, preserveProviderOrder: Boolean = false): List<StreamingTrack> {
        if (maximum <= 0) return emptyList()
        val excluded = (queuedIds + recentIds).toMutableSet()
        val families = (queuedTracks + listOfNotNull(seed)).mapTo(HashSet(), StreamingMusicDiscovery::recordingFamily)
        val candidates = tracks.asSequence().filter {
            StreamingUrls.isVideoId(it.id) && !StreamingMusicDiscovery.isClearlyNonMusic(it) &&
                excluded.add(it.id) && families.add(StreamingMusicDiscovery.recordingFamily(it))
        }.toList()
        if (preserveProviderOrder) return candidates.take(maximum)
        // Music radio is diverse even with shuffle off. Preserve provider order within each artist
        // while interleaving artists, rather than filling a batch with one channel's covers.
        val artists = LinkedHashMap<String, ArrayDeque<StreamingTrack>>()
        candidates.forEach { track -> artists.getOrPut(StreamingMusicDiscovery.artistIdentity(track)
            .ifBlank { track.id }) { ArrayDeque() }.add(track) }
        val buckets = artists.entries.toMutableList()
        val seedArtist = seed?.let(StreamingMusicDiscovery::artistIdentity)
        if (buckets.size > 1 && buckets.first().key == seedArtist) {
            // A new page must not start with the same artist as its seed when related artists
            // are available. Keep the provider's order within each artist's recommendations.
            buckets.add(buckets.removeAt(0))
        }
        return buildList {
            while (size < maximum && buckets.any { it.value.isNotEmpty() }) {
                for ((_, bucket) in buckets) {
                    if (bucket.isNotEmpty()) add(bucket.removeFirst())
                    if (size == maximum) break
                }
            }
        }
    }

    /** A nonempty recommendation page can still be exhausted after queue/history filtering. */
    suspend fun discoverCandidates(recommendations: List<StreamingTrack>, seed: StreamingTrack?,
                                   queuedIds: Set<String>, recentIds: Set<String>, maximum: Int,
                                   queuedTracks: List<StreamingTrack> = emptyList(),
                                   preserveProviderOrder: Boolean = false,
                                   searchPage: suspend (String, String?) -> StreamingSearchResultsPage): List<StreamingTrack> {
        val related = freshCandidates(recommendations, queuedIds, recentIds, maximum, queuedTracks, seed,
            preserveProviderOrder)
        if (related.isNotEmpty() || maximum <= 0 || seed == null) return related
        val embeddedArtist = seed.title.split(Regex("\\s+[â€“â€”-]\\s+"), limit = 2)
            .takeIf { it.size == 2 }?.first()?.trim()?.takeIf { it.length in 2..80 }
        val artist = seed.artist.trim().replace(Regex("(?i)(?:\\s*-\\s*topic|vevo)$"), "").trim()
        val queries = listOfNotNull(
            artist.takeIf { it.isNotBlank() }?.let { "$it music" },
            embeddedArtist?.takeIf { StreamingMusicDiscovery.normalize(it) != StreamingMusicDiscovery.normalize(artist) }
                ?.let { "$it music" } ?: artist.takeIf { it.isNotBlank() }?.let { "$it similar music" }
        ).map { it.take(200) }.distinct()
        for (query in queries) {
            var continuation: String? = null
            var pages = 0
            // Check beyond a cached first page without turning optional discovery into an
            // unbounded search. Do not search the same song title: that creates an endless queue
            // of Windfall lyrics/official/cover versions instead of discovering other music.
            while (pages++ < 2) {
                val page = try {
                    // Optional artist fallback must not delay continuous playback behind a
                    // slow catalogue endpoint. Cancellation still propagates to its HTTP call.
                    withTimeoutOrNull(6_000L) { searchPage(query, continuation) } ?: break
                } catch (_: IOException) {
                    // Artist and similar-music searches are independent fallbacks. A failed
                    // query/cursor must not discard the remaining ways to extend the radio.
                    break
                }
                val fresh = freshCandidates(page.tracks, queuedIds, recentIds, maximum, queuedTracks, seed)
                if (fresh.isNotEmpty()) return fresh
                val next = page.nextPageToken ?: break
                if (next == continuation) break
                continuation = next
            }
        }
        return emptyList()
    }

    fun nextSeed(tracks: List<StreamingTrack>, visitedSeedIds: Set<String>,
                 random: java.util.Random): StreamingTrack? {
        val available = tracks.filter { StreamingUrls.isVideoId(it.id) && it.id !in visitedSeedIds &&
            !StreamingMusicDiscovery.isClearlyNonMusic(it) }
            .distinctBy { it.id }
        return available.takeIf { it.isNotEmpty() }?.let { it[random.nextInt(it.size)] }
    }
}

/** Select already-consumed occurrences for removal, keeping a bounded previous-track history. */
internal object StreamingQueueFeedWindow {
    fun hasCapacity(playbackOrder: List<Int>, currentIndex: Int, maximum: Int): Boolean =
        playbackOrder.size < maximum ||
            playbackOrder.size - removals(playbackOrder, currentIndex, 1, maximum).size < maximum

    fun removals(playbackOrder: List<Int>, currentIndex: Int, incomingCount: Int,
                 maximum: Int, previousToKeep: Int = 20): List<Int> {
        val currentPosition = playbackOrder.indexOf(currentIndex)
        if (currentPosition < 0) return emptyList()
        val excess = (playbackOrder.size + incomingCount - maximum).coerceAtLeast(0)
        return playbackOrder.take((currentPosition - previousToKeep).coerceAtLeast(0))
            .take(excess).sortedDescending()
    }
}
