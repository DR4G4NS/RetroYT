package code.name.monkey.retromusic.streaming.downloads

import android.util.AtomicFile
import code.name.monkey.retromusic.streaming.StreamingTrack
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.util.UUID

/** Small durable manifest, serialized independently from WorkManager's scheduling database. */
internal class StreamingDownloadStorage(private val path: File,
                                       private val bytesStorage: StreamingDownloadManifestBytes = AndroidStreamingDownloadManifestBytes(path)) {
    private val gson = Gson()

    fun records(): List<StreamingDownloadRecord> = StreamingDownloadFileLocks.withLock(path) { read() }

    fun put(record: StreamingDownloadRecord) = StreamingDownloadFileLocks.withLock(path) {
        val current = read()
        val previous = current.firstOrNull { it.workId == record.workId }
        // A worker can finish an IO callback after cancellation was persisted by the UI.
        // That stale snapshot must never make the same job active again after restart.
        val merged = if (previous?.cancelled == true) record.copy(cancelled = true, finished = true) else record
        writeRecords(current.filterNot { it.workId == record.workId } + merged)
    }

    fun cancel(id: UUID): StreamingDownloadRecord? = StreamingDownloadFileLocks.withLock(path) {
        val current = read()
        val record = current.firstOrNull { it.workId == id } ?: return@withLock null
        val cancelled = record.copy(cancelled = true, finished = true)
        writeRecords(current.filterNot { it.workId == id } + cancelled)
        cancelled
    }

    fun markFinished(id: UUID) = StreamingDownloadFileLocks.withLock(path) {
        val current = read()
        val record = current.firstOrNull { it.workId == id } ?: return@withLock
        writeRecords(current.filterNot { it.workId == id } + record.copy(finished = true))
    }

    private fun writeRecords(values: List<StreamingDownloadRecord>) {
        val records = values
            .sortedByDescending { it.createdAt }
        // Never discard active jobs when trimming completed history.
        fun active(record: StreamingDownloadRecord) = record.uri == null && !record.finished && !record.cancelled
        val retained = records.filter(::active) + records.filterNot(::active).take(500)
        val json = JsonArray()
        retained.forEach { json.add(encode(it)) }
        val bytes = gson.toJson(json).toByteArray(Charsets.UTF_8)
        if (bytes.size > 4 * 1024 * 1024) throw IOException("Download manifest is too large")
        bytesStorage.write(bytes)
    }

    private fun read(): List<StreamingDownloadRecord> {
        val bytes = bytesStorage.read() ?: return emptyList()
        if (bytes.size > 4 * 1024 * 1024) throw IOException("Download manifest is too large")
        val array = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonArray
        return array.mapNotNull { value ->
            runCatching { decode(value.asJsonObject) }.getOrNull()
        }
    }

    private fun encode(record: StreamingDownloadRecord) = JsonObject().apply {
        addProperty("id", record.workId.toString())
        addProperty("videoId", record.track.id)
        addProperty("title", record.track.title.take(512))
        addProperty("artist", record.track.artist.take(512))
        addProperty("duration", record.track.durationMs)
        addProperty("thumbnail", record.track.thumbnailUrl)
        addProperty("choice", record.choice.id)
        addProperty("source", record.choice.sourceFormatId)
        addProperty("mime", record.choice.mimeType)
        addProperty("extension", record.choice.extension)
        addProperty("bitrate", record.choice.bitrateKbps)
        addProperty("height", record.choice.height)
        addProperty("fps", record.choice.fps)
        addProperty("video", record.choice.isVideo)
        addProperty("mp3", record.choice.mp3BitrateKbps)
        addProperty("created", record.createdAt)
        addProperty("wifi", record.wifiOnly)
        addProperty("uri", record.uri)
        addProperty("pending", record.pendingUri)
        addProperty("artwork", record.artworkUri)
        addProperty("lyrics", record.lyricsUri)
        addProperty("sourceBitrate", record.sourceBitrateKbps)
        addProperty("embedded", record.embeddedMetadata)
        addProperty("cancelled", record.cancelled)
        addProperty("finished", record.finished)
        addProperty("directory", record.relativePath)
        addProperty("mp3Engine", record.mp3Engine.name)
    }

    private fun decode(json: JsonObject): StreamingDownloadRecord {
        fun nullable(key: String) = json.get(key)?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotEmpty() }
        fun string(key: String) = json.get(key)?.takeUnless { it.isJsonNull }?.asString
            ?: throw IOException("Missing download field")
        fun number(key: String) = runCatching { json.get(key)?.takeUnless { it.isJsonNull }?.asLong }.getOrNull() ?: 0L
        fun flag(key: String) = runCatching { json.get(key)?.takeUnless { it.isJsonNull }?.asBoolean }.getOrNull() ?: false
        return StreamingDownloadRecord(
            UUID.fromString(string("id")),
            StreamingTrack(string("videoId"), string("title"), string("artist"), number("duration"), nullable("thumbnail")),
            StreamingDownloadChoice(string("choice"), string("source"), string("mime"), string("extension"),
                number("bitrate").toInt(), number("height").toInt(), flag("video"), number("mp3").toInt(), number("fps").toInt()),
            json.get("created")?.asLong ?: throw IOException("Missing download date"), flag("wifi"), nullable("uri"), nullable("pending"),
            nullable("artwork"), nullable("lyrics"), number("sourceBitrate").toInt(), flag("embedded"),
            flag("cancelled"), flag("finished"), nullable("directory"), StreamingMp3Engine.fromName(nullable("mp3Engine"))
        )
    }
}

internal interface StreamingDownloadManifestBytes {
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
}

/** Tests substitute only the platform transaction; manifest merging and locking stay real. */
private class AndroidStreamingDownloadManifestBytes(file: File) : StreamingDownloadManifestBytes {
    private val atomic = AtomicFile(file)
    override fun read(): ByteArray? = try { atomic.openRead().use { it.readBytes() } }
        catch (_: java.io.FileNotFoundException) { null }

    override fun write(bytes: ByteArray) {
        val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) }
        catch (failure: Exception) { atomic.failWrite(output); throw failure }
    }
}
