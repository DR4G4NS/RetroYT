package code.name.monkey.retromusic.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_23_24 = object : Migration(23, 24) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("DROP TABLE LyricsEntity")
        database.execSQL("DROP TABLE BlackListStoreEntity")
    }
}

val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("""CREATE TABLE IF NOT EXISTS ListeningDay (
            player TEXT NOT NULL, day TEXT NOT NULL, track TEXT NOT NULL, title TEXT NOT NULL,
            artist TEXT NOT NULL, lastPlayed INTEGER NOT NULL, plays INTEGER NOT NULL,
            partial INTEGER NOT NULL, PRIMARY KEY(player, day, track))""")
        // History kept the most recent event per song. Lifetime play counts cannot be dated.
        database.execSQL("""INSERT OR IGNORE INTO ListeningDay
            SELECT 'local', date(time_played / 1000, 'unixepoch', 'localtime'), CAST(id AS TEXT),
                title, artist_name, time_played, 1, 1 FROM HistoryEntity
            WHERE id >= 0 AND date(time_played / 1000, 'unixepoch', 'localtime')
                BETWEEN date('now', 'localtime', 'start of year') AND date('now', 'localtime')""")
    }
}
