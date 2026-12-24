package code.name.monkey.retromusic.streaming.downloads

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.BuildConfig
import code.name.monkey.retromusic.activities.MainActivity
import code.name.monkey.retromusic.streaming.StreamingException
import code.name.monkey.retromusic.streaming.StreamingFailure
import code.name.monkey.retromusic.streaming.StreamingPlaybackService
import code.name.monkey.retromusic.streaming.StreamingRepository
import code.name.monkey.retromusic.streaming.StreamingUrls
import code.name.monkey.retromusic.streaming.lyrics.StreamingLyricsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.context.GlobalContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** WorkManager owns scheduling, network/storage constraints, retries and foreground cancellation. */
class StreamingDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val downloads: StreamingDownloadsRepository by lazy { GlobalContext.get().get() }
    private val streaming: StreamingRepository by lazy { GlobalContext.get().get() }
    private val lyricsRepository: StreamingLyricsRepository by lazy { GlobalContext.get().get() }
    private var stage = "download"
    private var title = "RetroYT"
    private var lastNotificationAt = 0L
    private var lastNotificationStage: String? = null
    private val progressUpdates = StreamingDownloadProgress()
    private val execution = StreamingDownloadExecution()
    private var backgroundNotificationPosted = false
    private val progressLock = Mutex()
    private val rate = StreamingDownloadRate()
    private var transferRate = 0L
    private var transferDone = 0L
    private var transferTotal = -1L

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground(-1)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        var record = downloads.storage.records().firstOrNull { it.workId == id }
            ?: return@withContext Result.failure(workDataOf(StreamingDownloadsRepository.KEY_ERROR to "missing"))
        if (record.cancelled) return@withContext Result.failure()
        title = record.track.title
        val root = File(applicationContext.filesDir, "retroyt-download-jobs")
        val directory = File(root, id.toString())
        record.uri?.let { saved ->
            val exists = runCatching { applicationContext.contentResolver.openFileDescriptor(Uri.parse(saved), "r")?.use { true } }
                .getOrNull() == true
            if (exists) {
                downloads.storage.put(record.copy(finished = true))
                runCatching { StreamingDownloadPublisher(applicationContext).finish(record) }
                if (directory.canonicalFile.parentFile == root.canonicalFile) directory.deleteRecursively()
                return@withContext Result.success(workDataOf(StreamingDownloadsRepository.KEY_URI to saved))
            }
            record = record.copy(uri = null)
            downloads.storage.put(record)
        }
        if (!directory.isDirectory && !directory.mkdirs()) {
            downloads.storage.put(record.copy(finished = true))
            return@withContext Result.failure(workDataOf(StreamingDownloadsRepository.KEY_ERROR to "storage"))
        }
        var cleanStaging = false
        val publisher = StreamingDownloadPublisher(applicationContext)
        try {
            updateNotification(-1)
            // A process can die while copying a pending MediaStore row. Recover that transaction.
            record.pendingUri?.let { pending ->
                runCatching { applicationContext.contentResolver.delete(Uri.parse(pending), null, null) }
                record = record.copy(pendingUri = null)
                downloads.storage.put(record)
            }
            val checkpoint = StreamingDownloadCheckpoint(directory)
            var prepared = checkpoint.prepared()
            if (prepared == null) {
                prepared = execution.runSlice {
                    val formats = streaming.downloadFormats(record.track.id)
                    val format = formats.firstOrNull { it.id == record.choice.sourceFormatId }
                        ?: throw StreamingDownloadPermanentException("Selected rendition is no longer available")
                    // Format extraction already fetched the exact recording's WEB metadata. Use its
                    // largest thumbnail for portable cover tags instead of a small search-list preview.
                    format.thumbnailUrl?.takeIf(StreamingUrls::isHttps)
                        ?.takeIf { it != record.track.thumbnailUrl }?.let { artwork ->
                            record = record.copy(track = record.track.copy(thumbnailUrl = artwork))
                            downloads.storage.put(record)
                        }
                    if (format.audioUrl != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
                        throw StreamingDownloadPermanentException("This Android version cannot safely mux the selected video")
                    }
                    val source = File(directory, "source.${format.extension}")
                    stage = "download"
                    report(0, -1)
                    val audio = format.audioUrl?.let { File(directory, "audio.m4a") }
                    if (audio != null) {
                        val companionId = formats.firstOrNull { !it.hasVideo && it.url == format.audioUrl }?.id
                            ?: MessageDigest.getInstance("SHA-256").digest(format.audioUrl!!.toByteArray(Charsets.UTF_8))
                                .joinToString("") { "%02x".format(it) }
                        val parts = StreamingDownloadParts(2)
                        coroutineScope {
                            listOf(async {
                                StreamingDownloadTransfer.download(format.url, source, "${record.track.id}:${format.id}",
                                    { bytes, total -> reportPart(parts, 0, bytes, total) })
                            }, async {
                                StreamingDownloadTransfer.download(format.audioUrl!!, audio, "${record.track.id}:$companionId",
                                    { bytes, total -> reportPart(parts, 1, bytes, total) })
                            }).awaitAll()
                        }
                    } else StreamingDownloadTransfer.download(format.url, source, "${record.track.id}:${format.id}", ::report)
                    StreamingDownloadCheckpoint.Prepared(source, audio, format.bitrateKbps)
                }
                if (prepared != null) {
                    checkpoint.savePrepared(prepared)
                    // If promotion was denied, conversion needs a fresh scheduler window.
                    // Promoted workers can start its independent budget immediately.
                    if (!execution.foregroundAllowed) return@withContext Result.retry()
                } else {
                    if (StreamingDownloadExecution.canRetryCheckpoint(runAttemptCount)) return@withContext Result.retry()
                    cleanStaging = true
                    downloads.storage.put(record.copy(finished = true))
                    return@withContext Result.failure(workDataOf(StreamingDownloadsRepository.KEY_ERROR to "timeout"))
                }
            }
            val ready = requireNotNull(prepared)
            val source = ready.source
            val audio = ready.audio
            val outcome = execution.runConversion {
                val target = checkpoint.converted() ?: if (record.choice.isMp3) {
                    stage = "encode"
                    report(0, -1)
                    File(directory, "result.mp3").also { output ->
                        StreamingMp3Encoder.encode(source, output, record.choice.mp3BitrateKbps, ::report,
                            engine = record.mp3Engine)
                    }
                } else if (record.choice.isVideo && audio != null) {
                    stage = "mux"
                    report(0, -1)
                    File(directory, "result.mp4").also { output -> StreamingVideoMuxer.mux(source, audio, output, ::report) }
                } else File(directory, "result.${source.extension}").also { copyMedia(source, it) }
                checkpoint.saveConverted(target)
                currentCoroutineContext().ensureActive()
                stage = "metadata"
                report(0, -1)
                val lyrics = optional { lyricsRepository.lyrics(record.track) }
                val lyricsText = StreamingDownloadMetadata.lyricsText(record.track, lyrics)
                val cover = optional { StreamingDownloadMetadata.artwork(record.track.thumbnailUrl, File(directory, "cover.jpg")) }
                val embedded = StreamingDownloadMetadata.embed(target, record.track, cover, lyricsText)
                val lyricsFile = lyricsText?.let { text -> File(directory, "lyrics.lrc").also { it.writeText(text) } }
                checkpoint.saveConverted(target)
                record = record.copy(sourceBitrateKbps = ready.bitrateKbps, embeddedMetadata = embedded)
                downloads.storage.put(record)
                stage = "publish"
                report(0, -1)
                val uri = publisher.publish(record, target) { pending ->
                    record = record.copy(pendingUri = pending)
                    downloads.storage.put(record)
                    runCatching { StreamingOfflineMetadata.save(applicationContext, pending, cover, lyricsFile, record.track.id) }
                }
                // Commit the primary media immediately; metadata failures never duplicate a saved song.
                record = record.copy(uri = uri, pendingUri = null)
                downloads.storage.put(record)
                runCatching { publisher.finish(record) }
                optional { StreamingOfflineMetadata.save(applicationContext, uri, cover, lyricsFile, record.track.id) }
                val stem = StreamingDownloadFiles.filename(record.track, record.choice).substringBeforeLast('.')
                val artworkUri = cover?.let { optional { publisher.sidecar("$stem.jpg", "image/jpeg", it) } }
                val lyricsUri = lyricsFile?.let { optional { publisher.sidecar("$stem.lrc", "text/plain", it) } }
                record = record.copy(artworkUri = artworkUri, lyricsUri = lyricsUri, finished = true)
                downloads.storage.put(record)
                cleanStaging = true
                report(100, 100)
                Result.success(workDataOf(StreamingDownloadsRepository.KEY_URI to uri))
            }
            if (outcome != null) outcome else {
                currentCoroutineContext().ensureActive()
                val saved = record.uri
                when {
                    saved != null -> {
                        downloads.storage.put(record.copy(finished = true))
                        runCatching { publisher.finish(record) }
                        cleanStaging = true
                        Result.success(workDataOf(StreamingDownloadsRepository.KEY_URI to saved))
                    }
                    StreamingDownloadExecution.canRetryCheckpoint(runAttemptCount) -> Result.retry()
                    else -> {
                        cleanStaging = true
                        downloads.storage.put(record.copy(finished = true))
                        Result.failure(workDataOf(StreamingDownloadsRepository.KEY_ERROR to "timeout"))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (BuildConfig.DEBUG) {
                val message = failure.message.orEmpty().replace(Regex("https?://\\S+"), "[media URL]")
                Log.w("RetroYTDownload", "$stage failed (${failure.javaClass.simpleName}): $message")
            }
            val retryable = failure is IOException && failure !is StreamingDownloadPermanentException &&
                (failure !is StreamingException || failure.failure in setOf(StreamingFailure.NETWORK, StreamingFailure.SERVICE))
            if (retryable && StreamingDownloadExecution.canRetryNetwork(runAttemptCount) && record.uri == null) Result.retry()
            else {
                cleanStaging = true
                downloads.storage.put(record.copy(finished = true))
                val error = when {
                    failure is StreamingDownloadPermanentException -> failure.reason
                    stage == "encode" || stage == "mux" -> "conversion"
                    stage == "publish" -> "storage"
                    else -> "network"
                }
                Result.failure(workDataOf(StreamingDownloadsRepository.KEY_ERROR to error))
            }
        } finally {
            if (backgroundNotificationPosted) runCatching {
                notificationManager().cancel(notificationId())
            }
            val stoppedByUser = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                stopReason in setOf(WorkInfo.STOP_REASON_CANCELLED_BY_APP, WorkInfo.STOP_REASON_USER)
            } else runCatching {
                WorkManager.getInstance(applicationContext).getWorkInfoById(id).get(5, TimeUnit.SECONDS)?.state == WorkInfo.State.CANCELLED
            }.getOrDefault(false)
            val cancelledByUser = stoppedByUser ||
                runCatching { downloads.storage.records().firstOrNull { it.workId == id }?.cancelled == true }.getOrDefault(false)
            if (cancelledByUser) runCatching {
                // Notification cancellation bypasses the repository's cancel method.
                downloads.storage.records().firstOrNull { it.workId == id }?.let { latest ->
                    downloads.storage.put(latest.copy(cancelled = true, finished = true))
                    publisher.abort(latest)
                }
            }
            // Keep range-resumable source bytes when constraints stop the worker or it retries.
            if (cleanStaging || cancelledByUser) {
                if (directory.canonicalFile.parentFile == root.canonicalFile) directory.deleteRecursively()
            }
        }
    }

    private suspend fun reportPart(parts: StreamingDownloadParts, part: Int, done: Long, total: Long) = progressLock.withLock {
        val combined = parts.update(part, done, total)
        if (combined.second > StreamingDownloadFiles.MAX_BYTES) {
            throw StreamingDownloadPermanentException("File exceeds the download limit")
        }
        reportProgress(combined.first, combined.second)
    }

    private suspend fun report(done: Long, total: Long) = progressLock.withLock { reportProgress(done, total) }

    private suspend fun reportProgress(done: Long, total: Long) {
        currentCoroutineContext().ensureActive()
        val percent = if (total > 0) ((done.toDouble() / total) * 100).toInt().coerceIn(0, 100) else -1
        val nowNanos = System.nanoTime()
        val transfer = stage == "download" || stage == "audio"
        if (!progressUpdates.shouldPublish(stage, percent, nowNanos, done.takeIf { transfer })) return
        if (done == 0L && total < 0) rate.reset()
        transferRate = if (transfer && (done > 0 || total >= 0)) rate.update(stage, done, nowNanos) else 0L
        transferDone = if (transfer) done else 0L
        transferTotal = if (transfer) total else -1L
        setProgress(workDataOf(StreamingDownloadsRepository.KEY_PERCENT to percent,
            StreamingDownloadsRepository.KEY_STAGE to stage,
            StreamingDownloadsRepository.KEY_BYTES to transferDone,
            StreamingDownloadsRepository.KEY_TOTAL_BYTES to transferTotal,
            StreamingDownloadsRepository.KEY_BYTES_PER_SECOND to transferRate))
        val now = nowNanos
        if (stage != lastNotificationStage || now - lastNotificationAt >= 1_000_000_000L || percent == 100) {
            updateNotification(percent)
            lastNotificationAt = now
            lastNotificationStage = stage
        }
    }

    private suspend fun updateNotification(percent: Int) {
        val info = foreground(percent)
        val wasForegroundAllowed = execution.foregroundAllowed
        execution.updateNotification({ setForeground(info) }) {
            if (wasForegroundAllowed && BuildConfig.DEBUG) {
                Log.i("RetroYTDownload", "Foreground promotion unavailable; continuing a bounded scheduled download")
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                try {
                    notificationManager().notify(info.notificationId, info.notification)
                    backgroundNotificationPosted = true
                } catch (_: SecurityException) {
                    // Notification permission can change while a scheduled job is running.
                }
            }
        }
    }

    private fun notificationManager() = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun notificationId() = (id.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)

    private suspend fun copyMedia(source: File, target: File) {
        if (target.parentFile!!.usableSpace < source.length() + 16L * 1024 * 1024) {
            throw StreamingDownloadPermanentException("Not enough storage space", "storage")
        }
        source.inputStream().use { input -> target.outputStream().use { output ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        } }
    }

    private suspend fun <T> optional(action: suspend () -> T): T? = try { action() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }

    private fun foreground(percent: Int): ForegroundInfo {
        val manager = notificationManager()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, applicationContext.getString(R.string.streaming_download_channel), NotificationManager.IMPORTANCE_LOW))
        val contentIntent = PendingIntent.getActivity(applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).putExtra(StreamingPlaybackService.OPEN_STREAMING, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stageText = applicationContext.getString(stageString(stage))
        val status = if (percent >= 0) applicationContext.getString(R.string.streaming_download_progress, stageText, percent) else stageText
        val speed = transferRate.takeIf { it > 0 }?.let {
            applicationContext.getString(R.string.streaming_download_rate, android.text.format.Formatter.formatShortFileSize(applicationContext, it))
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(listOfNotNull(status, speed).joinToString(" · "))
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .addAction(0, applicationContext.getString(android.R.string.cancel),
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        val notificationId = notificationId()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(notificationId, notification)
    }

    companion object {
        private const val CHANNEL = "retroyt-downloads"
        internal fun stageString(stage: String?): Int = when (stage) {
            "audio" -> R.string.streaming_download_downloading_audio
            "encode" -> R.string.streaming_download_encoding
            "mux" -> R.string.streaming_download_muxing
            "metadata" -> R.string.streaming_download_metadata
            "publish" -> R.string.streaming_download_publishing
            else -> R.string.streaming_download_downloading
        }
    }
}
