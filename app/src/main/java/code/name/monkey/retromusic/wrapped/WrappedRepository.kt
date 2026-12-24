package code.name.monkey.retromusic.wrapped

import code.name.monkey.retromusic.db.ListeningDao
import code.name.monkey.retromusic.db.ListeningDay
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.repository.SongRepository
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.util.Locale

internal enum class PlayerHistory(val key: String) { LOCAL("local"), RETRO_YT("yt") }

internal fun isWrappedSeason(date: LocalDate = LocalDate.now()) = date.month == Month.DECEMBER

internal fun listeningDate(time: Long): LocalDate =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

internal fun StreamingTrack.listenedAt(time: Long, partial: Boolean = false) =
    ListeningDay(PlayerHistory.RETRO_YT.key, listeningDate(time).toString(), id, title, artist, time, partial = partial)

internal data class RankedTrack(val id: String, val title: String, val artist: String, val plays: Int)
internal data class RankedArtist(val name: String, val plays: Int, val lead: RankedTrack)
internal data class Wrapped(
    val year: Int,
    val plays: Int,
    val tracks: Int,
    val artists: Int,
    val days: Int,
    val streak: Int,
    val months: List<Int>,
    val topTracks: List<RankedTrack>,
    val topArtists: List<RankedArtist>,
    val partial: Boolean,
    val covers: Map<String, Song> = emptyMap()
) {
    val peakMonth get() = months.indexOf(months.max()) + 1
}

/** Input comes from a single player's range query, most recent first (tie breaker for rankings). */
internal fun summarize(year: Int, rows: List<ListeningDay>): Wrapped? {
    if (rows.isEmpty()) return null
    val months = MutableList(12) { 0 }
    val days = sortedSetOf<LocalDate>()
    val tracks = linkedMapOf<String, RankedTrack>()
    for (row in rows) {
        val date = LocalDate.parse(row.day)
        days.add(date)
        months[date.monthValue - 1] += row.plays
        val track = tracks[row.track]
        tracks[row.track] = track?.copy(plays = track.plays + row.plays)
            ?: RankedTrack(row.track, row.title, row.artist.trim(), row.plays)
    }
    val ranked = tracks.values.sortedByDescending { it.plays }
    val artists = ranked.filter { it.artist.isNotBlank() && it.artist != "<unknown>" }
        .groupBy { it.artist.lowercase(Locale.ROOT) }.values.map {
            RankedArtist(it.first().artist, it.sumOf(RankedTrack::plays), it.first())
        }.sortedByDescending { it.plays }
    var previous: LocalDate? = null
    var run = 0
    var streak = 0
    for (day in days) {
        run = if (previous?.plusDays(1) == day) run + 1 else 1
        streak = maxOf(streak, run)
        previous = day
    }
    return Wrapped(year, months.sum(), ranked.size, artists.size, days.size, streak, months,
        ranked.take(5), artists.take(3), rows.any { it.partial })
}

internal class WrappedRepository(
    private val dao: ListeningDao,
    private val library: StreamingLibraryRepository,
    private val songs: SongRepository
) {
    suspend fun load(player: PlayerHistory, today: LocalDate): Wrapped? = withContext(Dispatchers.IO) {
        if (player == PlayerHistory.RETRO_YT) library.load()
        val rows = dao.days(player.key, today.withDayOfYear(1).toString(), today.toString())
        val result = summarize(today.year, rows) ?: return@withContext null
        if (player == PlayerHistory.RETRO_YT) return@withContext result
        val ids = (result.topTracks + result.topArtists.map { it.lead }).map { it.id }.distinct()
        result.copy(covers = ids.mapNotNull { key ->
            val id = key.toLongOrNull() ?: return@mapNotNull null
            try {
                songs.song(id).takeIf { it.id == id }?.let { key to it }
            } catch (_: SecurityException) { null }
        }.toMap())
    }
}
