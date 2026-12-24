package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.streaming.StreamingFavoriteAccount
import code.name.monkey.retromusic.streaming.StreamingFavoriteSyncFailure
import code.name.monkey.retromusic.streaming.StreamingFavoriteSyncScheduler
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingLibraryStorage
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID

class StreamingLocalFavoriteBridgeTest {
    @Test fun explicitLocalLikeKeepsAnAlreadyLikedStreamingTrackLikedAndQueuesALike() = runBlocking {
        val account = Account()
        val scheduler = Scheduler()
        val library = StreamingLibraryRepository(Storage(), favoriteAccount = account, favoriteSyncScheduler = scheduler)
        library.setFavorite(track, true, syncImmediately = false)
        val bridge = StreamingLocalFavoriteBridge({ listOf(record()) }, { true }, library)

        bridge.setFavorite(bridge.trackForSong(song)!!, true)

        assertTrue(library.state.value.isFavorite(track.id))
        val change = library.state.value.pendingFavoriteChanges.single()
        assertTrue(change.favorite)
        assertEquals(account.selectedAccountKey, change.accountKey)
        assertEquals(0, account.requests.size)
        assertEquals(listOf(account.selectedAccountKey, account.selectedAccountKey), scheduler.scheduled)
        library.syncFavorites()
        assertEquals(listOf(track.id to true), account.requests)
        assertTrue(library.state.value.pendingFavoriteChanges.isEmpty())
    }

    @Test fun explicitLocalUnlikeStillQueuesUnlikeWhenStreamingHeartWasAlreadyEmpty() = runBlocking {
        val account = Account()
        val library = StreamingLibraryRepository(Storage(), favoriteAccount = account)
        val bridge = StreamingLocalFavoriteBridge({ listOf(record()) }, { true }, library)

        bridge.setFavorite(bridge.trackForSong(song)!!, false)

        assertFalse(library.state.value.isFavorite(track.id))
        assertFalse(library.state.value.pendingFavoriteChanges.single().favorite)
        assertTrue(account.requests.isEmpty())
        library.syncFavorites()
        assertEquals(listOf(track.id to false), account.requests)
    }

    @Test fun missingOwnedRecordNeverGuessesFromSongTitleAndLoadsTheManifestOnce() = runBlocking {
        var reads = 0
        var identityChecks = 0
        val bridge = StreamingLocalFavoriteBridge(
            { reads++; listOf(record(uri = "content://media/external/audio/media/99")) },
            { identityChecks++; true }, StreamingLibraryRepository(Storage()))

        assertNull(bridge.trackForSong(song))
        assertEquals(1, reads)
        assertEquals(0, identityChecks)
    }

    @Test fun duplicateRenditionsOfTheSameSourceMapOnceButConflictingSourcesAreRejected() {
        val first = record()
        val second = first.copy(workId = UUID.randomUUID(), choice = audioChoice.copy(id = "mp3-320"))
        assertEquals(track, downloadedAudioTrack(song.id, listOf(first, second)))
        assertNull(downloadedAudioTrack(song.id, listOf(first, second.copy(track = track.copy(id = "abcdefghijk")))))
    }

    @Test fun onlyExactPublishedAudioUrisCanMatchTheLocalMediaStoreId() {
        listOf("external", "external_primary").forEach { volume ->
            assertEquals(track, downloadedAudioTrack(song.id, listOf(record(uri = "content://media/$volume/audio/media/42"))))
        }
        listOf("content://media/external/video/media/42", "content://downloads/external/audio/media/42",
            "content://media/external/audio/media/142", "content://media/external/audio/media/42?source=yt",
            "content://media/external/audio/media/42#yt", "content://media/external/audio/media/%34%32",
            "file:///storage/emulated/0/Music/42.mp3").forEach { uri ->
            assertNull(uri, downloadedAudioTrack(song.id, listOf(record(uri = uri))))
        }
        assertNull(downloadedAudioTrack(song.id, listOf(record().copy(finished = false))))
        assertNull(downloadedAudioTrack(song.id, listOf(record().copy(cancelled = true))))
        assertNull(downloadedAudioTrack(song.id, listOf(record().copy(choice = audioChoice.copy(isVideo = true)))))
        assertNull(downloadedAudioTrack(song.id, listOf(record().copy(track = track.copy(id = "invalid")))))
    }

    @Test fun reusedMediaStoreIdDoesNotInheritTheOldDownloadsYouTubeFavorite() = runBlocking {
        val bridge = StreamingLocalFavoriteBridge({ listOf(record()) }, { it.data == "old/download/path.mp3" },
            StreamingLibraryRepository(Storage()))
        assertNull(bridge.trackForSong(song))
    }

    @Test fun signedOutDownloadedFavoriteStaysLocalWithoutCreatingAnAccountIntent() = runBlocking {
        val library = StreamingLibraryRepository(Storage())
        val bridge = StreamingLocalFavoriteBridge({ listOf(record()) }, { true }, library)
        bridge.setFavorite(bridge.trackForSong(song)!!, true)
        assertTrue(library.state.value.isFavorite(track.id))
        assertTrue(library.state.value.pendingFavoriteChanges.isEmpty())
    }

    @Test fun manifestReadFailureFallsBackToOrdinaryLocalFavoriteButCancellationIsPreserved() = runBlocking {
        val library = StreamingLibraryRepository(Storage())
        val unavailable = StreamingLocalFavoriteBridge({ throw IOException("unavailable") }, { true }, library)
        assertNull(unavailable.trackForSong(song))
        val cancelled = StreamingLocalFavoriteBridge({ throw CancellationException("cancelled") }, { true }, library)
        try {
            cancelled.trackForSong(song)
            fail("Cancellation must not become a missing record")
        } catch (_: CancellationException) { }
        assertTrue(library.state.value.favorites.isEmpty())
    }

    @Test fun mappingWorkIsBoundedToFiveHundredCompletedDownloads() {
        val old = List(500) { record(uri = "content://media/external/audio/media/99") }
        assertNull(downloadedAudioTrack(song.id, old + record()))
        assertEquals(track, downloadedAudioTrack(song.id, listOf(record().copy(finished = false)) + listOf(record())))
    }

    private class Storage : StreamingLibraryStorage {
        private var value: String? = null
        override fun read() = value
        override fun write(encoded: String) { value = encoded }
    }

    private class Account : StreamingFavoriteAccount {
        override val selectedAccountKey = "a".repeat(64)
        val requests = mutableListOf<Pair<String, Boolean>>()
        override suspend fun setYouTubeFavorite(videoId: String, favorite: Boolean,
            expectedAccountKey: String): StreamingFavoriteSyncFailure? {
            assertEquals(selectedAccountKey, expectedAccountKey)
            requests += videoId to favorite
            return null
        }
    }

    private class Scheduler : StreamingFavoriteSyncScheduler {
        val scheduled = mutableListOf<String>()
        override fun schedule(accountKey: String) { scheduled += accountKey }
        override fun cancel(accountKey: String) = Unit
    }

    private fun record(uri: String = "content://media/external/audio/media/42") =
        StreamingDownloadRecord(UUID.randomUUID(), track, audioChoice, 1, false, uri = uri, finished = true)

    private val track = StreamingTrack("dQw4w9WgXcQ", "Downloaded song", "Artist", 180_000, null)
    private val audioChoice = StreamingDownloadChoice("audio-140", "140", "audio/mp4", "m4a", 128)
    private val song = Song(42, track.title, 0, 2026, track.durationMs, "/Music/downloaded.m4a", 1, 1,
        "Album", 1, track.artist, null, null)
}
