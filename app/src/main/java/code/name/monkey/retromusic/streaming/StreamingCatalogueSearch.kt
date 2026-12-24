package code.name.monkey.retromusic.streaming

import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import java.io.IOException
import java.net.URI
import java.text.Normalizer
import java.util.Locale

internal enum class StreamingSearchFilter { SONGS, MUSIC_VIDEOS, VIDEOS, ALL }

internal data class StreamingSearchPage(
    val tracks: List<StreamingTrack>,
    val suggestion: String = "",
    val nextPageToken: String? = null
)

internal data class StreamingCatalogueResultsPage(
    val tracks: List<StreamingTrack>,
    val continuations: List<String> = emptyList()
) {
    val nextPageToken: String? get() = continuations.firstOrNull()
}

/** Keep music metadata and include uploads that YouTube has not classified as music. */
internal class StreamingCatalogueSearch(
    private val musicOnly: Boolean = false,
    private val fetch: (String, StreamingSearchFilter) -> StreamingSearchPage
) {
    fun search(query: String): List<StreamingTrack> = searchPage(query).tracks

    fun searchPage(query: String): StreamingCatalogueResultsPage {
        val normalized = StreamingSearchQuery.normalize(query)
        if (normalized.isBlank()) return StreamingCatalogueResultsPage(emptyList())
        checkInterrupted()
        val first = try {
            fetch(normalized, StreamingSearchFilter.SONGS)
        } catch (failure: ParsingException) {
            if (musicOnly) throw failure
            // The ordinary video extractor provides a separate parser when Music changes its UI.
            checkInterrupted()
            return fetch(normalized, StreamingSearchFilter.ALL).result()
        }
        checkInterrupted()
        var usedMusicFallback = false
        fun musicFallback(failure: Exception): StreamingSearchPage {
            checkInterrupted()
            if (musicOnly) {
                if (first.tracks.isEmpty()) throw failure
                return StreamingSearchPage(emptyList())
            }
            usedMusicFallback = true
            return try { fetch(normalized, StreamingSearchFilter.MUSIC_VIDEOS) }
            catch (_: IOException) {
                checkInterrupted()
                if (first.tracks.isEmpty()) throw failure
                StreamingSearchPage(emptyList())
            } catch (_: ExtractionException) {
                checkInterrupted()
                if (first.tracks.isEmpty()) throw failure
                StreamingSearchPage(emptyList())
            }
        }
        val videoPage = try {
            // A matching official song does not imply that covers, live performances, mixes or
            // independent uploads are present in Music. Always search the original video query.
            // The main YouTube search includes playable uploads inside shelves and Shorts that
            // its Videos filter can omit. Project only streams at the extractor boundary.
            fetch(normalized, if (musicOnly) StreamingSearchFilter.MUSIC_VIDEOS else StreamingSearchFilter.ALL)
        } catch (failure: IOException) {
            musicFallback(failure)
        } catch (failure: ExtractionException) {
            musicFallback(failure)
        }
        val songs = first.tracks
        // Explicit browsing must keep uploads even when their title looks like a tutorial,
        // montage or reaction. Title heuristics belong to automatic radio, not user searches.
        val videos = if (musicOnly) videoPage.tracks.filterNot(StreamingMusicDiscovery::isClearlyNonMusic)
            else videoPage.tracks
        val originals = songs + videos
        val suggestion = StreamingSearchQuery.normalize(first.suggestion.ifBlank { videoPage.suggestion })
        val exactMatches = originals.filter { StreamingSearchQuery.matches(normalized, it) ||
            StreamingSearchQuery.versionMatch(normalized, it) }
        // Context such as an anime/movie may not be written in a song's title or artist. Keep a
        // native top song whose title appears in the query above keyword-stuffed video uploads.
        val nativeTopId = songs.firstOrNull()?.takeIf {
            StreamingSearchQuery.hasTitlePhrase(normalized, it)
        }?.id
        var supplement = StreamingSearchPage(emptyList())
        val correctedQuery = suggestion.takeIf { it.isNotEmpty() && !it.equals(normalized, true) &&
            StreamingSearchQuery.preservesModifiers(normalized, it) }
        if (!usedMusicFallback && exactMatches.isEmpty() && nativeTopId == null &&
            (!musicOnly || (originals.isEmpty() && correctedQuery != null))) {
            checkInterrupted()
            // YouTube can return an unrelated page for a typo rather than an empty page. Keep
            // the original results, but try its correction when no title/artist actually matches.
            // Never let correction erase an independent artist or a requested live/cover version.
            supplement = try {
                if (correctedQuery != null) fetch(correctedQuery, StreamingSearchFilter.SONGS)
                // Version queries benefit from YouTube's dedicated Videos ranking; other
                // searches can recover Music videos. Bound all recovery to 3 requests.
                else fetch(normalized, if (!musicOnly && StreamingSearchQuery.hasVersionModifiers(normalized))
                    StreamingSearchFilter.VIDEOS else StreamingSearchFilter.MUSIC_VIDEOS)
            } catch (failure: IOException) {
                checkInterrupted()
                if (originals.isEmpty()) throw failure
                StreamingSearchPage(emptyList())
            } catch (failure: ExtractionException) {
                checkInterrupted()
                if (originals.isEmpty()) throw failure
                StreamingSearchPage(emptyList())
            }
        }
        checkInterrupted()
        val combined = (originals + supplement.tracks).distinctBy { it.id }
        if (musicOnly) {
            // Discovery seeds describe an artist/mood, not an exact song request. Lexical
            // ranking would promote e.g. classical works named "Canciones populares" over
            // the provider's recommended songs. Radio/Home keep native order and provenance.
            return StreamingCatalogueResultsPage(combined,
                listOfNotNull(first.nextPageToken, videoPage.nextPageToken, supplement.nextPageToken).distinct())
        }
        // A matching video-only release should precede unrelated song results. Preserve provider
        // order within each group and the official song metadata when a video ID appears twice.
        val matches = (exactMatches + supplement.tracks.filter { StreamingSearchQuery.matches(normalized, it) ||
            StreamingSearchQuery.versionMatch(normalized, it) })
            .mapTo(HashSet()) { it.id }
        val matchingVideoOnly = videos.any { it.id in matches } && songs.none { it.id in matches }
        val continuations = if (matchingVideoOnly) listOfNotNull(videoPage.nextPageToken, first.nextPageToken)
            else listOfNotNull(first.nextPageToken, videoPage.nextPageToken)
        val correctedMatches = supplement.tracks.filter {
            correctedQuery?.let { query -> StreamingSearchQuery.matches(query, it) } == true
        }.mapTo(HashSet()) { it.id }
        val ranks = (originals + supplement.tracks).groupBy { it.id }.mapValues { (_, versions) ->
            versions.maxOf { track -> when {
                StreamingSearchQuery.exactTitle(normalized, track) -> 8
                track.id in matches || track.id == nativeTopId -> 6
                track.id in correctedMatches -> 4
                StreamingSearchQuery.closeMatch(normalized, track) -> 2
                else -> 0
            } + if (StreamingMusicDiscovery.isClearlyNonMusic(track)) 0 else 1 }
        }
        val supplementalPages = listOfNotNull(supplement.nextPageToken)
        val preferSupplement = supplement.tracks.any { it.id in matches || it.id in correctedMatches }
        return StreamingCatalogueResultsPage(
            combined.sortedByDescending { ranks[it.id] ?: 0 },
            (if (preferSupplement) supplementalPages + continuations else continuations + supplementalPages).distinct()
        )
    }

    private fun StreamingSearchPage.result() =
        StreamingCatalogueResultsPage(tracks.distinctBy { it.id }, listOfNotNull(nextPageToken))

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Search cancelled")
    }
}

internal object StreamingSearchQuery {
    private val whitespace = Regex("[\\s\\p{Z}]+")
    private val combiningMarks = Regex("\\p{M}+")
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val versionModifiers = setOf("metal", "rock", "cover", "remix", "live", "acoustic",
        "instrumental", "karaoke", "slowed", "sped", "piano", "guitar", "remaster", "remastered",
        "concierto", "acustico", "version", "extended", "extendida", "extendido", "jumpstyle",
        "hardstyle", "nightcore", "mix", "edit", "bootleg", "mashup", "reverb", "bass", "8d",
        "loop", "looped", "full", "completa", "completo", "original")

    fun normalize(query: String): String = query.trim().replace(whitespace, " ").take(200)

    fun hasVersionModifiers(query: String): Boolean = words(query).any { it in versionModifiers }

    /** An upload can shorten repeated lyrics in its title while retaining every requested edit. */
    fun versionMatch(query: String, track: StreamingTrack): Boolean {
        val queryWords = words(query)
        if (queryWords.none { it in versionModifiers }) return false
        // Only version queries may collapse repeated title words. An ordinary Bang Bang
        // result must still never rank as an exact match for Bang Bang Bang.
        return matches(queryWords.distinct().joinToString(" "), track)
    }

    fun matches(query: String, track: StreamingTrack): Boolean {
        val tokens = words(query)
        if (tokens.isEmpty()) return true
        val metadata = words("${track.title} ${track.artist}")
        // Artist names are commonly concatenated by the provider (TheFatRat, deadmau5) while
        // people type them with spaces. Match adjacent words without weakening genre/version terms.
        val compounds = mutableMapOf<String, MutableList<IntRange>>()
        metadata.indices.forEach { start ->
            for (count in 1..minOf(4, metadata.size - start)) {
                val compound = metadata.subList(start, start + count).joinToString("")
                compounds.getOrPut(compound) { mutableListOf() }.add(start until start + count)
            }
        }
        val consumed = BooleanArray(metadata.size)
        var offset = 0
        while (offset < tokens.size) {
            val match = (minOf(4, tokens.size - offset) downTo 1).firstNotNullOfOrNull { count ->
                val compound = tokens.subList(offset, offset + count).joinToString("")
                compounds[compound]?.firstOrNull { span -> span.none { consumed[it] } }?.let { count to it }
            } ?: return false
            match.second.forEach { consumed[it] = true }
            offset += match.first
        }
        return true
    }

    fun exactTitle(query: String, track: StreamingTrack): Boolean {
        val title = words(track.title).joinToString("")
        return title.isNotEmpty() && words(query).joinToString("") == title
    }

    fun preservesModifiers(original: String, suggestion: String): Boolean {
        val corrected = words(suggestion).toSet()
        return words(original).filter { it in versionModifiers }.all { it in corrected }
    }

    fun hasTitlePhrase(query: String, track: StreamingTrack): Boolean {
        if (!preservesModifiers(query, "${track.title} ${track.artist}")) return false
        val titleWords = words(track.title)
        val title = titleWords.joinToString("")
        // Avoid promoting generic short titles merely occurring inside an artist or description.
        if (title.length < 5 || (titleWords.size == 1 && title.length < 8)) return false
        val queryWords = words(query)
        // "Bang Bang" is not the contextual top song for "Bang Bang Bang". Extra occurrences
        // of the same title words carry meaning, unlike extra anime/artist context.
        if (queryWords.all { it in titleWords } && queryWords.joinToString("") != title) return false
        return queryWords.indices.any { start ->
            (1..minOf(8, queryWords.size - start)).any { count ->
                queryWords.subList(start, start + count).joinToString("") == title
            }
        }
    }

    /** Ranking only: never discard the provider's lyric/semantic matches or rewrite the query. */
    fun closeMatch(query: String, track: StreamingTrack): Boolean {
        val tokens = words(query)
        if (tokens.isEmpty()) return true
        val metadata = words("${track.title} ${track.artist}").toMutableList()
        return tokens.all { token ->
            val exact = metadata.indexOf(token)
            val index = if (exact >= 0) exact else if (token !in versionModifiers && token.length >= 4)
                metadata.indexOfFirst { word -> oneEditApart(token, word) } else -1
            (index >= 0).also { if (it) metadata.removeAt(index) }
        }
    }

    // One insertion, deletion, substitution or adjacent transposition. Short names and version
    // modifiers stay exact so e.g. a live recording cannot outrank a requested metal cover.
    private fun oneEditApart(first: String, second: String): Boolean {
        if (kotlin.math.abs(first.length - second.length) > 1) return false
        val mismatch = first.indices.firstOrNull { it >= second.length || first[it] != second[it] }
            ?: return second.length - first.length <= 1
        return when {
            first.length < second.length -> first.substring(mismatch) == second.substring(mismatch + 1)
            first.length > second.length -> first.substring(mismatch + 1) == second.substring(mismatch)
            first.substring(mismatch + 1) == second.substring(mismatch + 1) -> true
            mismatch + 1 < first.length -> first[mismatch] == second[mismatch + 1] &&
                first[mismatch + 1] == second[mismatch] &&
                first.substring(mismatch + 2) == second.substring(mismatch + 2)
            else -> false
        }
    }

    /** Read only recognized share URLs; extraction always uses our canonical HTTPS watch URL. */
    fun videoId(query: String): String? = runCatching {
        val uri = URI(query)
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("https", "http") ||
            uri.userInfo != null || uri.port !in setOf(-1, 80, 443)
        ) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val id = when (host) {
            "youtu.be", "www.youtu.be" -> uri.path.removePrefix("/")
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" -> {
                if (uri.path == "/watch") {
                    uri.rawQuery?.split('&')?.singleOrNull { it.startsWith("v=") }?.removePrefix("v=")
                } else {
                    val segments = uri.path.split('/')
                    segments.takeIf { it.size == 3 && it[1] in setOf("shorts", "live", "embed") }
                        ?.get(2)
                }
            }
            else -> null
        }
        id?.takeIf(StreamingUrls::isVideoId)
    }.getOrNull()

    private fun words(text: String): List<String> = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(combiningMarks, "").lowercase(Locale.ROOT).replace(punctuation, " ")
        .trim().split(' ').filter { it.isNotEmpty() }
}
