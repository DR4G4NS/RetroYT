package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
import org.jaudiotagger.audio.mp4.Mp4TagReader
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.mp4.Mp4FieldKey
import org.jaudiotagger.tag.mp4.field.Mp4TagCoverField
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest

class StreamingMp4TagWriterTest {
    @get:Rule val files = TemporaryFolder()
    private val track = StreamingTrack("abcdefghijk", "Canción de prueba", "Intérprete ñ", 500, null)
    private val lyrics = "[00:00.00]Una canción\n[00:00.25]con acentos y emoción\n"

    @Test fun `portable tags preserve both raw tracks and every media offset`() {
        val media = fixture("avc-aac.mp4")
        val cover = fixture("cover.jpg")
        val before = inspect(media)
        assertTrue(StreamingMp4TagWriter.write(media, track, cover, lyrics, inspectMedia = ::inspect))
        assertEquals(before, inspect(media))
        assertTags(media, track, cover, lyrics)
    }

    @Test fun `replacing existing metadata preserves tracks and exposes latest portable tags`() {
        val media = fixture("avc-aac.mp4")
        val cover = fixture("cover.jpg")
        val before = inspect(media)
        assertTrue(StreamingMp4TagWriter.write(media, track, cover, lyrics, inspectMedia = ::inspect))
        val updated = track.copy(title = "Segunda canción", artist = "Otro intérprete")
        val updatedLyrics = "[00:00.10]Letra reemplazada\n"
        assertTrue(StreamingMp4TagWriter.write(media, updated, cover, updatedLyrics, inspectMedia = ::inspect))
        assertEquals(before, inspect(media))
        assertTags(media, updated, cover, updatedLyrics)
    }

    @Test fun `failed media verification leaves original bytes intact and removes temporary output`() {
        val media = fixture("avc-aac.mp4")
        val original = media.readBytes()
        var inspections = 0
        assertFalse(StreamingMp4TagWriter.write(media, track, null, lyrics, inspectMedia = {
            if (++inspections == 1) inspect(it) else listOf("missing video track")
        }))
        assertEquals(2, inspections)
        assertArrayEquals(original, media.readBytes())
        assertNoTemporaryOutput()
    }

    @Test fun `cancellation during container copy propagates and preserves original bytes`() {
        val media = fixture("avc-aac.mp4")
        val original = media.readBytes()
        var checks = 0
        try {
            StreamingMp4TagWriter.write(media, track, null, lyrics, inspectMedia = ::inspect, checkCancellation = {
                if (++checks == 2) throw CancellationException("Cancel during file copy")
            })
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) { }
        assertEquals(2, checks)
        assertArrayEquals(original, media.readBytes())
        assertNoTemporaryOutput()
    }

    private fun fixture(name: String): File = files.newFile(name).apply {
        this@StreamingMp4TagWriterTest.javaClass.getResourceAsStream("/streaming-downloads/$name")!!.use { input ->
            writeBytes(input.readBytes())
        }
    }

    private fun assertNoTemporaryOutput() {
        assertFalse(files.root.listFiles().orEmpty().any { it.name.startsWith("mp4-tags-") || it.name.endsWith(".untagged") })
    }

    private fun assertTags(media: File, expected: StreamingTrack, cover: File, expectedLyrics: String) {
        val tag = RandomAccessFile(media, "r").use { Mp4TagReader().read(it) }
        assertEquals(expected.title, tag.getFirst(FieldKey.TITLE))
        assertEquals(expected.artist, tag.getFirst(FieldKey.ARTIST))
        assertEquals(expected.artist, tag.getFirst(FieldKey.ALBUM_ARTIST))
        assertEquals(expected.title, tag.getFirst(FieldKey.ALBUM))
        assertEquals(expectedLyrics, tag.getFirst(FieldKey.LYRICS))
        assertArrayEquals(cover.readBytes(), (tag.getFirstField(Mp4FieldKey.ARTWORK) as Mp4TagCoverField).data)
    }

    /** Raw tracks include all codec/sample tables; mdat includes its absolute file offset. */
    private fun inspect(file: File): List<String> {
        val bytes = file.readBytes()
        val top = atoms(bytes, 0, bytes.size)
        val movie = top.single { it.type == "moov" }
        val tracks = atoms(bytes, movie.payload, movie.end).filter { it.type == "trak" }
        assertEquals("The fixture/output must contain both audio and video", 2, tracks.size)
        val handlers = tracks.map { trackBox ->
            val media = atoms(bytes, trackBox.payload, trackBox.end).single { it.type == "mdia" }
            val handler = atoms(bytes, media.payload, media.end).single { it.type == "hdlr" }
            String(bytes, handler.payload + 8, 4, Charsets.US_ASCII)
        }
        assertEquals(setOf("vide", "soun"), handlers.toSet())
        val data = top.filter { it.type == "mdat" }
        assertTrue(data.isNotEmpty())
        return (tracks.map { "track:${digest(bytes.copyOfRange(it.start, it.end))}" } +
            data.map { "mdat:${it.start}:${digest(bytes.copyOfRange(it.start, it.end))}" }).sorted()
    }

    private data class Atom(val type: String, val start: Int, val payload: Int, val end: Int)

    private fun atoms(bytes: ByteArray, start: Int, end: Int): List<Atom> {
        val result = ArrayList<Atom>()
        var position = start
        while (position < end) {
            require(end - position >= 8)
            val buffer = ByteBuffer.wrap(bytes, position, end - position)
            val storedSize = buffer.int.toLong() and 0xffffffffL
            val type = ByteArray(4).also { buffer.get(it) }.toString(Charsets.US_ASCII)
            val header = if (storedSize == 1L) 16 else 8
            val size = when (storedSize) { 0L -> (end - position).toLong(); 1L -> buffer.long; else -> storedSize }
            require(size >= header && size <= end - position)
            result += Atom(type, position, position + header, position + size.toInt())
            position += size.toInt()
        }
        return result
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
