package code.name.monkey.retromusic.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/** One counter per recording and local calendar day. No file paths, accounts or media URLs. */
@Entity(primaryKeys = ["player", "day", "track"])
data class ListeningDay(
    val player: String,
    val day: String,
    val track: String,
    val title: String,
    val artist: String,
    val lastPlayed: Long,
    val plays: Int = 1,
    val partial: Boolean = false
)

@Dao
abstract class ListeningDao {
    @Query("SELECT * FROM ListeningDay WHERE player = :player AND day BETWEEN :from AND :until ORDER BY lastPlayed DESC")
    abstract fun days(player: String, from: String, until: String): List<ListeningDay>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract fun insert(day: ListeningDay): Long

    @Query("""UPDATE ListeningDay SET plays = plays + 1, lastPlayed = :time, title = :title, artist = :artist
        WHERE player = :player AND day = :date AND track = :track""")
    abstract fun increment(player: String, date: String, track: String, time: Long, title: String, artist: String)

    @Transaction
    open fun record(day: ListeningDay) {
        if (insert(day) == -1L) {
            increment(day.player, day.day, day.track, day.lastPlayed, day.title, day.artist)
        }
        prune(day.player, day.day.take(4) + "-01-01")
    }

    @Query("DELETE FROM ListeningDay WHERE player = :player AND day < :from")
    abstract fun prune(player: String, from: String)

    @Query("SELECT EXISTS(SELECT 1 FROM ListeningDay WHERE player = :player)")
    abstract fun hasHistory(player: String): Boolean

    @Transaction
    open fun seed(days: List<ListeningDay>) {
        if (days.isNotEmpty() && !hasHistory(days.first().player)) days.forEach { insert(it) }
    }

    @Query("DELETE FROM ListeningDay WHERE player = :player")
    abstract fun clear(player: String)
}
