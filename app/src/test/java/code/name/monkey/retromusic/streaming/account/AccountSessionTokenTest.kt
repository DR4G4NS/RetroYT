package code.name.monkey.retromusic.streaming.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AccountSessionTokenTest {
    @Test fun simultaneousExpiredRequestsInvalidateAndRenewOnlyOnce() = runTest {
        val mutex = Mutex()
        var token: String? = "ya29.expired"
        var invalidations = 0
        var requests = 0
        val requested = CompletableDeferred<Unit>()
        val granted = CompletableDeferred<Unit>()
        suspend fun renew() = acquireAccountToken(
            mutex, { token }, {}, { token = it },
            request = {
                requests++
                requested.complete(Unit)
                granted.await()
                "ya29.renewed"
            },
            invalidate = { assertEquals("ya29.expired", it); invalidations++ },
            rejectedToken = "ya29.expired"
        )
        val first = async { renew() }
        requested.await()
        val waiting = CompletableDeferred<Unit>()
        val second = async { waiting.complete(Unit); renew() }
        waiting.await()
        granted.complete(Unit)
        assertEquals("ya29.renewed", first.await())
        assertEquals("ya29.renewed", second.await())
        assertEquals(1, invalidations)
        assertEquals(1, requests)
    }

    @Test fun foregroundImportSharesAnInFlightExpiredSessionRenewal() = runTest {
        val mutex = Mutex()
        var token: String? = "ya29.expired"
        val requested = CompletableDeferred<Unit>()
        val granted = CompletableDeferred<Unit>()
        val refresh = async {
            acquireAccountToken(mutex, { token }, {}, { token = it }, request = {
                requested.complete(Unit)
                granted.await()
                "ya29.renewed"
            }, invalidate = {}, rejectedToken = "ya29.expired")
        }
        requested.await()
        val waiting = CompletableDeferred<Unit>()
        val import = async {
            waiting.complete(Unit)
            acquireAccountToken(mutex, { token }, {}, { token = it },
                request = { fail("The import should share the renewed authorization"); "unused" },
                invalidate = { fail("An import must not invalidate a token") })
        }
        waiting.await()
        granted.complete(Unit)
        assertEquals("ya29.renewed", refresh.await())
        assertEquals("ya29.renewed", import.await())
    }

    @Test fun expiredRequestReusesTheReplacementFromAForegroundRefresh() = runTest {
        val mutex = Mutex()
        var token: String? = "ya29.expired"
        val requested = CompletableDeferred<Unit>()
        val granted = CompletableDeferred<Unit>()
        val refresh = async {
            acquireAccountToken(mutex, { token }, {}, { token = it }, request = {
                requested.complete(Unit)
                granted.await()
                "ya29.renewed"
            }, invalidate = { fail("A foreground refresh must not invalidate a token") })
        }
        requested.await()
        val waiting = CompletableDeferred<Unit>()
        val retry = async {
            waiting.complete(Unit)
            acquireAccountToken(mutex, { token }, {}, { token = it },
                request = { fail("The failed request should use the foreground replacement"); "unused" },
                invalidate = { fail("The replacement must not be invalidated") },
                rejectedToken = "ya29.expired")
        }
        waiting.await()
        granted.complete(Unit)
        assertEquals("ya29.renewed", refresh.await())
        assertEquals("ya29.renewed", retry.await())
    }

    @Test fun switchingAccountsDuringConsentDiscardsTheOldResult() = runTest {
        var token: String? = null
        var generation = 1
        val requested = CompletableDeferred<Unit>()
        val granted = CompletableDeferred<Unit>()
        val previous = async {
            acquireAccountToken(Mutex(), { token }, {
                if (generation != 1) throw CancellationException()
            }, { token = it }, request = {
                requested.complete(Unit)
                granted.await()
                "ya29.previous-account"
            }, invalidate = {})
        }
        requested.await()
        generation++
        token = "ya29.current-account"
        granted.complete(Unit)
        try {
            previous.await()
            fail("A previous account must not publish its late consent result")
        } catch (_: CancellationException) { }
        assertEquals("ya29.current-account", token)
    }

    @Test fun disconnectWhileWaitingDoesNotStartAnotherProviderRequest() = runTest {
        val mutex = Mutex(locked = true)
        var connected = true
        val waiting = CompletableDeferred<Unit>()
        val pending = async {
            waiting.complete(Unit)
            acquireAccountToken(mutex, { null }, {
                if (!connected) throw CancellationException()
            }, { fail("Disconnected sessions must not cache a token") },
                request = { fail("Disconnected sessions must not contact the provider"); "unused" },
                invalidate = { fail("Disconnected sessions must not invalidate a token") })
        }
        waiting.await()
        connected = false
        mutex.unlock()
        try {
            pending.await()
            fail("Disconnect must cancel a waiting token operation")
        } catch (_: CancellationException) { }
    }

    @Test fun cancelledConsentReleasesTheProviderForTheNextAttempt() = runTest {
        val mutex = Mutex()
        var token: String? = null
        val requested = CompletableDeferred<Unit>()
        val pending = launch {
            acquireAccountToken(mutex, { token }, {}, { token = it }, request = {
                requested.complete(Unit)
                awaitCancellation()
            }, invalidate = {})
        }
        requested.await()
        pending.cancelAndJoin()
        assertNull(token)
        assertEquals("ya29.next-attempt", acquireAccountToken(
            mutex, { token }, {}, { token = it }, request = { "ya29.next-attempt" }, invalidate = {}))
        assertEquals("ya29.next-attempt", token)
    }

    @Test fun cancelledWaiterNeverTakesOwnershipOfTheActiveRenewal() = runTest {
        val mutex = Mutex()
        var token: String? = "ya29.expired"
        val requested = CompletableDeferred<Unit>()
        val granted = CompletableDeferred<Unit>()
        val active = async {
            acquireAccountToken(mutex, { token }, {}, { token = it }, request = {
                requested.complete(Unit)
                granted.await()
                "ya29.renewed"
            }, invalidate = {}, rejectedToken = "ya29.expired")
        }
        requested.await()
        val waiting = CompletableDeferred<Unit>()
        val cancelled = launch {
            waiting.complete(Unit)
            acquireAccountToken(mutex, { token },
                ensureSession = { fail("A queued request must not own the active renewal") },
                publishToken = { fail("A cancelled waiter must not replace the active token") },
                request = { fail("A cancelled waiter must not contact the provider"); "unused" },
                invalidate = { fail("A cancelled waiter must not invalidate the token") })
        }
        waiting.await()
        cancelled.cancelAndJoin()
        granted.complete(Unit)
        assertEquals("ya29.renewed", active.await())
        assertEquals("ya29.renewed", token)
    }

    @Test fun expiredAndProviderFailuresEndEvenAPreviouslyConnectedSession() {
        assertTrue(accountFailureEndsSession(AccountFailure.SESSION_EXPIRED, hasToken = true))
        assertTrue(accountFailureEndsSession(AccountFailure.PROVIDER, hasToken = true))
        for (failure in listOf(AccountFailure.NETWORK, AccountFailure.TIMEOUT,
            AccountFailure.ACCESS_DENIED, AccountFailure.INVALID_RESPONSE, AccountFailure.CANCELLED)) {
            assertFalse(accountFailureEndsSession(failure, hasToken = true))
        }
        for (failure in AccountFailure.values()) {
            assertTrue(accountFailureEndsSession(failure, hasToken = false))
        }
    }
}
