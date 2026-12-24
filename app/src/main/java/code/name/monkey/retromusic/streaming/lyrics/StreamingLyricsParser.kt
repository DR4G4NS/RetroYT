package code.name.monkey.retromusic.streaming.lyrics

import code.name.monkey.retromusic.streaming.StreamingTrack
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

internal object StreamingLyricsMetadata {
    private val whitespace = Regex("[\\s\\p{Z}]+")
    private val marks = Regex("\\p{M}+")
    private val punctuation = Regex("[^\\p{L}\\p{N}]")
    private val annotations = Regex("[\\[(]([^\\]\\)]+)[\\]\\)]")
    private val artistSuffix = Regex("(?i)\\s*(?:[-–—]\\s*Topic|VEVO|\\s+official(?:\\s+(?:channel|music))?)\\s*$")
    private val feature = Regex("(?i)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+(.+)$")
    private val featureAnnotation = Regex("(?i)^[\\s]*(?:feat\\.?|ft\\.?|featuring)\\s+(.+)$")
    private val noiseWords = setOf("official", "oficial", "music", "video", "audio", "lyric", "lyrics",
        "letra", "letras", "visualizer", "visualiser", "hd", "hq", "4k", "8k", "1080p", "720p")
    private val lyricLanguage = Regex("(?i)^(?:lyrics?|letras?)(?:\\s*[/|&]\\s*(?:lyrics?|letras?))*" +
        "(?:\\s+(?:en\\s+)?(?:espa[nñ]ol|english|espanol|subtitulado))?$")
    private val titleSeparator = Regex("\\s+[-–—]\\s+")

    fun identities(track: StreamingTrack): List<LyricsIdentity> {
        val featuredArtists = features(track.title) + features(track.artist)
        val artist = cleanArtist(track.artist)
        val title = cleanTitle(track.title)
        val separator = titleSeparator.find(title)?.takeIf { it.range.first in 1..100 }
        val prefixedArtist = separator?.let { cleanArtist(title.substring(0, it.range.first)) }
        val prefixedTitle = separator?.let { title.substring(it.range.last + 1).trim() }
        val strippedTitle = if (prefixedArtist != null && fold(prefixedArtist) == fold(artist)) prefixedTitle!! else title
        val primary = LyricsIdentity(strippedTitle, artist, track.durationMs.coerceAtLeast(0), featuredArtists)
        val alternate = if (prefixedArtist != null && prefixedTitle != null) {
            LyricsIdentity(prefixedTitle, prefixedArtist, primary.durationMs, featuredArtists)
        } else null
        return listOfNotNull(primary, alternate).filter { it.title.isNotBlank() && it.artist.isNotBlank() }
            .distinctBy { fold(it.title) to fold(it.artist) }.take(2)
    }

    fun fold(value: String): String = Normalizer.normalize(clean(value), Normalizer.Form.NFD)
        .replace(marks, "").lowercase(Locale.ROOT).replace(punctuation, "")

    fun matches(identity: LyricsIdentity, record: LrcLibRecord): Boolean {
        val recordFeatures = features(record.title) + features(record.artist)
        return fold(cleanTitle(identity.title)) == fold(cleanTitle(record.title)) &&
            fold(cleanArtist(identity.artist)) == fold(cleanArtist(record.artist)) &&
            (identity.featuredArtists.isEmpty() || recordFeatures.isEmpty() || identity.featuredArtists == recordFeatures)
    }

    private fun clean(value: String): String = value.replace(whitespace, " ").trim().take(200)

    private fun cleanArtist(value: String): String = clean(value).replace(artistSuffix, "")
        .replace(feature, "").trim()

    private fun isNoise(value: String): Boolean {
        val text = clean(value)
        return lyricLanguage.matches(text) || text.lowercase(Locale.ROOT)
            .split(Regex("[\\s/|&]+"))
            .let { words -> words.isNotEmpty() && words.all { it in noiseWords } }
    }

    private fun features(value: String): Set<String> {
        val guests = annotations.findAll(value).mapNotNull { featureAnnotation.find(it.groupValues[1])?.groupValues?.get(1) }
            .toMutableList()
        val withoutAnnotations = value.replace(annotations, "")
        feature.find(withoutAnnotations)?.groupValues?.get(1)?.let { guest ->
            // In "Artist feat. Guest - Song" the credit belongs to the artist prefix.
            guests += titleSeparator.find(guest)?.let { guest.substring(0, it.range.first) } ?: guest
        }
        return guests.flatMap { it.split(Regex("\\s*(?:,|&|\\band\\b|\\by\\b)\\s*", RegexOption.IGNORE_CASE)) }
            .map(::fold).filter { it.isNotEmpty() }.toSet()
    }

    private fun cleanTitle(value: String): String {
        var title = clean(value).replace(annotations) { match ->
            if (isNoise(match.groupValues[1]) || featureAnnotation.matches(match.groupValues[1])) "" else match.value
        }.replace(feature) { match ->
            if (titleSeparator.containsMatchIn(match.groupValues[1])) match.value else ""
        }.replace(whitespace, " ").trim()
        // Only strip a suffix composed entirely of presentation labels. Version names remain.
        var lastSeparator = Regex("\\s+[|–—-]\\s+").findAll(title).lastOrNull()
        while (lastSeparator != null && isNoise(title.substring(lastSeparator.range.last + 1))) {
            title = title.substring(0, lastSeparator.range.first).trim()
            lastSeparator = Regex("\\s+[|–—-]\\s+").findAll(title).lastOrNull()
        }
        return title
    }
}

internal object StreamingLrcParser {
    private val timestamp = Regex("\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?]")
    private val offset = Regex("(?im)^\\s*\\[offset:([+-]?\\d{1,7})]\\s*$")
    private val wordTimestamp = Regex("<(?:\\d{1,3}):\\d{2}(?:\\.\\d{1,3})?>")

    fun parse(text: String, durationMs: Long): List<StreamingLyricLine> {
        if (text.length > 100_000) return emptyList()
        val adjustment = offset.findAll(text).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val limit = if (durationMs > 0) durationMs.coerceAtMost(3_600_000L) + 2_000L else 3_600_000L
        val rows = ArrayList<StreamingLyricLine>()
        for (rawLine in text.lineSequence().take(1_500)) {
            val line = rawLine.trimStart()
            var end = 0
            val tags = timestamp.findAll(line).takeWhile { tag ->
                if (line.substring(end, tag.range.first).isBlank()) {
                    end = tag.range.last + 1
                    true
                } else false
            }.toList()
            if (tags.isEmpty()) continue
            val content = line.substring(end).replace(wordTimestamp, "").trim()
            if (content.length > 1_000) continue
            for (tag in tags) {
                val minutes = tag.groupValues[1].toLong()
                val seconds = tag.groupValues[2].toLong()
                if (seconds >= 60) continue
                val fraction = tag.groupValues[3].padEnd(3, '0').ifEmpty { "000" }.toLong()
                val time = minutes * 60_000 + seconds * 1_000 + fraction + adjustment
                if (time !in 0..limit) continue
                rows += StreamingLyricLine(time, content)
                if (rows.size > 1_500) return emptyList()
            }
        }
        if (rows.count { it.text.isNotBlank() } < 2) return emptyList()
        val lines = rows.groupBy { it.timeMs }.toSortedMap().map { (time, entries) ->
            StreamingLyricLine(time, entries.map { it.text }.distinct().joinToString("\n"))
        }
        return lines.takeIf { it.size >= 2 }.orEmpty()
    }
}

internal object StreamingLyricsMatcher {
    fun select(identity: LyricsIdentity, records: List<LrcLibRecord>): StreamingLyricsResult? = records
        .filter { StreamingLyricsMetadata.matches(identity, it) }
        .sortedBy { if (identity.durationMs > 0 && it.durationSeconds > 0) abs(it.durationSeconds * 1_000 - identity.durationMs) else 0.0 }
        .mapNotNull { result(identity, it) }
        .minByOrNull { when (it.kind) {
            StreamingLyricsKind.SYNCED -> 0
            StreamingLyricsKind.PLAIN -> 1
            StreamingLyricsKind.INSTRUMENTAL -> 2
            StreamingLyricsKind.UNAVAILABLE -> 3
        } }

    private fun result(identity: LyricsIdentity, record: LrcLibRecord): StreamingLyricsResult? {
        val durationKnown = identity.durationMs > 0 && record.durationSeconds.isFinite() && record.durationSeconds > 0
        val difference = if (durationKnown) abs(record.durationSeconds * 1_000 - identity.durationMs) else 0.0
        // Official music videos can have a longer intro/outro than the album recording.
        // They may share plain lyrics, but never inherit its synchronized timeline.
        val plainTolerance = maxOf(30_000.0, (identity.durationMs * 0.25).coerceAtMost(120_000.0))
        if (difference > plainTolerance) return null
        if (record.instrumental) return StreamingLyricsResult(StreamingLyricsKind.INSTRUMENTAL, providerId = record.id)
        val plain = record.plainLyrics?.trim()?.takeIf { it.length <= 100_000 }.orEmpty()
        val lrc = record.syncedLyrics.orEmpty()
        // Video intros/outros or an unknown duration cannot be assumed to share the album timeline.
        val lines = if (durationKnown && difference <= 2_000) StreamingLrcParser.parse(lrc, identity.durationMs) else emptyList()
        if (lines.isNotEmpty()) return StreamingLyricsResult(StreamingLyricsKind.SYNCED, lines, plain, record.id)
        val text = plain.ifBlank {
            StreamingLrcParser.parse(lrc, if (record.durationSeconds > 0) (record.durationSeconds * 1_000).toLong() else 0)
                .map { it.text }.filter { it.isNotBlank() }.joinToString("\n")
        }
        return text.takeIf { it.isNotBlank() }?.let {
            StreamingLyricsResult(StreamingLyricsKind.PLAIN, plainText = it, providerId = record.id)
        }
    }
}
