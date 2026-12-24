package code.name.monkey.retromusic.streaming.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class AccountProjectedRequestTest {
    private val url = "https://music.youtube.com/youtubei/v1/browse?alt=json&fields=contents&continuation=cursor".toHttpUrl()

    @Test fun rejectedSelectionRetriesWithoutFieldsAndPreservesCursor() = runBlocking {
        val seen = mutableListOf<okhttp3.HttpUrl>()
        val result = AccountProjectedRequests().request(url) {
            seen.add(it)
            if (seen.size == 1) throw AccountAccessException(AccountFailure.INVALID_RESPONSE, rejectedProjection = true)
            "library"
        }
        assertEquals("library", result)
        assertEquals(2, seen.size)
        assertNull(seen.last().queryParameter("fields"))
        assertEquals("cursor", seen.last().queryParameter("continuation"))
        assertEquals("json", seen.last().queryParameter("alt"))
    }

    @Test fun unprojectedFailureDoesNotLoop() = runBlocking {
        var calls = 0
        try {
            AccountProjectedRequests().request(url) {
                calls++
                throw AccountAccessException(AccountFailure.INVALID_RESPONSE, rejectedProjection = true)
            }
            fail("Expected the second failure")
        } catch (_: AccountAccessException) { }
        assertEquals(2, calls)
    }

    @Test fun authAndNetworkFailuresDoNotRetryAsProjectionErrors() = runBlocking {
        for (kind in listOf(AccountFailure.SESSION_EXPIRED, AccountFailure.ACCESS_DENIED, AccountFailure.NETWORK)) {
            var calls = 0
            try {
                AccountProjectedRequests().request(url) { calls++; throw AccountAccessException(kind) }
                fail("Expected $kind")
            } catch (error: AccountAccessException) { assertEquals(kind, error.failure) }
            assertEquals(1, calls)
        }
    }

    @Test fun cancellationIsPropagatedWithoutAnotherAccountRequest() = runBlocking {
        var calls = 0
        try {
            AccountProjectedRequests().request(url) { calls++; throw CancellationException("Cancelled") }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(1, calls)
    }

    @Test fun subsequentPagesSkipRejectedProjectionButOtherSelectionsRemainIndependent() = runBlocking {
        val client = AccountProjectedRequests()
        val seen = mutableListOf<okhttp3.HttpUrl>()
        client.request(url) {
            seen.add(it)
            if (it.queryParameter("fields") != null) {
                throw AccountAccessException(AccountFailure.INVALID_RESPONSE, rejectedProjection = true)
            }
            "first"
        }
        val next = url.newBuilder().setQueryParameter("continuation", "next").build()
        client.request(next) { seen.add(it); "second" }
        assertEquals(3, seen.size)
        assertNull(seen.last().queryParameter("fields"))
        assertEquals("next", seen.last().queryParameter("continuation"))
        client.request(url.newBuilder().setQueryParameter("fields", "tracks").build()) {
            assertEquals("tracks", it.queryParameter("fields"))
            "other"
        }
        Unit
    }
}
