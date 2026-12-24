package code.name.monkey.retromusic.streaming.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AccountForegroundRefreshTest {
    @Test fun providerConsentReturnKeepsItsRestoreAndObtainsTheGrantedToken() = runTest {
        val consent = CompletableDeferred<Unit>()
        var requests = 0
        var token: String? = null
        val original = resumeAccountRefresh(this, null) {
            token = requestAccountToken(
                request = {
                    requests++
                    if (requests == 1) AccountTokenResponse(authorization = "consent")
                    else AccountTokenResponse(token = "ya29.granted")
                },
                authorize = { consent.await() }
            )
        }
        runCurrent()
        assertTrue(original.isActive)
        val resumed = resumeAccountRefresh(this, original) { fail("Restore must not start twice") }
        assertSame(original, resumed)
        consent.complete(Unit)
        original.join()
        assertEquals("ya29.granted", token)
        assertEquals(2, requests)
    }

    @Test fun repeatedForegroundCallbacksDoNotDuplicateTheProviderRequest() = runTest {
        var started = 0
        val original = resumeAccountRefresh(this, null) { started++; awaitCancellation() }
        runCurrent()
        repeat(3) {
            assertSame(original, resumeAccountRefresh(this, original) { started++ })
        }
        runCurrent()
        assertEquals(1, started)
        original.cancelAndJoin()
    }

    @Test fun completedRequestCanCheckTheProviderAgainAfterUserChangesItsSettings() = runTest {
        var checks = 0
        val original = resumeAccountRefresh(this, null) { checks++ }
        original.join()
        val resumed = resumeAccountRefresh(this, original) { checks++ }
        assertNotSame(original, resumed)
        resumed.join()
        assertEquals(2, checks)
    }

    @Test fun dialogDestructionCancelsThePendingConsent() = runTest {
        var cancelled = false
        val request = resumeAccountRefresh(this, null) {
            try { awaitCancellation() } finally { cancelled = true }
        }
        runCurrent()
        request.cancelAndJoin()
        assertTrue(cancelled)
    }
}
