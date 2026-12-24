package code.name.monkey.retromusic.streaming.downloads

import code.name.monkey.retromusic.streaming.StreamingHttpClient
import code.name.monkey.retromusic.streaming.NewPipeDownloader
import code.name.monkey.retromusic.streaming.StreamingUrls
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Properties
import java.util.TimeZone

internal object StreamingDownloadTransfer {
    // Explicit sub-10 MiB ranges avoid the CDN's slow unbounded media responses,
    // while 8 MiB amortizes per-request latency compared with tiny 512 KiB chunks.
    internal const val RANGE_BYTES = 8L * 1024 * 1024
    /** A refreshed URL may resume only the same rendition and a validated representation. */
    suspend fun download(
        url: String,
        target: File,
        identity: String,
        progress: suspend (Long, Long) -> Unit,
        client: OkHttpClient = StreamingHttpClient.audio
    ) = withContext(Dispatchers.IO) { coroutineScope {
        require(StreamingUrls.isAudioUrl(url))
        val manifest = File(target.parentFile, target.name + ".resume")
        val initialState = readState(manifest)?.takeIf { it.identity == identity }
        var state = initialState
        if (initialState?.complete == true && initialState.total > 0 && target.length() == initialState.total) {
            progress(initialState.total, initialState.total)
            return@coroutineScope
        }
        if (initialState == null || initialState.validator == null || target.length() == 0L || target.length() > initialState.total) {
            FileOutputStream(target).use { }
            manifest.delete()
            state = null
        }
        var resets = 0
        var recoveries = 0
        var useRanges = true
        progress(target.length(), state?.total ?: -1L)
        while (true) {
            currentCoroutineContext().ensureActive()
            val offset = target.length()
            val rangeLast = state?.total?.takeIf { it > offset }?.minus(1)
                ?.coerceAtMost(offset + RANGE_BYTES - 1) ?: (offset + RANGE_BYTES - 1)
            val request = Request.Builder().url(url)
                .header("User-Agent", NewPipeDownloader.USER_AGENT)
                .header("Accept-Encoding", "identity").apply {
                if (useRanges) header("Range", "bytes=$offset-$rangeLast")
                if (useRanges && offset > 0) {
                    state?.validator?.let { header("If-Range", it) }
                }
            }.build()
            val call = client.newCall(request)
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            var complete = false
            var interruptedResponse = false
            try {
                call.execute().use { response ->
                    currentCoroutineContext().ensureActive()
                    if (!StreamingUrls.isAudioUrl(response.request.url.toString())) throw IOException("Invalid download redirect")
                    val contentRange = response.header("Content-Range")
                    val totalFromRange = StreamingDownloadFiles.rangeTotal(contentRange)
                    val expectedValidator = state?.validator
                    val actualValidator = if (expectedValidator?.startsWith('"') == true)
                        response.header("ETag") else response.header("Last-Modified")
                    val changed = expectedValidator != null && actualValidator != null && actualValidator != expectedValidator
                    if (offset > 0 && (changed || (response.code == 416 && totalFromRange != offset))) {
                        if (++resets > 1) throw IOException("Download representation changed repeatedly")
                        FileOutputStream(target).use { }
                        manifest.delete()
                        state = null
                        return@use
                    }
                    if (response.code == 416 && offset > 0 && totalFromRange == offset && state?.total == offset) {
                        state = state!!.copy(complete = true)
                        writeState(manifest, state!!)
                        progress(offset, offset)
                        complete = true
                        return@use
                    }
                    if (!response.isSuccessful) throw IOException("Download HTTP " + response.code)
                    val resumed = response.code == 206
                    val rangeEnd = rangeEnd(contentRange)
                    if (resumed && (!useRanges || StreamingDownloadFiles.rangeStart(contentRange) != offset ||
                            rangeEnd == null || rangeEnd > rangeLast)) {
                        throw IOException("Invalid download range")
                    }
                    val body = response.body ?: throw IOException("Empty download response")
                    val contentType = body.contentType()
                    if (contentType?.type == "text" || contentType?.subtype == "json" ||
                        contentType?.subtype == "xml" || contentType?.subtype?.endsWith("+json") == true ||
                        contentType?.subtype?.endsWith("+xml") == true) {
                        throw IOException("Download response contains an error document")
                    }
                    val start = if (resumed) offset else 0L
                    val bodySize = body.contentLength()
                    val total = if (resumed) totalFromRange ?: -1L else bodySize
                    val responseEnd = if (resumed) rangeEnd!! + 1 else total
                    if (resumed && (total <= 0 || responseEnd > total ||
                            (bodySize >= 0 && bodySize != responseEnd - start))) throw IOException("Invalid download range length")
                    if (total > StreamingDownloadFiles.MAX_BYTES || start > StreamingDownloadFiles.MAX_BYTES) {
                        throw StreamingDownloadPermanentException("File exceeds the download limit")
                    }
                    if (resumed && state != null && state!!.total != total) throw IOException("Download length changed")
                    val validator = if (resumed) state?.validator ?: strongValidator(response) else strongValidator(response)
                    if (resumed && responseEnd < total && validator == null) {
                        // Some CDNs support ranges without a strong representation validator.
                        // One complete response is safe; stitching those chunks is not.
                        // Discard the probe before retrying without a Range header.
                        FileOutputStream(target).use { }
                        manifest.delete()
                        state = null
                        useRanges = false
                        progress(0, total)
                        return@use
                    }
                    val spaceNeeded = total.takeIf { it > 0 }?.minus(start) ?: 0L
                    if (target.parentFile!!.usableSpace < spaceNeeded + 16L * 1024 * 1024) {
                        throw StreamingDownloadPermanentException("Not enough storage space", "storage")
                    }
                    // Invalidate old bytes before recording a changed full representation.
                    if (!resumed) FileOutputStream(target).use { }
                    state = TransferState(identity, validator, total, false)
                    writeState(manifest, state!!)
                    var copied = start
                    var lastUpdate = System.nanoTime() - PROGRESS_INTERVAL_NS
                    body.byteStream().use { input -> FileOutputStream(target, resumed).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = try { input.read(buffer) } catch (failure: IOException) {
                                interruptedResponse = true
                                throw failure
                            }
                            if (count < 0) break
                            copied += count
                            if (copied > StreamingDownloadFiles.MAX_BYTES) throw StreamingDownloadPermanentException("File exceeds the download limit")
                            if (responseEnd >= 0 && copied > responseEnd) throw IOException("Download exceeds response range")
                            output.write(buffer, 0, count)
                            val now = System.nanoTime()
                            if (now - lastUpdate >= PROGRESS_INTERVAL_NS) { progress(copied, total); lastUpdate = now }
                        }
                        output.fd.sync()
                    } }
                    if (copied <= start || (responseEnd >= 0 && copied != responseEnd)) {
                        interruptedResponse = true
                        throw IOException("Incomplete download response")
                    }
                    complete = total < 0 || copied == total
                    if (complete) {
                        state = state!!.copy(total = copied, complete = true)
                        writeState(manifest, state!!)
                    }
                    progress(copied, total)
                }
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                // A connection can close after useful bytes arrive. Reopen the same URL
                // immediately with If-Range instead of waiting for WorkManager's backoff
                // and repeating extraction. Never combine unvalidated representations,
                // retry storage failures, or spin on a response that made no progress.
                val retained = target.length()
                val resumable = interruptedResponse && state?.let {
                    it.validator != null && retained > offset && retained <= it.total
                } == true
                if (failure is StreamingDownloadPermanentException || !resumable || ++recoveries > MAX_RECOVERIES) {
                    throw failure
                }
            } finally { cancellation.cancel() }
            if (complete) return@coroutineScope
        }
    } }

    private const val MAX_RECOVERIES = 2
    private const val PROGRESS_INTERVAL_NS = 600_000_000L

    private data class TransferState(val identity: String, val validator: String?, val total: Long, val complete: Boolean)

    private fun readState(file: File): TransferState? = runCatching {
        if (!file.isFile || file.length() > 8192) return null
        val values = Properties().apply { file.inputStream().use { load(it) } }
        TransferState(values.getProperty("identity") ?: return null, values.getProperty("validator"),
            values.getProperty("total")?.toLongOrNull() ?: return null, values.getProperty("complete") == "true")
    }.getOrNull()

    private fun writeState(file: File, state: TransferState) {
        val values = Properties().apply {
            setProperty("identity", state.identity)
            state.validator?.let { setProperty("validator", it) }
            setProperty("total", state.total.toString())
            setProperty("complete", state.complete.toString())
        }
        FileOutputStream(file).use { output -> values.store(output, null); output.fd.sync() }
    }

    private fun rangeEnd(text: String?): Long? = text?.let {
        Regex("bytes \\d+-(\\d+)/(\\d+|\\*)").matchEntire(it.trim())?.groupValues?.get(1)?.toLongOrNull()
    }

    private fun strongValidator(response: Response): String? {
        response.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }?.let { return it }
        val modified = response.header("Last-Modified") ?: return null
        val date = response.header("Date") ?: return null
        fun parse(value: String): Long? = runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
                isLenient = false
            }.parse(value)?.time
        }.getOrNull()
        val modifiedAt = parse(modified) ?: return null
        val responseAt = parse(date) ?: return null
        return modified.takeIf { responseAt - modifiedAt >= 60_000 }
    }
}

internal class StreamingDownloadPermanentException(message: String, val reason: String = "unavailable") : IOException(message)
