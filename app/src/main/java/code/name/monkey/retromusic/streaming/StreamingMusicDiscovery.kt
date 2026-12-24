package code.name.monkey.retromusic.streaming

import java.text.Normalizer
import java.util.Locale

/** Radio-only relevance rules. An explicit album/playlist/search never loses a chosen occurrence. */
internal object StreamingMusicDiscovery {
    private val marks = Regex("\\p{M}+")
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val bracket = Regex("\\([^)]*\\)|\\[[^]]*]")
    private val decorations = Regex("\\b(?:official|oficial|lyrics?|letra|video|audio|visuali[sz]er|" +
        "remaster(?:ed)?|hd|hq|4k|1080p|720p|cover|version|remix|live|metal|acoustic|instrumental|" +
        "karaoke|piano|guitar|slowed|sped)\\b")
    private val nonMusic = Regex("\\b(?:gameplay|walkthrough|playthrough|podcast episode|" +
        "guitar tutorial|piano tutorial|tutorial (?:de|for)|" +
        "reacts? to|reacting to|reaction to|reaction video|music reaction|reaccion a|news report|" +
        "interview with|entrevista con|funny moments|gaming montage|fortnite montage|" +
        "minecraft gameplay|roblox gameplay)\\b")
    private val channelSuffix = Regex("(?i)(?:\\s*-\\s*topic|\\s+(?:official|oficial)|vevo)$")
    private val artistTitleSeparator = Regex("\\s+[–—-]\\s+")
    private val familySuffix = Regex("\\b(?:official (?:music )?(?:video|audio)|" +
        "(?:music )?video oficial|audio oficial|lyrics?|lyric video|letra|visuali[sz]er|" +
        "metal cover(?: by .*|.*)?|cover by .*|remaster(?:ed)?|hd|hq|4k)\\b")
    private val whitespace = Regex("\\s+")
    private val genericTitles = setOf("intro", "interlude", "overture", "untitled", "home", "hello",
        "stay", "love", "forever", "alone", "goodbye", "you", "one")

    fun isClearlyNonMusic(track: StreamingTrack): Boolean = nonMusic.containsMatchIn(normalize(track.title))

    fun artistIdentity(track: StreamingTrack): String = normalize(track.artist.replace(channelSuffix, ""))
        .replace(" ", "")

    fun recordingFamily(track: StreamingTrack): String {
        var title = track.title.trim().replace(bracket) { match ->
            if (decorations.containsMatchIn(normalize(match.value))) " " else match.value
        }
        // Music uploads often repeat the artist in the title; covers can be on another channel.
        val parts = title.split(artistTitleSeparator, limit = 2)
        if (parts.size == 2 && parts.first().length in 2..80) title =
            if (decorations.containsMatchIn(normalize(parts.last()))) parts.first() else parts.last()
        title = normalize(title).replace(familySuffix, " ").trim().replace(whitespace, " ")
        // Generic titles (Intro, Home, etc.) should not collapse recordings from different artists.
        return if (title.length < 4 || title in genericTitles)
            "${artistIdentity(track)}:$title" else title
    }

    fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(marks, "").lowercase(Locale.ROOT).replace(punctuation, " ").trim()
}
