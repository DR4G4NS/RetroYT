package code.name.monkey.retromusic.streaming.downloads

import android.media.MediaExtractor
import android.media.MediaFormat
import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CancellationException
import org.jaudiotagger.audio.mp4.Mp4TagReader
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.mp4.Mp4FieldKey
import org.jaudiotagger.tag.mp4.Mp4Tag
import org.jaudiotagger.tag.mp4.Mp4TagCreator
import org.jaudiotagger.tag.mp4.field.Mp4TagCoverField
import org.jcodec.containers.mp4.boxes.IListBox
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** Tag the container directly: AudioFileIO's audio-header reader cannot read video MP4s. */
internal object StreamingMp4TagWriter {
    /**
     * The media inspector is injectable for host verification with a sample-table parser.
     * Production always reads and fingerprints every audio/video sample using MediaExtractor.
     */
    fun write(
        file: File,
        track: StreamingTrack,
        artwork: File?,
        lyrics: String?,
        inspectMedia: ((File) -> List<String>)? = null,
        checkCancellation: () -> Unit = {}
    ): Boolean {
        val directory = file.parentFile ?: return false
        var temporary: File? = null
        var backup: File? = null
        var replaced = false
        return try {
            checkCancellation()
            var samples: ByteBuffer? = null
            val inspector = inspectMedia ?: { candidate: File ->
                mediaFingerprint(candidate, checkCancellation) { size ->
                    samples?.takeIf { it.capacity() >= size } ?: ByteBuffer.allocateDirect(size).also { samples = it }
                }
            }
            val before = inspector(file)
            if (before.isEmpty()) return false
            val cover = artwork?.readBytes()
            val tag = Mp4Tag().apply {
                setField(FieldKey.TITLE, track.title)
                setField(FieldKey.ARTIST, track.artist)
                setField(FieldKey.ALBUM_ARTIST, track.artist)
                setField(FieldKey.ALBUM, track.title)
                setField(FieldKey.COMMENT, "https://www.youtube.com/watch?v=${track.id}")
                if (lyrics != null) setField(FieldKey.LYRICS, lyrics)
                if (cover != null) setField(createArtworkField(cover))
            }
            val candidate = File.createTempFile("mp4-tags-", ".mp4", directory)
            temporary = candidate
            writeContainer(file, candidate, tag, checkCancellation)
            checkCancellation()
            if (candidate.length() <= 0 || inspector(candidate) != before) return false
            verifyTags(candidate, track, cover, lyrics)
            RandomAccessFile(candidate, "rw").use { it.fd.sync() }
            checkCancellation()

            // Rename within one directory only after both media and portable tags verify.
            val original = File(directory, ".${file.name}.${UUID.randomUUID()}.untagged")
            if (!file.renameTo(original)) return false
            backup = original
            if (!candidate.renameTo(file)) {
                if (!original.renameTo(file)) throw IOException("Unable to restore original MP4")
                return false
            }
            replaced = true
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            temporary?.delete()
            // A failed replacement must retain its recovery copy if restoration fails.
            backup?.let { original ->
                if (replaced) {
                    original.delete()
                } else if (!file.exists()) {
                    // Never copy over the publication path: an interrupted copy could
                    // otherwise be mistaken for a successfully restored download.
                    original.renameTo(file)
                }
            }
        }
    }

    /**
     * The bundled generic MP4 editor replaces repeated `trak` children by fourCC,
     * dropping the video track. Append a metadata-only moov instead, retaining the
     * exact track/sample-table bytes and every original media offset.
     */
    private fun writeContainer(source: File, target: File, tag: Mp4Tag, checkCancellation: () -> Unit) {
        RandomAccessFile(source, "r").use { input ->
            val top = atoms(input, 0, input.length())
            if (top.any { it.type == "moof" }) throw IOException("Fragmented MP4 metadata is unsupported")
            val movie = top.singleOrNull { it.type == "moov" } ?: throw IOException("Missing MP4 movie")
            if (movie.size > MAX_MOVIE_SIZE) throw IOException("MP4 movie metadata is too large")
            val movieBytes = ByteArray(movie.size.toInt())
            input.seek(movie.start)
            input.readFully(movieBytes)
            val children = atoms(movieBytes, movie.header, movieBytes.size)
            if (children.any { it.type == "mvex" }) throw IOException("Fragmented MP4 metadata is unsupported")
            val userData = children.singleOrNull { it.type == "udta" }
            val oldUserData = userData?.let { movieBytes.copyOfRange(it.start.toInt(), it.end.toInt()) }
            val userChildren = oldUserData?.let { atoms(it, userData.header, it.size) }.orEmpty()
            val oldMeta = userChildren.singleOrNull { it.type == "meta" }
            val metaBytes = oldMeta?.let { oldUserData!!.copyOfRange(it.start.toInt(), it.end.toInt()) }
            val metaChildren = metaBytes?.let { atoms(it, oldMeta.header + 4, it.size) }.orEmpty()
            val fields = Mp4TagCreator().convert(tag) as IListBox
            val fieldBuffer = ByteBuffer.allocate(fields.estimateSize())
            fields.write(fieldBuffer)
            val encodedFields = fieldBuffer.array().copyOf(fieldBuffer.position())
            val metaPayload = ByteArrayOutputStream().apply {
                write(if (metaBytes != null) metaBytes.copyOfRange(oldMeta.header, oldMeta.header + 4) else ByteArray(4))
                if (metaChildren.none { it.type == "hdlr" }) {
                    // iTunes metadata handler: version/flags, predefined, mdir, appl, reserved, name.
                    write(box("hdlr", ByteBuffer.allocate(25).putLong(0).put("mdirappl".toByteArray(Charsets.US_ASCII))
                        .putLong(0).put(0).array()))
                }
                metaChildren.filter { it.type != "ilst" }.forEach { atom ->
                    write(metaBytes!!, atom.start.toInt(), atom.size.toInt())
                }
                write(encodedFields)
            }.toByteArray()
            val encodedUserData = box("udta", ByteArrayOutputStream().apply {
                userChildren.filter { it.type != "meta" }.forEach { atom ->
                    write(oldUserData!!, atom.start.toInt(), atom.size.toInt())
                }
                write(box("meta", metaPayload))
            }.toByteArray())
            val newMovie = box("moov", ByteArrayOutputStream().apply {
                children.filter { it.type != "udta" }.forEach { atom ->
                    write(movieBytes, atom.start.toInt(), atom.size.toInt())
                }
                write(encodedUserData)
            }.toByteArray())
            if (newMovie.size > MAX_MOVIE_SIZE) throw IOException("MP4 movie metadata is too large")
            RandomAccessFile(target, "rw").use { output ->
                input.seek(0)
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancellation()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
                // A size-zero top-level box originally ran to EOF; make its old extent explicit.
                top.filter { it.extendsToEnd }.forEach { atom ->
                    if (atom.size > 0xffffffffL) throw IOException("Unsupported open-ended MP4 box")
                    output.seek(atom.start)
                    output.writeInt(atom.size.toInt())
                }
                output.seek(movie.start + 4)
                output.writeBytes("free")
                output.seek(input.length())
                output.write(newMovie)
            }
        }
    }

    private data class Atom(val start: Long, val size: Long, val header: Int, val type: String, val extendsToEnd: Boolean) {
        val end: Long get() = start + size
    }

    private fun atoms(file: RandomAccessFile, start: Long, end: Long): List<Atom> {
        val result = ArrayList<Atom>()
        var position = start
        while (position < end) {
            if (end - position < 8) throw IOException("Truncated MP4 box")
            file.seek(position)
            val storedSize = file.readInt().toLong() and 0xffffffffL
            val type = ByteArray(4).also { file.readFully(it) }.toString(Charsets.US_ASCII)
            val header = if (storedSize == 1L) 16 else 8
            val size = when (storedSize) {
                0L -> end - position
                1L -> { if (end - position < 16) throw IOException("Truncated MP4 box"); file.readLong() }
                else -> storedSize
            }
            if (size < header || size > end - position) throw IOException("Invalid MP4 box size")
            result += Atom(position, size, header, type, storedSize == 0L)
            position += size
        }
        return result
    }

    private fun atoms(bytes: ByteArray, start: Int, end: Int): List<Atom> {
        if (start < 0 || start > end || end > bytes.size) throw IOException("Invalid MP4 metadata bounds")
        val result = ArrayList<Atom>()
        var position = start
        while (position < end) {
            if (end - position < 8) throw IOException("Truncated MP4 metadata box")
            val buffer = ByteBuffer.wrap(bytes, position, end - position)
            val storedSize = buffer.int.toLong() and 0xffffffffL
            val type = ByteArray(4).also { buffer.get(it) }.toString(Charsets.US_ASCII)
            val header = if (storedSize == 1L) 16 else 8
            val size = when (storedSize) {
                0L -> (end - position).toLong()
                1L -> { if (end - position < 16) throw IOException("Truncated MP4 metadata box"); buffer.long }
                else -> storedSize
            }
            if (size < header || size > end - position) throw IOException("Invalid MP4 metadata box size")
            result += Atom(position.toLong(), size, header, type, storedSize == 0L)
            position += size.toInt()
        }
        return result
    }

    private fun box(type: String, contents: ByteArray): ByteArray =
        ByteBuffer.allocate(contents.size + 8).putInt(contents.size + 8)
            .put(type.toByteArray(Charsets.US_ASCII)).put(contents).array()

    private const val MAX_MOVIE_SIZE = 16 * 1024 * 1024

    private fun verifyTags(file: File, track: StreamingTrack, cover: ByteArray?, lyrics: String?) {
        val tag = RandomAccessFile(file, "r").use { Mp4TagReader().read(it) }
        check(tag.getFirst(FieldKey.TITLE) == track.title)
        check(tag.getFirst(FieldKey.ARTIST) == track.artist)
        check(tag.getFirst(FieldKey.ALBUM_ARTIST) == track.artist)
        check(tag.getFirst(FieldKey.ALBUM) == track.title)
        if (lyrics != null) check(tag.getFirst(FieldKey.LYRICS) == lyrics)
        if (cover != null) {
            val storedCover = tag.getFirstField(Mp4FieldKey.ARTWORK) as? Mp4TagCoverField
            check(storedCover?.data?.contentEquals(cover) == true)
        }
    }

    /** Sample hashes catch damaged chunk offsets, truncated tracks and A/V timestamp changes. */
    private fun mediaFingerprint(file: File, checkCancellation: () -> Unit, sampleBuffer: (Int) -> ByteBuffer): List<String> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val result = ArrayList<String>()
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/") && !mime.startsWith("video/")) continue
                val digest = MessageDigest.getInstance("SHA-256")
                for (key in listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT,
                    MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT)) {
                    if (format.containsKey(key)) {
                        digest.update(key.toByteArray(Charsets.UTF_8))
                        digest.update(ByteBuffer.allocate(4).putInt(format.getInteger(key)).array())
                    }
                }
                for (csd in listOf("csd-0", "csd-1", "csd-2")) {
                    if (format.containsKey(csd)) {
                        format.getByteBuffer(csd)?.duplicate()?.let { digest.update(it) }
                    }
                }
                val configuredSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
                val buffer = sampleBuffer(configuredSize.coerceIn(2 * 1024 * 1024, 32 * 1024 * 1024))
                val sampleHeader = ByteBuffer.allocate(16)
                extractor.selectTrack(index)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                var samples = 0L
                while (extractor.sampleTrackIndex >= 0) {
                    checkCancellation()
                    if (extractor.sampleTrackIndex != index) throw IOException("Unexpected MP4 track")
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    if (size <= 0 || size > buffer.capacity()) throw IOException("Unreadable MP4 sample")
                    sampleHeader.clear()
                    sampleHeader.putLong(extractor.sampleTime).putInt(size)
                        .putInt(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC)
                    digest.update(sampleHeader.array())
                    buffer.position(0)
                    buffer.limit(size)
                    digest.update(buffer)
                    samples++
                    if (!extractor.advance()) break
                }
                extractor.unselectTrack(index)
                if (samples == 0L) throw IOException("Empty MP4 media track")
                result += "$mime:$samples:${digest.digest().joinToString("") { "%02x".format(it) }}"
            }
            return result.sorted()
        } finally {
            extractor.release()
        }
    }
}
