package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StreamingPagedImportTest {
    @Test fun restartCreatesANewResumableCopyWithoutDestroyingExistingPages() = runBlocking {
        val metadata = Metadata()
        val pages = MemoryStreamingPlaylistPageStorage()
        val repository = StreamingLibraryRepository(metadata, playlistPages = pages)
        val original = repository.beginRemoteImport("Import", "PL_restart", account)
        repository.appendRemoteImportPage(original.id, listOf(track(1)), "expired")
        repository.markRemoteImportFailed(original.id)
        val restarted = repository.beginRemoteImport("Import", "PL_restart", account, restart = true)
        assertNotEquals(original.id, restarted.id)
        assertTrue(repository.state.value.playlists.first().remoteImport!!.failed)
        repository.appendRemoteImportPage(restarted.id, listOf(track(2)), "fresh")
        val reopened = StreamingLibraryRepository(metadata, playlistPages = pages)
        assertEquals(restarted.id, reopened.beginRemoteImport("Import", "PL_restart", account).id)
        assertEquals(listOf(track(1)), reopened.playlistTracksPage(original.id).tracks)
        assertEquals("expired", reopened.state.value.playlists.first().remoteImport!!.nextPageToken)
        assertEquals(listOf(track(2)), reopened.playlistTracksPage(restarted.id).tracks)
        assertFalse(reopened.state.value.playlists.last().remoteImport!!.failed)
    }

    private class Metadata : StreamingLibraryStorage {
        var value: String? = null
        var crashOnWrite = false
        override fun read() = value
        override fun write(encoded: String) {
            if (crashOnWrite) throw SimulatedProcessDeath()
            value = encoded
        }
    }
    private class SimulatedProcessDeath : Error()
    private fun track(index: Int) = StreamingTrack("%011d".format(index), "Song $index", "Artist", 1_000, null)
    private val account = "a".repeat(64)

    @Test fun completeImportStoresMoreThanOneThousandSongsInIndependentPages() = runBlocking {
        val metadata = Metadata()
        val pages = MemoryStreamingPlaylistPageStorage()
        val repo = StreamingLibraryRepository(metadata, playlistPages = pages)
        var saved = repo.beginRemoteImport("Large", "PL_example", account)
        repeat(5) { page ->
            saved = repo.appendRemoteImportPage(saved.id, (page * 250 until (page + 1) * 250).map(::track),
                if (page == 4) null else "cursor_${page + 1}")
        }
        assertEquals(1_250, saved.trackCount)
        assertEquals(20, saved.tracks.size)
        assertTrue(saved.remoteImport!!.complete)
        val reopened = StreamingLibraryRepository(metadata, playlistPages = pages)
        assertEquals(1_250, reopened.load().playlists.single().trackCount)
        val tail = reopened.playlistTracksPage(saved.id, 1_000, 300)
        assertEquals((1_000 until 1_250).map(::track), tail.tracks)
        assertNull(tail.nextOffset)
    }

    @Test fun retryResumesCursorAndDoesNotCreateAnotherPlaylistOrDuplicateTracks() = runBlocking {
        val metadata = Metadata()
        val pages = MemoryStreamingPlaylistPageStorage()
        val first = StreamingLibraryRepository(metadata, playlistPages = pages)
        val initial = first.beginRemoteImport("Resume", "PL_resume", account)
        first.appendRemoteImportPage(initial.id, (0 until 60).map(::track), "next")
        val reopened = StreamingLibraryRepository(metadata, playlistPages = pages)
        val resumed = reopened.beginRemoteImport("Resume", "PL_resume", account)
        assertEquals(initial.id, resumed.id)
        assertEquals("next", resumed.remoteImport!!.nextPageToken)
        val finished = reopened.appendRemoteImportPage(resumed.id, (40 until 100).map(::track), null)
        assertEquals(100, finished.trackCount)
        assertEquals((0 until 100).map(::track), reopened.playlistTracksPage(finished.id).tracks)
        assertEquals(1, reopened.state.value.playlists.size)
    }

    @Test fun editingImportedSongsUpdatesStoredPagesCountsAndPreview() = runBlocking {
        val repo = StreamingLibraryRepository(Metadata())
        val initial = repo.beginRemoteImport("Editable", "PL_edit", account)
        repo.appendRemoteImportPage(initial.id, (0 until 50).map(::track), null)
        repo.removeFromPlaylist(initial.id, track(40).id)
        repo.removeFromPlaylist(initial.id, track(0).id)
        repo.addToPlaylist(initial.id, track(80))
        val saved = repo.state.value.playlists.single()
        assertEquals(49, saved.trackCount)
        assertEquals(track(1), saved.tracks.first())
        assertEquals((1 until 50).filterNot { it == 40 }.map(::track) + track(80), repo.playlistTracksPage(initial.id).tracks)
    }

    @Test fun processDeathBeforeMetadataCommitLeavesPreviouslyReferencedPageUntouched() = runBlocking {
        val metadata = Metadata()
        val pages = MemoryStreamingPlaylistPageStorage()
        val repo = StreamingLibraryRepository(metadata, playlistPages = pages)
        val initial = repo.beginRemoteImport("Atomic", "PL_atomic", account)
        repo.appendRemoteImportPage(initial.id, (0 until 50).map(::track), null)
        metadata.crashOnWrite = true
        try { repo.removeFromPlaylist(initial.id, track(40).id); fail("Expected simulated process death") }
        catch (_: SimulatedProcessDeath) { }
        metadata.crashOnWrite = false
        val reopened = StreamingLibraryRepository(metadata, playlistPages = pages)
        assertEquals(50, reopened.load().playlists.single().trackCount)
        assertEquals((0 until 50).map(::track), reopened.playlistTracksPage(initial.id).tracks)
        reopened.removeFromPlaylist(initial.id, track(40).id)
        assertEquals(49, reopened.state.value.playlists.single().trackCount)
    }

    @Test fun normalPlaylistCountsStayCorrectWithoutRestart() = runBlocking {
        val repo = StreamingLibraryRepository(Metadata())
        val playlist = repo.createPlaylist("Local")
        repo.addToPlaylist(playlist.id, track(0))
        assertEquals(1, repo.state.value.playlists.single().trackCount)
        repo.removeFromPlaylist(playlist.id, track(0).id)
        assertEquals(0, repo.state.value.playlists.single().trackCount)
    }

    @Test fun playbackCursorFindsItsAnchorAfterNormalPlaylistRemoval() = runBlocking {
        val repo = StreamingLibraryRepository(Metadata())
        val playlist = repo.createPlaylist("Playing", (0 until 250).map(::track))
        repo.removeFromPlaylist(playlist.id, track(50).id)
        val next = repo.playlistTracksPageForPlayback(playlist.id, 100, track(99).id)
        assertEquals(99, next.offset)
        assertEquals(199, next.nextOffset)
        assertEquals((100 until 200).map(::track), next.tracks)
        repo.removeFromPlaylist(playlist.id, track(99).id)
        try {
            repo.playlistTracksPageForPlayback(playlist.id, 100, track(99).id)
            fail("Expected removed source anchor to require reopening")
        } catch (_: StreamingPlaylistChangedException) { }
    }

    @Test fun playbackCursorFindsItsAnchorAcrossImportedPagesAfterRemoval() = runBlocking {
        val metadata = Metadata()
        val pages = MemoryStreamingPlaylistPageStorage()
        val repo = StreamingLibraryRepository(metadata, playlistPages = pages)
        val playlist = repo.beginRemoteImport("Playing imported", "PL_playing", account)
        repo.appendRemoteImportPage(playlist.id, (0 until 125).map(::track), "next")
        repo.appendRemoteImportPage(playlist.id, (125 until 250).map(::track), null)
        repo.removeFromPlaylist(playlist.id, track(50).id)
        val reopened = StreamingLibraryRepository(metadata, playlistPages = pages)
        val next = reopened.playlistTracksPageForPlayback(playlist.id, 100, track(99).id)
        assertEquals(99, next.offset)
        assertEquals(199, next.nextOffset)
        assertEquals((100 until 200).map(::track), next.tracks)
    }

    @Test fun incompleteImportCannotBeEditedWhileItsCheckpointIsStillResumable() = runBlocking {
        val repo = StreamingLibraryRepository(Metadata())
        val playlist = repo.beginRemoteImport("Pending", "PL_pending", account)
        repo.appendRemoteImportPage(playlist.id, listOf(track(0)), "next")
        try { repo.removeFromPlaylist(playlist.id, track(0).id); fail("Expected editing guard") }
        catch (_: IllegalStateException) { }
        assertEquals(1, repo.state.value.playlists.single().trackCount)
        assertEquals("next", repo.state.value.playlists.single().remoteImport!!.nextPageToken)
    }
}
