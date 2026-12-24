package code.name.monkey.retromusic.streaming

import java.util.Locale
import java.text.Normalizer

/** Personal shelves are derived from real listening history, never synthetic catalogue entries. */
internal data class StreamingHomeRecommendations(
    val quickPicks: List<StreamingTrack>,
    val forgottenFavorites: List<StreamingTrack>
) {
    companion object {
        private const val FORGOTTEN_AFTER_MS = 14L * 24 * 60 * 60 * 1_000

        fun from(
            library: StreamingLibrarySnapshot,
            discovery: List<StreamingTrack>,
            nowMs: Long = System.currentTimeMillis()
        ): StreamingHomeRecommendations {
            val recent = library.recentlyPlayed.sortedByDescending { it.lastPlayedAtMs }.distinctBy { it.track.id }
            val lastPlayed = recent.associate { it.track.id to it.lastPlayedAtMs }
            val forgotten = library.favorites.filter {
                (lastPlayed[it.id] ?: 0L) < nowMs - FORGOTTEN_AFTER_MS
            }.sortedBy { lastPlayed[it.id] ?: 0L }.take(12)
            val favoriteIds = library.favorites.mapTo(HashSet()) { it.id }
            // A recent song the listener also liked is a stronger radio seed than an incidental
            // recent play. Preserve recency within each group and keep discoveries represented.
            val familiar = recent.sortedByDescending { it.track.id in favoriteIds }.map { it.track }
            val sources = listOf(familiar, library.favorites, discovery)
            val candidates = buildList {
                // Interleave familiar songs and discoveries so one large shelf cannot dominate.
                for (index in 0 until 36) sources.forEach { source -> source.getOrNull(index)?.let(::add) }
            }.distinctBy { it.id }.filterNot(StreamingMusicDiscovery::isClearlyNonMusic)
                .distinctBy(StreamingMusicDiscovery::recordingFamily).toMutableList()
            val artistKeys = candidates.associate { it.id to streamingArtistIdentity(it.artist).ifBlank { it.id } }
            val picks = buildList<StreamingTrack> {
                val artistCounts = mutableMapOf<String, Int>()
                while (size < 12 && candidates.isNotEmpty()) {
                    val previousArtist = lastOrNull()?.let { artistKeys[it.id] }
                    // Prefer underrepresented artists, retaining source order for ties. Look
                    // beyond the first screen before truncating a large single-artist history.
                    val next = candidates.indices.minBy { index ->
                        val artist = artistKeys.getValue(candidates[index].id)
                        (artistCounts[artist] ?: 0) * 2 + if (artist == previousArtist) 1 else 0
                    }
                    val track = candidates.removeAt(next)
                    add(track)
                    val artist = artistKeys.getValue(track.id)
                    artistCounts[artist] = (artistCounts[artist] ?: 0) + 1
                }
            }
            return StreamingHomeRecommendations(picks, forgotten)
        }
    }
}

internal data class StreamingHomeQueries(
    val discovery: String,
    val videos: String,
    val albums: String,
    val personalized: Boolean,
    val albumArtists: List<String> = emptyList(),
    val discoveryQueries: List<String> = listOf(discovery),
    val radioSeeds: List<String> = emptyList(),
    val fallbackDiscoveryQuery: String? = null
) {
    companion object {
        fun from(library: StreamingLibrarySnapshot, fallback: String, revision: Int,
                 language: String = Locale.getDefault().language): StreamingHomeQueries {
            val listening = library.recentlyPlayed.sortedByDescending { it.lastPlayedAtMs }.map { it.track }
            val seeds = (listening + library.favorites).distinctBy { it.id }
                .filter { StreamingUrls.isVideoId(it.id) }
            val artists = (listening.map { it.artist } + library.favorites.map { it.artist })
                .map { it.trim().replace(artistChannelSuffix, "") }.filter { it.isNotBlank() }
                .distinctBy(::streamingArtistIdentity)
            val offset = if (artists.isEmpty()) 0 else revision.mod(artists.size)
            val artist = artists.getOrNull(offset)
            val discovery = if (artist != null) "$artist music"
                else if (revision == 0) fallback else "$fallback ${listOf("new releases", "live sessions", "new music")[revision.mod(3)]}"
            return StreamingHomeQueries(
                discovery = discovery.take(200),
                videos = "${artist ?: fallback} music video".take(200),
                albums = (artist ?: fallback).take(200),
                personalized = artist != null,
                albumArtists = (artists.drop(offset) + artists.take(offset)).take(3),
                discoveryQueries = if (artists.isEmpty()) listOf(discovery.take(200)) else
                    (artists.drop(offset) + artists.take(offset)).take(3).map { "$it music".take(200) }.distinct(),
                radioSeeds = if (seeds.isEmpty()) emptyList() else {
                    val seedOffset = revision.mod(seeds.size)
                    (seeds.drop(seedOffset) + seeds.take(seedOffset))
                        .distinctBy { streamingArtistIdentity(it.artist).ifBlank { it.id } }
                        .take(2).map { it.id }
                },
                fallbackDiscoveryQuery = if (artist == null)
                    (if (language == "es") "éxitos del momento" else "popular songs")
                        .takeUnless { it.equals(discovery, ignoreCase = true) }
                    else null
            )
        }
    }
}

private val artistChannelSuffix = Regex("(?i)(?:\\s*-\\s*topic|\\s+(?:official|oficial)|vevo)$")
private val artistCombiningMarks = Regex("\\p{M}+")
private val artistPunctuation = Regex("[^\\p{L}\\p{N}]+")

/** Compare artist identity, not title words: MAGIC! does not mean every album called Magic. */
internal fun streamingArtistIdentity(artist: String): String = Normalizer.normalize(
    artist.trim().replace(artistChannelSuffix, ""), Normalizer.Form.NFD)
    .replace(artistCombiningMarks, "").lowercase(Locale.ROOT).replace(artistPunctuation, "")

internal suspend fun streamingRecommendedAlbums(
    artists: List<String>,
    fallback: String,
    search: suspend (String) -> List<StreamingAlbum>
): List<StreamingAlbum> {
    if (artists.isEmpty()) return search(fallback).mapNotNull(StreamingAlbum::validated)
        .distinctBy { it.id }.take(12)
    for (artist in artists.take(3)) {
        val identity = streamingArtistIdentity(artist)
        if (identity.isBlank()) continue
        val albums = search(artist).mapNotNull(StreamingAlbum::validated)
            .filter { streamingArtistIdentity(it.artist) == identity }
            .distinctBy { it.id }.take(12)
        if (albums.isNotEmpty()) return albums
    }
    return emptyList()
}

/** Labels rank video recommendations; they cannot prove whether an upload has video. */
private val fullAlbumTitle = Regex("(?i)\\b(full\\s+album|complete\\s+album|álbum\\s+completo|album\\s+completo)\\b")
private val musicVideoTitle = Regex("(?i)\\b(music\\s+video|official\\s+video|video\\s+oficial|vídeo\\s+oficial|videoclip)\\b")
private val audioOnlyTitle = Regex("(?i)\\b(lyrics?|lyric\\s+video|letra|official\\s+audio|audio\\s+oficial)\\b")

internal fun streamingMusicVideos(tracks: List<StreamingTrack>): List<StreamingTrack> = tracks
    .distinctBy { it.id }
    .sortedByDescending { when {
        musicVideoTitle.containsMatchIn(it.title) && !audioOnlyTitle.containsMatchIn(it.title) -> 2
        audioOnlyTitle.containsMatchIn(it.title) || fullAlbumTitle.containsMatchIn(it.title) -> 0
        else -> 1
    } }.take(12)

/** Mix bounded provider pages without letting the first artist fill the entire shelf. */
internal fun streamingInterleaveDiscoveries(pages: List<List<StreamingTrack>>, maximum: Int = 30): List<StreamingTrack> =
    buildList {
        val seen = HashSet<String>()
        for (index in 0 until maximum.coerceAtLeast(0)) {
            for (page in pages) page.getOrNull(index)?.let { track ->
                if (seen.add(track.id) && size < maximum) add(track)
            }
        }
    }

/** Account ranking wins; public discovery fills gaps when the account feed is short/unavailable. */
internal fun streamingHomeDiscoveryMix(
    personal: List<StreamingTrack>,
    radio: List<StreamingTrack>,
    catalogue: List<StreamingTrack>,
    recentlyPlayed: Set<String>
): List<StreamingTrack> {
    val pages = listOf(personal, radio, catalogue)
        .map { tracks -> tracks.filterNot(StreamingMusicDiscovery::isClearlyNonMusic) }
    if (pages.first().isNotEmpty()) {
        return (pages.first() + streamingInterleaveDiscoveries(pages.drop(1).map { tracks ->
            tracks.filterNot { it.id in recentlyPlayed }
        })).distinctBy { it.id }.take(30)
    }
    val fresh = streamingInterleaveDiscoveries(pages.map { tracks ->
        tracks.filterNot { it.id in recentlyPlayed }
    })
    // Recent songs still belong in quick picks. Prefer discovery here but do not turn a provider
    // page containing familiar music into an empty home screen.
    return (fresh + streamingInterleaveDiscoveries(pages)).distinctBy { it.id }.take(30)
}
