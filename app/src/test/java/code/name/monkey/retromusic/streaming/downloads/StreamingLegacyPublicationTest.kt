package code.name.monkey.retromusic.streaming.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class StreamingLegacyPublicationTest {
    @get:Rule val temporary = TemporaryFolder()
    private val workId = "12345678-1234-1234-1234-123456789abc"
    private val identityAnchors = ArrayList<Pair<Path, String>>()

    @Test fun existingMediaKeepsItsBytesAndNewDownloadUsesAnotherName() = runBlocking {
        val folder = temporary.newFolder("music")
        val existing = File(folder, "Song.mp3").apply { writeText("user media") }
        val source = temporary.newFile("result.mp3").apply { writeText("new media") }
        val target = transaction(folder).prepare(source, existing.name)
        assertNotEquals(existing.absolutePath, target.absolutePath)
        assertEquals("user media", existing.readText())
        assertEquals("new media", target.readText())
        transaction(folder).finish()
        assertTrue(target.isFile)
        assertEquals("user media", existing.readText())
    }

    @Test fun processDeathAfterRenameRecoversExactlyThePreparedOwnedFile() = runBlocking {
        val folder = temporary.newFolder("music")
        val source = temporary.newFile("result.mp3").apply { writeText("complete media") }
        val crashing = transaction(folder) { from, to ->
            move(from, to)
            if (from.name == "prepared") throw ProcessDeath()
            true
        }
        try { crashing.prepare(source, "Song.mp3"); throw AssertionError("Expected simulated death") }
        catch (_: ProcessDeath) { }
        val recovered = transaction(folder).prepare(source, "Song.mp3")
        assertEquals(File(folder, "Song.mp3").absolutePath, recovered.absolutePath)
        assertEquals("complete media", recovered.readText())
        assertEquals(1, folder.listFiles()!!.count { it.isFile })
    }

    @Test fun unjournaledReservationIsPreservedWhenOwnershipCannotBeProved() = runBlocking {
        val folder = temporary.newFolder("music")
        val source = temporary.newFile("result.mp3").apply { writeText("complete media") }
        val crashing = StreamingLegacyPublication(folder, workId, { file ->
            if (file.parentFile == folder && file.name == "Song.mp3") throw ProcessDeath()
            identity(file)
        }, ::move)
        try { crashing.prepare(source, "Song.mp3"); throw AssertionError("Expected simulated death") }
        catch (_: ProcessDeath) { }
        val unknown = File(folder, "Song.mp3")
        assertTrue(unknown.isFile)
        val recovered = transaction(folder).prepare(source, "Song.mp3")
        assertNotEquals(unknown.absolutePath, recovered.absolutePath)
        assertEquals(0L, unknown.length())
        assertEquals("complete media", recovered.readText())
    }

    @Test fun replacementWithIdenticalBytesIsNeverDeletedByRecovery() = runBlocking {
        val folder = temporary.newFolder("music")
        val source = temporary.newFile("result.mp3").apply { writeText("complete media") }
        val crashing = transaction(folder) { from, to ->
            move(from, to)
            if (from.name == "prepared") throw ProcessDeath()
            true
        }
        try { crashing.prepare(source, "Song.mp3"); throw AssertionError("Expected simulated death") }
        catch (_: ProcessDeath) { }
        val target = File(folder, "Song.mp3")
        val ownedIdentity = identity(target)
        // Keep the old inode alive, then put the user's distinct file at the same path.
        move(target, File(folder, "Elsewhere.mp3"))
        target.writeText("complete media")
        assertNotEquals(ownedIdentity, identity(target))
        transaction(folder).abort()
        assertTrue(target.isFile)
        assertEquals("complete media", target.readText())
        assertFalse(File(folder, ".retroyt-" + workId).exists())
    }

    @Test fun userCancellationDeletesOnlyItsPreparedPublishedFile() = runBlocking {
        val folder = temporary.newFolder("music")
        val source = temporary.newFile("result.mp3").apply { writeText("complete media") }
        val target = transaction(folder).prepare(source, "Song.mp3")
        transaction(folder).abort()
        assertFalse(target.exists())
        assertFalse(File(folder, ".retroyt-" + workId).exists())
    }

    @Test fun multibyteTitleCollisionPublishesWithoutExceedingFilesystemNameLimit() = runBlocking {
        val folder = temporary.newFolder("download")
        val track = code.name.monkey.retromusic.streaming.StreamingTrack("abcdefghijk", "音😀".repeat(80), "Artist", 1000, null)
        val name = StreamingDownloadFiles.filename(track, StreamingDownloadChoice("mp3-320", "audio-140", "audio/mpeg", "mp3", mp3BitrateKbps = 320))
        val old = File(folder, name).apply { writeText("user original") }
        val source = temporary.newFile("unicode-result.mp3").apply { writeText("new music") }
        val saved = transaction(folder).prepare(source, name)
        assertTrue(saved.name.toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(saved.name.contains("[abcdefghijk] mp3-320"))
        assertEquals("user original", old.readText())
        assertEquals("new music", saved.readText())
    }

    private fun transaction(folder: File, rename: (File, File) -> Boolean = ::move) =
        StreamingLegacyPublication(folder, workId, ::identity, rename)

    private fun identity(file: File): String {
        val path = file.toPath()
        // Windows does not expose BasicFileAttributes.fileKey. Keep a private hard link
        // to each inode instead: isSameFile still distinguishes equal-content replacements
        // and follows the original identity when production's rename moves its public path.
        identityAnchors.firstOrNull { Files.isSameFile(path, it.first) }?.let { return it.second }
        val token = "inode-${identityAnchors.size}"
        val anchor = temporary.root.toPath().resolve(".identity-${identityAnchors.size}")
        Files.createLink(anchor, path)
        identityAnchors += anchor to token
        return token
    }

    private fun move(source: File, target: File): Boolean {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return true
    }

    private class ProcessDeath : Error()
}

