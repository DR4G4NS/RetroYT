package code.name.monkey.retromusic.wrapped

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import code.name.monkey.retromusic.db.ListeningDay
import code.name.monkey.retromusic.db.MIGRATION_24_25
import code.name.monkey.retromusic.db.RetroDatabase
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WrappedDatabaseTest {
    @Test fun migrationPreservesDatedSongsWithoutInventingLifetimePlays() {
        val context = RuntimeEnvironment.getApplication()
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(24) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE HistoryEntity(id INTEGER PRIMARY KEY, artist_name TEXT, title TEXT, time_played INTEGER)")
                    db.execSQL("INSERT INTO HistoryEntity VALUES (7, 'Artist', 'Song', strftime('%s','now')*1000), (8,'Old','Old',1)")
                }
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        helper.use {
            val db = it.writableDatabase
            MIGRATION_24_25.migrate(db)
            db.query("SELECT * FROM HistoryEntity").use { cursor -> assertEquals(2, cursor.count) }
            db.query("SELECT track,plays,partial FROM ListeningDay").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("7", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
                assertEquals(1, cursor.getInt(2))
            }
        }
    }

    @Test fun independentHistorySeedingIncrementAndClearing() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, RetroDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.listeningDao()
            val date = LocalDate.now().toString()
            val day = ListeningDay("local", date, "1", "Song", "Artist", 1L)
            val song = Song(1, "Song", 1, 1999, 1000L, "", 0, 0, "", 1, "Artist", null, null)
            val recorder = LocalListeningRecorder(dao)
            assertTrue(recorder.started(song, false))
            assertFalse(recorder.started(song, false))
            recorder.newSelection()
            assertFalse(recorder.started(song, true))
            recorder.newSelection()
            assertTrue(recorder.started(song, false))
            dao.record(day)
            dao.record(day)
            val file = File(context.cacheDir, "history-fixture.json")
            val track = StreamingTrack("abcdefghijk", "Track", "Artist", 1000, null)
            StreamingLibraryRepository(file).recordPlayback(track)
            val library = StreamingLibraryRepository(file, listeningDao = dao)
            library.recordPlayback(track)
            StreamingLibraryRepository(file, listeningDao = dao).load()
            assertEquals(2, dao.days("yt", date, date).single().plays)
            assertTrue(dao.days("yt", date, date).single().partial)
            assertEquals(2, dao.days("local", date, date).single().plays)
            db.historyDao().clearHistory()
            assertFalse(dao.hasHistory("local"))
            assertTrue(dao.hasHistory("yt"))
            library.clearHistory()
            assertFalse(dao.hasHistory("yt"))
        } finally { db.close() }
    }
}
