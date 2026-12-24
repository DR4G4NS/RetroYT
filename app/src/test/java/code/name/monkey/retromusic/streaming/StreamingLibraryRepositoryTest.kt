package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StreamingLibraryRepositoryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun cursorCheckpointBelongsToItsQueueAndPreservesDuplicateIndex() = runBlocking {
        val file = File(temporaryFolder.root, "cursor.json")
        val repo = StreamingLibraryRepository(file)
        val queue = StreamingPlaybackSnapshot(listOf(track(1), track(1), track(2)))
        repo.savePlayback(queue)
        val structure = File(file.path + ".playback")
        val original = structure.readBytes()
        repo.savePlayback(queue.copy(index = 1, positionMs = 124))
        assertArrayEquals(original, structure.readBytes())
        val restored = StreamingLibraryRepository(file).load().playback
        assertEquals(1, restored.index)
        assertEquals(124L, restored.positionMs)
        repo.savePlayback(StreamingPlaybackSnapshot(listOf(track(3))))
        assertEquals(0L, StreamingLibraryRepository(file).load().playback.positionMs)
        repo.savePlayback(queue)
        assertEquals(queue, StreamingLibraryRepository(file).load().playback)
    }

    @Test fun corruptFileIsQuarantinedAndPreviousCommittedLibraryIsRecovered() = runBlocking {
        val file = File(temporaryFolder.root, "recover.json")
        val repository = StreamingLibraryRepository(file)
        repository.setFavorite(track(1), true)
        repository.setFavorite(track(2), true)
        file.writeText("{broken bytes")
        val reopened = StreamingLibraryRepository(file)
        assertTrue(reopened.load().recoveredFromCorruption)
        assertEquals(listOf(track(1)), reopened.state.value.favorites)
        assertEquals("{broken bytes", temporaryFolder.root.listFiles()!!
            .single { it.name.startsWith("recover.json.corrupt-") }.readText())
        reopened.setFavorite(track(3), true)
        assertEquals(listOf(track(3), track(1)), StreamingLibraryRepository(file).load().favorites)
    }

    @Test fun damagedSidecarsDuringMigrationCannotEraseTheValidEmbeddedCopy() = runBlocking {
        val file = File(temporaryFolder.root, "migration.json")
        val playlist = StreamingPlaylist("saved", "Existing", listOf(track(1)), 1, 1)
        val playback = StreamingPlaybackSnapshot(listOf(track(2)), positionMs = 123L)
        file.writeText(StreamingLibraryCodec.encode(StreamingLibrarySnapshot(
            favorites = listOf(track(3)), playlists = listOf(playlist), playback = playback)))
        File(file.path + ".playlists").writeText("broken collections")
        File(file.path + ".playback").writeText("broken playback")
        val loaded = StreamingLibraryRepository(file).load()
        assertTrue(loaded.recoveredFromCorruption)
        assertEquals(listOf(playlist), loaded.playlists)
        assertEquals(playback, loaded.playback)
        val reopened = StreamingLibraryRepository(file).load()
        assertEquals(loaded.playlists, reopened.playlists)
        assertEquals(loaded.playback, reopened.playback)
        assertEquals(listOf(track(3)), reopened.favorites)
        assertEquals(2, temporaryFolder.root.listFiles()!!.count { ".corrupt-" in it.name })
    }

    @Test fun tenThousandPlaylistTracksAreNotRewrittenByHeartsHistoryOrPlayback() = runBlocking {
        val file = File(temporaryFolder.root, "large.json")
        val repository = StreamingLibraryRepository(file)
        repeat(10) { group -> repository.createPlaylist("Playlist $group", (0 until 1_000).map {
            track(group * 1_000 + it)
        }) }
        val playlists = File(file.path + ".playlists")
        val originalBytes = playlists.readBytes()
        assertTrue(playlists.setLastModified(1_000L))
        repeat(10) { index ->
            repository.setFavorite(track(index), true)
            repository.recordPlayback(track(index))
            repository.rememberSearch("query $index")
            repository.savePlayback(StreamingPlaybackSnapshot(listOf(track(index))))
        }
        assertArrayEquals(originalBytes, playlists.readBytes())
        assertEquals(1_000L, playlists.lastModified())
        assertTrue(file.length() < 20_000)
        assertEquals(10_000, StreamingLibraryRepository(file).load().playlists.sumOf { it.trackCount })
    }

    @Test fun fullDiskDuringPlaylistMigrationKeepsEmbeddedCopyAndDoesNotPublishPartialState() = runBlocking {
        val playlist = StreamingPlaylist("saved", "Existing", listOf(track(1)), 1, 1)
        val metadata = MemoryStorage(StreamingLibraryCodec.encode(StreamingLibrarySnapshot(playlists = listOf(playlist))))
        val original = metadata.encoded
        val collections = MemoryStorage().apply { failWrites = true }
        val repository = StreamingLibraryRepository(metadata, playlistsStorage = collections)
        expectFailure<IOException> { repository.setFavorite(track(2), true) }
        assertFalse(repository.state.value.isLoaded)
        assertEquals(original, metadata.encoded)
        collections.failWrites = false
        assertEquals(listOf(playlist), repository.load().playlists)
        assertEquals(listOf(playlist), StreamingLibraryRepository(metadata, playlistsStorage = collections).load().playlists)
    }

    @Test fun favoritesPersistOnceAndToggleRemovesThem() = runBlocking {
        val storage = MemoryStorage()
        val repository = StreamingLibraryRepository(storage)
        assertFalse(repository.state.value.isLoaded)
        repository.setFavorite(track(1), true)
        repository.setFavorite(track(1).copy(title = "Updated title"), true)
        assertEquals(1, repository.state.value.favorites.size)
        val reopened = StreamingLibraryRepository(storage)
        assertEquals("Updated title", reopened.load().favorites.single().title)
        assertFalse(reopened.toggleFavorite(track(1)))
        assertTrue(reopened.state.value.favorites.isEmpty())
        assertTrue(reopened.toggleFavorite(track(1)))
    }

    @Test fun playlistCrudIsPersistentAndDoesNotDuplicateTracks() = runBlocking {
        val storage = MemoryStorage()
        var time = 5L
        val repository = StreamingLibraryRepository(storage, now = { time })
        val playlist = repository.createPlaylist("  Evening   music  ")
        assertEquals("Evening music", playlist.name)
        time = 10L
        repository.addToPlaylist(playlist.id, track(1))
        repository.addToPlaylist(playlist.id, track(2))
        repository.addToPlaylist(playlist.id, track(1).copy(title = "New metadata"))
        repository.renamePlaylist(playlist.id, "Evening favorites")
        val restored = StreamingLibraryRepository(storage).load().playlists.single()
        assertEquals(listOf(track(1).id, track(2).id), restored.tracks.map { it.id })
        assertEquals("New metadata", restored.tracks[0].title)
        assertEquals("Evening favorites", restored.name)
        assertEquals(5L, restored.createdAtMs)
        assertEquals(10L, restored.updatedAtMs)
        repository.removeFromPlaylist(playlist.id, track(1).id)
        assertEquals(listOf(track(2)), repository.state.value.playlists.single().tracks)
        repository.deletePlaylist(playlist.id)
        assertTrue(StreamingLibraryRepository(storage).load().playlists.isEmpty())
    }

    @Test fun invalidOrDuplicatePlaylistNamesAndMissingPlaylistsAreRejectedWithoutWriting() = runBlocking {
        val storage = MemoryStorage()
        val repository = StreamingLibraryRepository(storage)
        val first = repository.createPlaylist("Focus")
        val second = repository.createPlaylist("Walking")
        val writes = storage.writes
        expectFailure<IllegalArgumentException> { repository.createPlaylist("   ") }
        expectFailure<IllegalArgumentException> { repository.createPlaylist(" FOCUS ") }
        expectFailure<IllegalArgumentException> { repository.renamePlaylist(second.id, "focus") }
        expectFailure<IllegalArgumentException> { repository.addToPlaylist("missing", track(1)) }
        assertEquals(writes, storage.writes)
        repository.renamePlaylist(first.id, "FOCUS")
        assertEquals("FOCUS", repository.state.value.playlists.first().name)
    }

    @Test fun savingAnEntireQueueCreatesOneDeduplicatedPlaylistOrNothing() = runBlocking {
        val storage = MemoryStorage()
        val repository = StreamingLibraryRepository(storage)
        val saved = repository.createPlaylist("My queue", listOf(track(1), track(2), track(1)))
        assertEquals(listOf(track(1), track(2)), saved.tracks)
        assertEquals(1, storage.writes)
        expectFailure<IllegalArgumentException> {
            repository.createPlaylist("Broken queue", listOf(track(3), track(4).copy(id = "bad")))
        }
        expectFailure<IllegalStateException> {
            repository.createPlaylist("Too many tracks", List(1_001) { track(it) })
        }
        assertEquals(listOf(saved), repository.state.value.playlists)
        assertEquals(1, storage.writes)
        assertEquals(listOf(saved), StreamingLibraryRepository(storage).load().playlists)
    }

    @Test fun historiesAreBoundedRecentFirstAndQueriesAreCaseInsensitive() = runBlocking {
        val repository = StreamingLibraryRepository(MemoryStorage(), now = { 123L })
        repeat(110) { repository.recordPlayback(track(it)) }
        assertEquals(100, repository.state.value.recentlyPlayed.size)
        assertEquals(track(109), repository.state.value.recentlyPlayed.first().track)
        repository.recordPlayback(track(40).copy(title = "Updated"))
        assertEquals(100, repository.state.value.recentlyPlayed.size)
        assertEquals("Updated", repository.state.value.recentlyPlayed.first().track.title)
        assertEquals(123L, repository.state.value.recentlyPlayed.first().lastPlayedAtMs)
        repeat(40) { repository.rememberSearch("Search $it") }
        repository.rememberSearch("  SEARCH   20  ")
        repository.rememberSearch("   ")
        assertEquals(30, repository.state.value.searchHistory.size)
        assertEquals("SEARCH 20", repository.state.value.searchHistory.first())
        assertEquals(1, repository.state.value.searchHistory.count { it.equals("search 20", true) })
        repository.removeSearch("search 20")
        assertEquals(29, repository.state.value.searchHistory.size)
        repository.clearSearchHistory()
        repository.clearHistory()
        assertTrue(repository.state.value.searchHistory.isEmpty())
        assertTrue(repository.state.value.recentlyPlayed.isEmpty())
    }

    @Test fun queueRestoresDuplicatesIndexPositionAndPlaybackModes() = runBlocking {
        val storage = MemoryStorage()
        val repository = StreamingLibraryRepository(storage)
        val snapshot = StreamingPlaybackSnapshot(
            tracks = listOf(track(1), track(2), track(1)), index = 2,
            positionMs = 4_000, repeatMode = 2, shuffleEnabled = true
        )
        repository.savePlayback(snapshot)
        assertEquals(snapshot, StreamingLibraryRepository(storage).load().playback)
        assertFalse(storage.encoded!!.contains("playWhenReady"))
    }

    @Test fun progressCheckpointsOnlyWriteTheSmallQueueSidecar() = runBlocking {
        val file = File(temporaryFolder.root, "library.json")
        val repository = StreamingLibraryRepository(file)
        repository.setFavorite(track(99), true)
        val committedLibrary = file.readText()
        assertTrue(file.setLastModified(1_000L))
        val playback = StreamingPlaybackSnapshot(listOf(track(1), track(2)), index = 1, positionMs = 1_234)
        repository.savePlayback(playback)
        repository.savePlayback(playback.copy(positionMs = 2_345))
        assertEquals(committedLibrary, file.readText())
        assertEquals(1_000L, file.lastModified())
        val sidecar = File(file.path + ".playback")
        assertFalse(sidecar.readText().contains(track(99).id))
        val reopened = StreamingLibraryRepository(file).load()
        assertEquals(listOf(track(99)), reopened.favorites)
        assertEquals(playback.copy(positionMs = 2_345), reopened.playback)
    }

    @Test fun embeddedQueueMigratesBeforeTheFirstMetadataMutationAndEmptyQueueStaysCleared() = runBlocking {
        val file = File(temporaryFolder.root, "library.json")
        val playback = StreamingPlaybackSnapshot(listOf(track(2)), positionMs = 123,
            repeatMode = 1, shuffleEnabled = true)
        file.writeText(StreamingLibraryCodec.encode(StreamingLibrarySnapshot(
            favorites = listOf(track(1)), playback = playback
        )))
        val repository = StreamingLibraryRepository(file)
        repository.createPlaylist("First metadata change")
        assertTrue(File(file.path + ".playback").isFile)
        assertEquals(StreamingPlaybackSnapshot(), StreamingLibraryCodec.decode(file.readText())!!.playback)
        assertEquals(playback, StreamingLibraryRepository(file).load().playback)
        repository.savePlayback(StreamingPlaybackSnapshot())
        assertEquals(StreamingPlaybackSnapshot(), StreamingLibraryRepository(file).load().playback)
        assertEquals(listOf(track(1)), StreamingLibraryRepository(file).load().favorites)
    }

    @Test fun invalidQueueEntriesPreserveSelectedTrackAndRejectImpossiblePositions() = runBlocking {
        val repository = StreamingLibraryRepository(MemoryStorage())
        val invalid = track(9).copy(id = "../invalid")
        repository.savePlayback(StreamingPlaybackSnapshot(
            tracks = listOf(invalid, track(1), track(2)), index = 2,
            positionMs = Long.MAX_VALUE, repeatMode = 99, shuffleEnabled = true
        ))
        val playback = repository.state.value.playback
        assertEquals(listOf(track(1), track(2)), playback.tracks)
        assertEquals(1, playback.index)
        assertEquals(track(2).durationMs, playback.positionMs)
        assertEquals(0, playback.repeatMode)
        repository.savePlayback(StreamingPlaybackSnapshot(
            tracks = listOf(track(1), invalid, track(2)), index = 1, positionMs = 1_234
        ))
        assertEquals(track(2), repository.state.value.playback.tracks[1])
        assertEquals(0L, repository.state.value.playback.positionMs)
        val maximum = StreamingLibraryLimits.QUEUE
        repository.savePlayback(StreamingPlaybackSnapshot(tracks = List(maximum + 50) { track(it) }, index = maximum + 49))
        assertEquals(maximum, repository.state.value.playback.tracks.size)
        assertEquals(maximum - 1, repository.state.value.playback.index)
    }

    @Test fun signedAudioAndUntrustedArtworkNeverEnterTheStoredLibrary() = runBlocking {
        val storage = MemoryStorage()
        val repository = StreamingLibraryRepository(storage)
        repository.setFavorite(track(1).copy(thumbnailUrl =
            "https://rr1.googlevideo.com/videoplayback?expire=9999999999&sig=secret"), true)
        repository.recordPlayback(track(2).copy(thumbnailUrl = "https://localhost/private"))
        val playlist = repository.createPlaylist("Safe artwork")
        repository.addToPlaylist(playlist.id, track(3).copy(thumbnailUrl =
            "https://i.ytimg.com/vi/00000000003/hqdefault.jpg?expire=12&signature=secret"))
        assertNull(repository.state.value.favorites.single().thumbnailUrl)
        assertNull(repository.state.value.recentlyPlayed.single().track.thumbnailUrl)
        assertNull(repository.state.value.playlists.single().tracks.single().thumbnailUrl)
        assertFalse(storage.encoded!!.contains("secret"))
        assertFalse(storage.encoded!!.contains("localhost"))
        assertFalse(storage.encoded!!.contains("googlevideo"))
        repository.setFavorite(track(4), true)
        assertEquals(track(4).thumbnailUrl, repository.state.value.favorites.first().thumbnailUrl)
    }

    @Test fun corruptedJsonRecoversToUsableEmptyLibraryAndNewerFormatsArePreserved() = runBlocking {
        val storage = MemoryStorage("{broken")
        val repository = StreamingLibraryRepository(storage)
        assertTrue(repository.load().recoveredFromCorruption)
        assertTrue(repository.state.value.isLoaded)
        repository.setFavorite(track(1), true)
        assertEquals(listOf(track(1)), StreamingLibraryRepository(storage).load().favorites)
        val newer = MemoryStorage("{\"version\":42,\"unknownNewFormat\":true}")
        expectFailure<IOException> { StreamingLibraryRepository(newer).setFavorite(track(1), true) }
        assertEquals(0, newer.writes)
        assertTrue(newer.encoded!!.contains("unknownNewFormat"))
    }

    @Test fun codecFiltersInvalidNullAndDuplicateRecordsWithoutReflectiveNulls() {
        val source = """{
            "version":1,
            "favorites":[null,{"id":"bad"},{"id":"00000000001","title":null,"durationMs":-1},
                {"id":"00000000001","title":"duplicate"}],
            "searchHistory":[null,12," test ","TEST"],
            "recentlyPlayed":[{"track":null},{"track":{"id":"00000000002"},"lastPlayedAtMs":-5}],
            "playback":{"tracks":[null,{"id":"00000000003"}],"index":1,"positionMs":-1}
        }"""
        val decoded = StreamingLibraryCodec.decode(source)!!
        assertEquals(1, decoded.favorites.size)
        assertEquals("00000000001", decoded.favorites.single().title)
        assertEquals(0L, decoded.favorites.single().durationMs)
        assertEquals(listOf("test"), decoded.searchHistory)
        assertEquals(0L, decoded.recentlyPlayed.single().lastPlayedAtMs)
        assertEquals("00000000003", decoded.playback.tracks.single().id)
        assertEquals(0, decoded.playback.index)
        assertEquals(0L, decoded.playback.positionMs)
    }

    @Test fun failedWriteDoesNotPublishOrLosePreviouslyCommittedState() = runBlocking {
        val storage = MemoryStorage()
        val repository = StreamingLibraryRepository(storage)
        repository.setFavorite(track(1), true)
        val before = repository.state.value
        storage.failWrites = true
        expectFailure<IOException> { repository.setFavorite(track(2), true) }
        assertEquals(before, repository.state.value)
        assertEquals(before, StreamingLibraryRepository(storage).load())
    }

    @Test fun concurrentMutationsDoNotLoseFavoritesOrSearchEntries() = runBlocking {
        val repository = StreamingLibraryRepository(MemoryStorage())
        (0 until 25).map { id -> async(Dispatchers.Default) {
            repository.setFavorite(track(id), true)
            repository.rememberSearch("Search $id")
        } }.awaitAll()
        assertEquals(25, repository.state.value.favorites.size)
        assertEquals(25, repository.state.value.searchHistory.size)
        assertEquals((0 until 25).map { track(it).id }.toSet(),
            repository.state.value.favorites.map { it.id }.toSet())
    }

    @Test fun actualAtomicFileRecoversInterruptedCommitAndIgnoresUncommittedTemporaryFile() {
        val file = File(temporaryFolder.root, "library.json")
        val storage = AtomicStreamingLibraryStorage(file)
        storage.write("old committed contents")
        assertTrue(file.renameTo(File(file.path + ".bak")))
        file.writeText("interrupted replacement")
        File(file.path + ".new").writeText("incomplete temporary data")
        assertEquals("old committed contents", storage.read())
        assertFalse(File(file.path + ".bak").exists())
        storage.write("next committed contents")
        assertEquals("next committed contents", storage.read())
        assertFalse(File(file.path + ".new").exists())
        file.delete()
        File(file.path + ".new").writeText("never committed")
        assertNull(storage.read())
    }

    @Test fun atomicFileFailureAndSizeLimitLeaveOriginalContentsIntact() {
        val file = File(temporaryFolder.root, "library.json")
        val storage = AtomicStreamingLibraryStorage(file)
        storage.write("committed")
        assertTrue(File(file.path + ".new").mkdir())
        try {
            storage.write("replacement")
            fail("Expected the temporary-file write to fail")
        } catch (_: IOException) { }
        assertEquals("committed", storage.read())
        try {
            storage.write("a".repeat(StreamingLibraryLimits.FILE_BYTES + 1))
            fail("Expected the file-size bound to reject this write")
        } catch (_: IOException) { }
        assertEquals("committed", storage.read())
    }

    private fun track(index: Int): StreamingTrack = StreamingTrack(
        id = index.toString().padStart(11, '0'), title = "Track $index", artist = "Artist",
        durationMs = 20_000L, thumbnailUrl = "https://i.ytimg.com/vi/${index.toString().padStart(11, '0')}/hqdefault.jpg"
    )

    private suspend inline fun <reified T : Throwable> expectFailure(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.java.simpleName}")
        } catch (failure: Throwable) {
            if (failure !is T) throw failure
        }
    }

    private class MemoryStorage(var encoded: String? = null) : StreamingLibraryStorage {
        var writes = 0
        var failWrites = false
        override fun read(): String? = encoded
        override fun write(encoded: String) {
            if (failWrites) throw IOException("Simulated full disk")
            writes++
            this.encoded = encoded
        }
    }
}
