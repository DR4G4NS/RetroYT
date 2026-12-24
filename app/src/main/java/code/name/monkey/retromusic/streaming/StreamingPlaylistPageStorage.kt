package code.name.monkey.retromusic.streaming

import java.io.File
import java.io.IOException

/** Independent bounded pages keep a large imported playlist out of the main library snapshot. */
internal interface StreamingPlaylistPageStorage {
    fun read(playlistId: String, page: Int): List<StreamingTrack>
    fun write(playlistId: String, page: Int, tracks: List<StreamingTrack>)
    fun delete(playlistId: String)
}

internal class FileStreamingPlaylistPageStorage(private val directory: File) : StreamingPlaylistPageStorage {
    private val idPattern = Regex("[A-Za-z0-9_-]{1,80}")

    private fun pageFile(id: String, page: Int): File {
        require(idPattern.matches(id) && page in 0 until StreamingLibraryLimits.IMPORT_PAGE_FILES)
        return File(File(directory, id), "$page.json")
    }

    override fun read(playlistId: String, page: Int): List<StreamingTrack> {
        val encoded = AtomicStreamingLibraryStorage(pageFile(playlistId, page)).read()
            ?: throw IOException("Missing imported playlist page")
        return StreamingLibraryCodec.decodeTrackPage(encoded)
    }

    override fun write(playlistId: String, page: Int, tracks: List<StreamingTrack>) {
        require(tracks.size <= StreamingLibraryLimits.IMPORT_PAGE_TRACKS)
        AtomicStreamingLibraryStorage(pageFile(playlistId, page)).write(StreamingLibraryCodec.encodeTrackPage(tracks))
    }

    override fun delete(playlistId: String) {
        require(idPattern.matches(playlistId))
        val child = File(directory, playlistId)
        child.listFiles()?.forEach { file ->
            if (file.isFile && file.name.matches(Regex("[0-9]+\\.json(?:\\.new|\\.bak|\\.previous|\\.corrupt--?[0-9]+)?"))) file.delete()
        }
        child.delete()
    }
}

/** Used only when the repository is constructed with an in-memory storage in unit tests. */
internal class MemoryStreamingPlaylistPageStorage : StreamingPlaylistPageStorage {
    private val pages = HashMap<Pair<String, Int>, List<StreamingTrack>>()
    override fun read(playlistId: String, page: Int): List<StreamingTrack> =
        pages[playlistId to page] ?: throw IOException("Missing imported playlist page")
    override fun write(playlistId: String, page: Int, tracks: List<StreamingTrack>) {
        pages[playlistId to page] = tracks.toList()
    }
    override fun delete(playlistId: String) {
        pages.keys.removeAll { it.first == playlistId }
    }
}
