package code.name.monkey.retromusic.streaming.downloads

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StreamingDownloadTransferTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun segmentedRangesContinueWithoutSpendingWorkerRetries() = runBlocking {
        val target = partial("audio")
        val requests = ArrayList<Request>()
        val client = client { request ->
            requests += request
            when (request.header("Range")) {
                "bytes=3-5" -> response(request, 206, "de", "bytes 3-4/6")
                "bytes=5-5" -> response(request, 206, "f", "bytes 5-5/6")
                else -> throw AssertionError("Unexpected range: " + request.header("Range"))
            }
        }
        StreamingDownloadTransfer.download(REFRESHED, target, "audio", { _, _ -> }, client)
        assertEquals("abcdef", target.readText())
        assertEquals(listOf("bytes=3-5", "bytes=5-5"), requests.map { it.header("Range") })
        assertTrue(requests.all { it.header("If-Range") == "\"version-one\"" })
    }

    @Test fun changedValidatorRestartsInsteadOfAppendingAnotherRepresentation() = runBlocking {
        val target = partial("audio")
        val ranges = ArrayList<String?>()
        val client = client { request ->
            ranges += request.header("Range")
            if (ranges.size == 1) response(request, 206, "xyz", "bytes 3-5/6", "\"version-two\"")
            else response(request, 200, "uvwxyz", validator = "\"version-two\"")
        }
        StreamingDownloadTransfer.download(REFRESHED, target, "audio", { _, _ -> }, client)
        assertEquals("uvwxyz", target.readText())
        assertEquals(listOf("bytes=3-5", "bytes=0-8388607"), ranges)
    }

    @Test fun changedCompanionRenditionNeverReusesPreviousAudioBytes() = runBlocking {
        val target = partial("audio-140")
        val client = client { request ->
            assertEquals("bytes=0-8388607", request.header("Range"))
            assertNull(request.header("If-Range"))
            response(request, 200, "uvwxyz")
        }
        StreamingDownloadTransfer.download(REFRESHED, target, "audio-141", { _, _ -> }, client)
        assertEquals("uvwxyz", target.readText())
    }

    @Test fun serverIgnoringRangeReplacesPartialFile() = runBlocking {
        val target = partial("audio")
        val client = client { request ->
            assertEquals("bytes=3-5", request.header("Range"))
            response(request, 200, "abcdef")
        }
        StreamingDownloadTransfer.download(REFRESHED, target, "audio", { _, _ -> }, client)
        assertEquals("abcdef", target.readText())
    }

    @Test fun unvalidatedInterruptedResponsesRestartSafely() = runBlocking {
        val target = partial("audio", validator = null)
        val client = client { request ->
            assertEquals("bytes=0-8388607", request.header("Range"))
            response(request, 200, "uvwxyz")
        }
        StreamingDownloadTransfer.download(REFRESHED, target, "audio", { _, _ -> }, client)
        assertEquals("uvwxyz", target.readText())
    }

    @Test fun malformedRangeDoesNotAppendResponseBytes() = runBlocking {
        val target = partial("audio")
        val client = client { request -> response(request, 206, "def", "bytes 4-6/7") }
        try {
            StreamingDownloadTransfer.download(REFRESHED, target, "audio", { _, _ -> }, client)
            throw AssertionError("Malformed response should fail")
        } catch (_: IOException) { }
        assertEquals("abc", target.readText())
    }

    @Test fun completeSourceIsRetainedForConversionRetryWithoutAnotherDownload() = runBlocking {
        val target = temporary.newFile("complete.m4a")
        StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> },
            client { request -> response(request, 200, "abcdef", validator = null) })
        var requested = false
        StreamingDownloadTransfer.download(REFRESHED, target, "audio", { _, _ -> },
            client { requested = true; throw AssertionError("Complete source must be reused") })
        assertFalse(requested)
        assertEquals("abcdef", target.readText())
    }

    @Test fun interruptedValidatedResponseResumesImmediatelyWithoutWorkerBackoff() = runBlocking {
        val target = temporary.newFile("interrupted.m4a")
        val requests = ArrayList<Request>()
        val client = client { request ->
            requests += request
            if (requests.size == 1) {
                response(request, 200, "").newBuilder().body(shortBody("abc", 6)).build()
            } else {
                assertEquals("bytes=3-5", request.header("Range"))
                assertEquals("\"version-one\"", request.header("If-Range"))
                response(request, 206, "def", "bytes 3-5/6")
            }
        }
        StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client)
        assertEquals("abcdef", target.readText())
        assertEquals(2, requests.size)
    }

    @Test fun failedConnectionWithoutNewBytesDoesNotLoopOnTheSameUrl() = runBlocking {
        val target = partial("audio")
        var attempts = 0
        val client = client { _ -> attempts++; throw IOException("Connection unavailable") }
        try {
            StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client)
            throw AssertionError("A stalled connection must defer to worker retry")
        } catch (_: IOException) { }
        assertEquals(1, attempts)
        assertEquals("abc", target.readText())
    }

    @Test fun interruptedUnvalidatedResponseDoesNotCombinePartialRepresentations() = runBlocking {
        val target = temporary.newFile("unvalidated.m4a")
        var attempts = 0
        val client = client { request ->
            attempts++
            response(request, 200, "", validator = null).newBuilder().body(shortBody("abc", 6)).build()
        }
        try {
            StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client)
            throw AssertionError("An unvalidated response cannot resume")
        } catch (_: IOException) { }
        assertEquals(1, attempts)
        assertEquals("abc", target.readText())
    }

    @Test fun repeatedInterruptedResponsesHaveABoundedImmediateRetryBudget() = runBlocking {
        val target = temporary.newFile("unstable.m4a")
        var attempts = 0
        val client = client { request ->
            val start = attempts++.toLong()
            response(request, if (start == 0L) 200 else 206, "",
                if (start == 0L) null else "bytes $start-9/10")
                .newBuilder().body(shortBody("x", 10 - start)).build()
        }
        try {
            StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client)
            throw AssertionError("Persistent failures must defer to worker retry")
        } catch (_: IOException) { }
        assertEquals(3, attempts)
        assertEquals("xxx", target.readText())
    }

    @Test fun progressPersistenceFailureDoesNotRetryTheNetwork() = runBlocking {
        val target = temporary.newFile("progress-failure.m4a")
        var attempts = 0
        try {
            StreamingDownloadTransfer.download(URL, target, "audio",
                { done, _ -> if (done > 0) throw IOException("Cannot persist progress") }, client { request ->
                    attempts++
                    response(request, 200, "abcdef")
                })
            throw AssertionError("Progress storage failure must reach the worker")
        } catch (failure: IOException) {
            assertEquals("Cannot persist progress", failure.message)
        }
        assertEquals(1, attempts)
    }

    @Test fun largeRepresentationsUseBoundedRangesRatherThanOneTinyRequestPerChunk() = runBlocking {
        val size = StreamingDownloadTransfer.RANGE_BYTES.toInt() + 91
        val content = ByteArray(size) { index -> (index % 251).toByte() }
        val requests = ArrayList<Request>()
        val target = temporary.newFile("large.m4a")
        StreamingDownloadTransfer.download(URL, target, "large", { _, _ -> }, client { request ->
            requests += request
            val range = request.header("Range")!!.removePrefix("bytes=").split('-')
            val start = range[0].toInt()
            val end = minOf(range[1].toInt(), size - 1)
            response(request, 206, "", "bytes $start-$end/$size").newBuilder()
                .body(content.copyOfRange(start, end + 1).toResponseBody()).build()
        })
        assertEquals(2, requests.size)
        assertEquals("bytes=0-8388607", requests[0].header("Range"))
        assertEquals("bytes=8388608-8388698", requests[1].header("Range"))
        assertTrue(content.contentEquals(target.readBytes()))
    }

    @Test fun oversizedRangeNeverWritesOverRequestedBoundary() = runBlocking {
        val target = partial("audio")
        try {
            StreamingDownloadTransfer.download(REFRESHED, target, "audio", { _, _ -> },
                client { request -> response(request, 206, "defg", "bytes 3-6/7") })
            throw AssertionError("Response beyond the requested range should fail")
        } catch (_: IOException) { }
        assertEquals("abc", target.readText())
    }

    @Test fun unvalidatedPartialResponseFallsBackToOneCompleteResponse() = runBlocking {
        val target = temporary.newFile("no-validator.m4a")
        val requests = ArrayList<Request>()
        StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client { request ->
            requests += request
            if (requests.size == 1) response(request, 206, "old", "bytes 0-2/6", validator = null)
            else {
                assertNull(request.header("Range"))
                assertNull(request.header("If-Range"))
                response(request, 200, "uvwxyz", validator = null)
            }
        })
        assertEquals(2, requests.size)
        assertEquals("uvwxyz", target.readText())
    }

    @Test fun weakEtagCannotBeUsedToCombineChunks() = runBlocking {
        val target = temporary.newFile("weak-validator.m4a")
        var requests = 0
        StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client { request ->
            requests++
            if (requests == 1) response(request, 206, "old", "bytes 0-2/6", validator = "W/\"weak\"")
            else {
                assertNull(request.header("Range"))
                response(request, 200, "uvwxyz", validator = "W/\"weak\"")
            }
        })
        assertEquals("uvwxyz", target.readText())
        assertEquals(2, requests)
    }

    @Test fun serverReturningUnsolicitedPartialResponsesCannotLoopOrPublishAnIncompleteFile() = runBlocking {
        val target = temporary.newFile("broken-ranges.m4a")
        var requests = 0
        try {
            StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client { request ->
                requests++
                response(request, 206, "abc", "bytes 0-2/6", validator = null)
            })
            throw AssertionError("An unsolicited partial response must fail")
        } catch (_: IOException) { }
        assertEquals(2, requests)
        assertEquals(0L, target.length())
    }

    @Test fun errorDocumentsWithSuccessfulStatusNeverOverwriteMediaBytes() = runBlocking {
        for (type in listOf("text/html", "application/json", "application/problem+json", "application/xml")) {
            val target = partial("audio")
            try {
                StreamingDownloadTransfer.download(URL, target, "audio", { _, _ -> }, client { request ->
                    response(request, 200, "").newBuilder()
                        .body("access denied".toResponseBody(type.toMediaType())).build()
                })
                throw AssertionError("An error document must not become a media file")
            } catch (_: IOException) { }
            assertEquals("abc", target.readText())
        }
    }

    private suspend fun partial(identity: String, validator: String? = "\"version-one\""): File {
        val target = temporary.newFile("source-" + temporary.root.listFiles()!!.size + ".m4a")
        val shortBody = shortBody("abc", 6)
        try {
            StreamingDownloadTransfer.download(URL, target, identity, { _, _ -> },
                client { request -> response(request, 200, "", validator = validator).newBuilder().body(shortBody).build() })
            throw AssertionError("Interrupted response should fail")
        } catch (_: IOException) { }
        assertEquals("abc", target.readText())
        return target
    }

    private fun shortBody(text: String, expectedLength: Long) = object : ResponseBody() {
        override fun contentType() = null
        override fun contentLength() = expectedLength
        override fun source(): BufferedSource = Buffer().writeUtf8(text)
    }

    private fun client(answer: (Request) -> Response): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain -> answer(chain.request()) }.build()

    private fun response(request: Request, code: Int, text: String, range: String? = null,
                         validator: String? = "\"version-one\""): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body(text.toResponseBody()).apply {
                range?.let { header("Content-Range", it) }
                validator?.let { header("ETag", it) }
            }.build()

    companion object {
        private const val URL = "https://media.googlevideo.com/videoplayback?signature=old"
        private const val REFRESHED = "https://media.googlevideo.com/videoplayback?signature=new"
    }
}
