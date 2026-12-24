package code.name.monkey.retromusic.streaming.downloads

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.net.Uri
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.OneTimeWorkRequest
import code.name.monkey.retromusic.streaming.StreamingRepository
import code.name.monkey.retromusic.streaming.StreamingSettings
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.StreamingUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class StreamingDownloadsRepository(context: Context, private val streaming: StreamingRepository,
                                   private val settings: StreamingSettings) {
    private val context = context.applicationContext
    private val manager = WorkManager.getInstance(this.context)
    private val enqueueLock = Mutex()
    internal val storage = StreamingDownloadStorage(File(this.context.filesDir, "retroyt-downloads.json"))
    val work = manager.getWorkInfosByTagLiveData(WORK_TAG)

    suspend fun options(track: StreamingTrack): List<StreamingDownloadChoice> {
        val formats = streaming.downloadFormats(track.id)
        val native = selectStreamingDownloadFormats(formats.filter {
            it.audioUrl == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1
        }).map { format ->
            StreamingDownloadChoice(format.id, format.id, format.mimeType, format.extension,
                format.bitrateKbps, format.height, format.hasVideo, fps = format.fps.coerceAtLeast(0))
        }
        // Android decodes the highest available source, then LAME encodes genuine MP3 frames.
        val source = formats.filter { !it.hasVideo && it.hasAudio }
            .maxByOrNull { it.bitrateKbps }
        val mp3 = source?.let { audio -> StreamingDownloadFiles.mp3Bitrates.map { bitrate ->
            StreamingDownloadChoice("mp3-$bitrate", audio.id, "audio/mpeg", "mp3",
                audio.bitrateKbps, mp3BitrateKbps = bitrate)
        } }.orEmpty()
        return native + mp3
    }

    suspend fun enqueue(track: StreamingTrack, choice: StreamingDownloadChoice, wifiOnly: Boolean,
                        mp3Engine: StreamingMp3Engine = settings.mp3Engine.value): UUID =
        withContext(Dispatchers.IO) { enqueueLock.withLock {
            require(StreamingUrls.isVideoId(track.id))
            require(choice.sourceFormatId.length in 1..128)
            StreamingDownloadFiles.filename(track, choice)
            reconcileLocked()
            val uniqueName = workName(track.id, choice, mp3Engine)
            // Also find legacy work names so an update never duplicates an active job.
            val activeIds = manager.getWorkInfosByTag(WORK_TAG).get(15, TimeUnit.SECONDS)
                .filterNot { it.state.isFinished }.mapTo(HashSet()) { it.id }
            storage.records().firstOrNull {
                it.workId in activeIds && sameRendition(it, track.id, choice, mp3Engine)
            }?.let { return@withLock it.workId }
            manager.getWorkInfosForUniqueWork(uniqueName).get(15, TimeUnit.SECONDS)
                .firstOrNull { !it.state.isFinished }?.let { return@withLock it.id }
            // Repeated taps after completion should open the existing download, not
            // spend data and create another numbered copy. Deleted files remain retryable.
            storage.records().filter {
                it.track.id == track.id && it.choice.id == choice.id && it.uri != null &&
                    (!choice.isMp3 || it.mp3Engine == mp3Engine)
            }.firstOrNull { saved ->
                runCatching {
                    context.contentResolver.openFileDescriptor(Uri.parse(saved.uri), "r")?.use { true } == true
                }.getOrDefault(false)
            }?.let { return@withLock it.workId }
            val request = request(UUID.randomUUID(), wifiOnly)
            val record = StreamingDownloadRecord(request.id, track, choice, System.currentTimeMillis(), wifiOnly,
                relativePath = StreamingDownloadFiles.RELATIVE_PATH, mp3Engine = mp3Engine)
            storage.put(record)
            // KEEP avoids two simultaneous jobs writing the same track/rendition.
            manager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.KEEP, request).result.get(15, TimeUnit.SECONDS)
            request.id
        } }

    suspend fun cancel(id: UUID) = withContext(Dispatchers.IO) {
        val record = storage.cancel(id)
        manager.cancelWorkById(id).result.get(15, TimeUnit.SECONDS)
        record?.let { StreamingDownloadPublisher(context).abort(it) }
    }

    suspend fun records(): List<StreamingDownloadRecord> = withContext(Dispatchers.IO) {
        enqueueLock.withLock { reconcileLocked(); storage.records() }
    }

    /** Complete the manifest/WorkManager transaction after a process died between its two writes. */
    private fun reconcileLocked() {
        val records = storage.records()
        val infos = manager.getWorkInfosByTag(WORK_TAG).get(15, TimeUnit.SECONDS).associateBy { it.id }
        val byId = records.associateBy { it.workId }
        infos.values.filter { !it.state.isFinished && it.id !in byId }.forEach {
            manager.cancelWorkById(it.id).result.get(15, TimeUnit.SECONDS)
        }
        records.forEach { record ->
            val info = infos[record.workId]
            when {
                record.cancelled && info?.state?.isFinished == false ->
                    manager.cancelWorkById(record.workId).result.get(15, TimeUnit.SECONDS)
                info?.state == WorkInfo.State.CANCELLED && !record.cancelled -> {
                    val cancelled = storage.cancel(record.workId)
                    cancelled?.let { StreamingDownloadPublisher(context).abort(it) }
                }
                info?.state?.isFinished == true && !record.finished ->
                    storage.markFinished(record.workId)
                info == null && !record.finished && !record.cancelled && record.uri == null -> {
                    // Reuse the ID: range checkpoints live in that job's private directory.
                    manager.enqueueUniqueWork(workName(record.track.id, record.choice, record.mp3Engine),
                        ExistingWorkPolicy.KEEP, request(record.workId, record.wifiOnly)).result.get(15, TimeUnit.SECONDS)
                }
            }
        }
    }

    private fun request(id: UUID, wifiOnly: Boolean): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<StreamingDownloadWorker>().setId(id)
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(WORK_TAG).keepResultsForAtLeast(30, TimeUnit.DAYS).build()

    suspend fun localVideos(): List<StreamingLocalVideo> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION)
        context.contentResolver.query(collection, projection, null, null,
            "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { cursor ->
            val result = ArrayList<StreamingLocalVideo>()
            while (cursor.moveToNext()) {
                result += StreamingLocalVideo(ContentUris.withAppendedId(collection, cursor.getLong(0)).toString(),
                    cursor.getString(1)?.takeIf { it.isNotBlank() } ?: cursor.getString(2).orEmpty(),
                    cursor.getLong(3).coerceAtLeast(0))
            }
            result
        }.orEmpty()
    }

    internal suspend fun retry(record: StreamingDownloadRecord): UUID =
        enqueue(record.track, record.choice, record.wifiOnly, record.mp3Engine)

    companion object {
        internal fun workName(trackId: String, choice: StreamingDownloadChoice, engine: StreamingMp3Engine) =
            "$WORK_TAG-$trackId-${choice.id}" + if (choice.isMp3) "-${engine.name}" else ""

        private fun sameRendition(record: StreamingDownloadRecord, trackId: String,
                                 choice: StreamingDownloadChoice, engine: StreamingMp3Engine) =
            record.track.id == trackId && record.choice.id == choice.id &&
                (!choice.isMp3 || record.mp3Engine == engine)

        internal const val WORK_TAG = "retroyt-download"
        internal const val KEY_JOB_ID = "job"
        internal const val KEY_PERCENT = "percent"
        internal const val KEY_STAGE = "stage"
        internal const val KEY_BYTES = "bytes"
        internal const val KEY_TOTAL_BYTES = "totalBytes"
        internal const val KEY_BYTES_PER_SECOND = "bytesPerSecond"
        internal const val KEY_URI = "uri"
        internal const val KEY_ERROR = "error"
    }
}
