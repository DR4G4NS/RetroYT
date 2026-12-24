package code.name.monkey.retromusic.streaming

import okhttp3.Call
import okhttp3.Callback
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Interruptible adapter: cancelling runInterruptible also cancels the actual HTTP call. */
internal class NewPipeDownloader : Downloader() {
    private val client = StreamingHttpClient.extractor

    override fun execute(request: Request): Response {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val remainingMs = deadline.get()?.let { it - System.nanoTime() / 1_000_000L } ?: 30_000L
        if (remainingMs <= 0L) throw SocketTimeoutException("Extractor operation timed out")
        if (!StreamingUrls.isHttps(request.url())) throw IOException("HTTPS required")
        val builder = okhttp3.Request.Builder()
            .url(request.url())
            .header("User-Agent", USER_AGENT)
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }
        val method = request.httpMethod()
        val data = request.dataToSend()
        val body = if (method == "POST" || method == "PUT" || method == "PATCH") {
            (data ?: byteArrayOf()).toRequestBody()
        } else data?.toRequestBody()
        val call = client.newCall(builder.method(method, body).build())
        call.timeout().timeout(minOf(25_000L, remainingMs), TimeUnit.MILLISECONDS)
        val result = AtomicReference<Response>()
        val error = AtomicReference<Exception>()
        val completed = CountDownLatch(1)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                error.set(e)
                completed.countDown()
            }

            override fun onResponse(call: Call, response: okhttp3.Response) {
                try {
                    response.use {
                        if (response.code == 429) {
                            throw ReCaptchaException("YouTube rate limit", request.url())
                        }
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val responseBody = response.body
                        if (responseBody != null && responseBody.contentLength() > MAX_RESPONSE_BYTES) {
                            throw IOException("Extractor response too large")
                        }
                        val source = responseBody?.source()
                        if (source?.request(MAX_RESPONSE_BYTES + 1) == true) {
                            throw IOException("Extractor response too large")
                        }
                        result.set(Response(
                            response.code,
                            response.message,
                            response.headers.toMultimap(),
                            source?.readString(Charsets.UTF_8).orEmpty(),
                            response.request.url.toString()
                        ))
                    }
                } catch (e: Exception) {
                    error.set(e)
                } finally {
                    completed.countDown()
                }
            }
        })
        try {
            if (!completed.await(minOf(30_000L, remainingMs), TimeUnit.MILLISECONDS)) {
                call.cancel()
                throw SocketTimeoutException("Extractor request timed out")
            }
        } catch (e: InterruptedException) {
            call.cancel()
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Extractor request cancelled")
        }
        error.get()?.let { throw it }
        return result.get() ?: throw IOException("Empty extractor response")
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val MAX_RESPONSE_BYTES = 8L * 1024L * 1024L
        private val deadline = ThreadLocal<Long>()

        fun <T> withDeadline(block: () -> T): T = withDeadline(45_000L, block)

        fun <T> withDeadline(timeoutMs: Long, block: () -> T): T {
            val previous = deadline.get()
            deadline.set(minOf(previous ?: Long.MAX_VALUE,
                System.nanoTime() / 1_000_000L + timeoutMs.coerceAtLeast(1L)))
            return try {
                block()
            } finally {
                if (previous == null) deadline.remove() else deadline.set(previous)
            }
        }
    }
}
