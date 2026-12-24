package code.name.monkey.retromusic.wrapped

import code.name.monkey.retromusic.db.ListeningDao
import code.name.monkey.retromusic.db.ListeningDay
import code.name.monkey.retromusic.model.Song

/** Owned by one MusicService. A pause/resume is still the same play, a repeat is a new one. */
internal class LocalListeningRecorder(private val dao: ListeningDao) {
    private var recorded: Long? = null

    @Synchronized
    fun newSelection() { recorded = null }

    @Synchronized
    fun started(song: Song, pausedHistory: Boolean): Boolean {
        if (song.id < 0 || recorded == song.id) return false
        recorded = song.id
        return !pausedHistory
    }

    fun record(song: Song, time: Long) {
        dao.record(ListeningDay(PlayerHistory.LOCAL.key, listeningDate(time).toString(),
            song.id.toString(), song.title, song.artistName, time))
    }
}
