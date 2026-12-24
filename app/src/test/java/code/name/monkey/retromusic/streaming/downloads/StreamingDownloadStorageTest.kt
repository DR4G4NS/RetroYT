package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.streaming.StreamingTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class StreamingDownloadStorageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun twoInstancesSerializeManifestMergesIncludingCanonicalPathAliases() {
        val file = File(temporary.root, "downloads.json")
        val first = StreamingDownloadStorage(file, HostAtomicBytes(file))
        val alias = File(temporary.root, "./downloads.json")
        val second = StreamingDownloadStorage(alias, HostAtomicBytes(alias))
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val futures = (0..1).map { writer -> executor.submit {
                assertTrue(start.await(5, TimeUnit.SECONDS))
                repeat(20) { index -> (if (writer == 0) first else second).put(record(writer * 20 + index)) }
            } }
            start.countDown()
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            assertEquals((0 until 40).map { record(it).workId }.toSet(), first.records().map { it.workId }.toSet())
            assertEquals(first.records(), second.records())
            assertFalse(File(file.path + ".new").exists())
        } finally { executor.shutdownNow() }
    }

    @Test fun anotherInstanceCannotDeleteAtomicNewFileDuringAnActiveCommit() {
        val file = File(temporary.root, "downloads.json")
        val writing = CountDownLatch(1)
        val commit = CountDownLatch(1)
        val readerAttempt = CountDownLatch(1)
        val second = StreamingDownloadStorage(File(temporary.root, "./downloads.json"), HostAtomicBytes(file))
        second.put(record(0))
        val first = StreamingDownloadStorage(file, HostAtomicBytes(file) {
            writing.countDown()
            assertTrue(commit.await(5, TimeUnit.SECONDS))
        })
        val executor = Executors.newFixedThreadPool(2)
        try {
            val writer = executor.submit { first.put(record(1)) }
            assertTrue(writing.await(5, TimeUnit.SECONDS))
            val reader = executor.submit<List<StreamingDownloadRecord>> { readerAttempt.countDown(); second.records() }
            assertTrue(readerAttempt.await(5, TimeUnit.SECONDS))
            // read/openRead must remain outside the AtomicFile transaction; it would
            // otherwise delete .new and destroy the writer's eventual rename.
            try {
                reader.get(200, TimeUnit.MILLISECONDS)
                throw AssertionError("Reader must wait for the atomic commit")
            } catch (_: java.util.concurrent.TimeoutException) { }
            assertTrue(File(file.path + ".new").isFile)
            commit.countDown()
            writer.get(5, TimeUnit.SECONDS)
            assertEquals(listOf(record(1), record(0)), reader.get(5, TimeUnit.SECONDS))
            assertEquals(listOf(record(1), record(0)), first.records())
        } finally { commit.countDown(); executor.shutdownNow() }
    }

    @Test fun originalManifestSchemaWithEmptyArtistAndMissingOptionalDirectoryStillLoads() {
        val file = File(temporary.root, "downloads.json")
        file.writeText("""[{"id":"00000000-0000-0000-0000-000000000001","videoId":"abcdefghijk",
            "title":"保存 😀","artist":"","choice":"mp3-320","source":"audio-140",
            "mime":"audio/mpeg","extension":"mp3","mp3":320,"created":1}]""")
        val storage = StreamingDownloadStorage(file, HostAtomicBytes(file))
        val old = storage.records().single()
        assertEquals("", old.track.artist)
        assertEquals(null, old.relativePath)
        assertEquals(StreamingMp3Engine.FIDELITY, old.mp3Engine)
        storage.put(old.copy(uri = "content://media/external/audio/media/42", finished = true))
        assertEquals(old.track, storage.records().single().track)
    }

    @Test fun converterChoiceIsDurablePerJobEvenForTheSameTrackAndRendition() {
        val file = File(temporary.root, "downloads.json")
        val storage = StreamingDownloadStorage(file, HostAtomicBytes(file))
        val fast = record(1).copy(mp3Engine = StreamingMp3Engine.FAST)
        val fidelity = record(2)
        storage.put(fast)
        storage.put(fidelity)
        val reopened = StreamingDownloadStorage(File(temporary.root, "./downloads.json"), HostAtomicBytes(file))
        assertEquals(listOf(fidelity, fast), reopened.records())
        storage.put(fast.copy(finished = true, uri = "content://media/external/audio/media/43"))
        assertEquals(StreamingMp3Engine.FAST, reopened.records().single { it.workId == fast.workId }.mp3Engine)
    }

    @Test fun staleWorkerCheckpointCannotUndoCancellation() {
        val file = File(temporary.root, "downloads.json")
        val storage = StreamingDownloadStorage(file, HostAtomicBytes(file))
        val stale = record(1)
        storage.put(stale)
        storage.cancel(stale.workId)
        storage.put(stale.copy(sourceBitrateKbps = 128))
        val restored = StreamingDownloadStorage(file, HostAtomicBytes(file)).records().single()
        assertTrue(restored.cancelled)
        assertTrue(restored.finished)
        assertEquals(128, restored.sourceBitrateKbps)
    }

    @Test fun terminalReconciliationKeepsTheWorkersLatestPublishedUri() {
        val file = File(temporary.root, "downloads.json")
        val storage = StreamingDownloadStorage(file, HostAtomicBytes(file))
        val initial = record(1)
        storage.put(initial)
        val published = initial.copy(uri = "content://media/external/audio/media/43", embeddedMetadata = true)
        storage.put(published)
        storage.markFinished(initial.workId)
        assertEquals(published.copy(finished = true), storage.records().single())
    }

    private fun record(id: Int) = StreamingDownloadRecord(UUID(0, id.toLong()),
        StreamingTrack("abcdefghijk", "Song $id", "Artist", 1000, null),
        StreamingDownloadChoice("mp3-320", "audio-140", "audio/mpeg", "mp3", mp3BitrateKbps = 320),
        id.toLong(), false, relativePath = StreamingDownloadFiles.RELATIVE_PATH)

    /** Reproduce AOSP AtomicFile's .new recovery behavior using real host files. */
    private class HostAtomicBytes(private val file: File, private val beforeCommit: () -> Unit = {}) : StreamingDownloadManifestBytes {
        private val pending = File(file.path + ".new")
        override fun read(): ByteArray? {
            if (pending.exists() && file.exists()) pending.delete()
            return file.takeIf { it.isFile }?.readBytes()
        }
        override fun write(bytes: ByteArray) {
            FileOutputStream(pending).use { output -> output.write(bytes); output.fd.sync() }
            beforeCommit()
            java.nio.file.Files.move(pending.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
