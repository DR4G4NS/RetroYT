package code.name.monkey.retromusic.streaming.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AccountTokenFlowTest {
    @Test fun bodyIoErrorsKeepNetworkClassification() {
        assertEquals(AccountFailure.NETWORK, accountLibraryReadFailure(java.io.IOException("private read detail")))
        assertEquals(AccountFailure.INVALID_RESPONSE, accountLibraryReadFailure(AccountAccessException(AccountFailure.INVALID_RESPONSE)))
        assertEquals(AccountFailure.SESSION_EXPIRED, accountLibraryReadFailure(AccountAccessException(AccountFailure.SESSION_EXPIRED)))
        assertEquals(AccountFailure.INVALID_RESPONSE, accountLibraryReadFailure(com.google.gson.JsonParseException("private body")))
    }

    @Test fun libraryExceptionDiagnosticsUseFixedCategories() {
        assertEquals("ACCOUNT", accountLibraryExceptionKind(AccountAccessException(AccountFailure.INVALID_RESPONSE)))
        assertEquals("SOCKET_TIMEOUT", accountLibraryExceptionKind(java.net.SocketTimeoutException("private secret")))
        assertEquals("JSON", accountLibraryExceptionKind(com.google.gson.JsonParseException("private secret")))
        assertEquals("OTHER", accountLibraryExceptionKind(Exception("private@example.com")))
    }

    @Test fun libraryShapeDiagnosticsContainSchemaPathsButNoPrivateValues() {
        val shape = accountLibraryResponseShape("""{"contents":{"musicGridRenderer":{"items":[
            {"musicTwoRowItemRenderer":{"title":"private title","account":"private@example.com","token":"secret-token"}}
        ]}}}""")
        assertTrue(shape.contains("json=true,object=true"))
        assertTrue(shape.contains("contents.musicGridRenderer.items[].musicTwoRowItemRenderer"))
        for (value in listOf("private title", "private@example.com", "secret-token")) assertFalse(shape.contains(value))
        assertTrue(accountLibraryResponseShape(")]}'\n{\"contents\":{\"gridRenderer\":{\"items\":[]}}}").contains("xssi=true"))
        assertTrue(accountLibraryResponseShape("<html>private@example.com</html>").contains("html=true"))
        assertTrue(accountLibraryResponseShape("[".repeat(70) + "0" + "]".repeat(70)).contains("depthLimited=true"))
        val manyRenderers = (0 until 100).joinToString(",", "{", "}") { "\"test${it}Renderer\":{}" }
        val paths = accountLibraryResponseShape(manyRenderers).substringAfter("paths=").split('|')
        assertEquals(16, paths.size)
    }

    @Test fun libraryDiagnosticsKeepOnlyKnownPublicReasonCodes() {
        assertEquals("accessNotConfigured", accountLibraryErrorReason(
            """{"error":{"message":"private provider detail","errors":[{"reason":"accessNotConfigured"}]}}"""
        ))
        assertEquals("UNKNOWN", accountLibraryErrorReason(
            """{"error":{"message":"private provider detail","errors":[{"reason":"private@example.com"}]}}"""
        ))
        assertEquals("UNKNOWN", accountLibraryErrorReason("not json"))
        assertEquals("UNKNOWN", accountLibraryErrorReason("""{"error":{"errors":[{"reason":{}}]}}"""))
        assertEquals("PERMISSION_DENIED", accountLibraryErrorReason(
            """{"error":{"status":"PERMISSION_DENIED","message":"private provider detail"}}"""
        ))
    }

    @Test fun trustedRecoveryPrecedesProviderErrorClassification() {
        for (error in listOf("NeedPermission", "NeedsPermission", "NeedsBrowser", "UserRecoverableAuthException")) {
            val response = accountServiceResponse(null, "trusted-consent", error)
            assertEquals("trusted-consent", response.authorization)
            assertNull(response.token)
        }
    }

    @Test fun providerErrorWithoutRecoveryStillFails() {
        try {
            accountServiceResponse<String>(null, null, "NeedsBrowser")
            fail("A provider error needs a recovery destination")
        } catch (e: AccountAccessException) {
            assertEquals(AccountFailure.PROVIDER, e.failure)
        }
    }

    @Test fun providerConsentAndSuccessCodesKeepTheAuthFlowActive() {
        assertNull(accountServiceFailure("OK"))
        assertNull(accountServiceFailure("Ok"))
        assertNull(accountServiceFailure("NeedPermission"))
    }

    @Test fun providerErrorsAreClassifiedWithoutKeepingPrivateMessages() {
        assertEquals(AccountFailure.NETWORK, accountServiceFailure("NetworkError"))
        assertEquals(AccountFailure.SESSION_EXPIRED, accountServiceFailure("BadAuthentication"))
        assertEquals(AccountFailure.ACCESS_DENIED, accountServiceFailure("UnregisteredOnApiConsole"))
        assertEquals(AccountFailure.CANCELLED, accountServiceFailure("UserCancel"))
        assertEquals(AccountFailure.PROVIDER, accountServiceFailure(null))
        assertEquals(AccountFailure.PROVIDER, accountServiceFailure("unknown private provider response"))
    }

    @Test fun tokenInvalidationRequiresAnExplicitSuccessfulProviderResult() {
        assertTrue(isAccountTokenCleared("Ok", true))
        assertTrue(isAccountTokenCleared("OK", true))
        assertFalse(isAccountTokenCleared("Ok", false))
        assertFalse(isAccountTokenCleared("NetworkError", true))
        assertFalse(isAccountTokenCleared(null, true))
    }

    @Test fun cachedTokenDoesNotOpenConsent() = runTest {
        val token = requestAccountToken(
            request = { AccountTokenResponse<String>(token = "ya29.cached") },
            authorize = { fail("Cached authorization should not open consent") }
        )
        assertEquals("ya29.cached", token)
    }

    @Test fun platformCredentialGrantCanPrecedeProviderConsent() = runTest {
        val prompts = ArrayList<String>()
        var requests = 0
        val token = requestAccountToken(
            request = {
                when (requests++) {
                    0 -> AccountTokenResponse(authorization = "android/credential-grant")
                    1 -> AccountTokenResponse(authorization = "provider/oauth-consent")
                    else -> AccountTokenResponse(token = "ya29.granted")
                }
            },
            authorize = { prompts.add(it) },
            authorizationKey = { it }
        )
        assertEquals("ya29.granted", token)
        assertEquals(listOf("android/credential-grant", "provider/oauth-consent"), prompts)
        assertEquals(3, requests)
    }

    @Test fun distinctRecoveryScreensCannotLoopIndefinitely() = runTest {
        val prompts = ArrayList<String>()
        var requests = 0
        try {
            requestAccountToken(
                request = { AccountTokenResponse(authorization = "screen-${requests++}") },
                authorize = { prompts.add(it) }, authorizationKey = { it }
            )
            fail("A provider may not open an unbounded recovery chain")
        } catch (e: AccountAccessException) {
            assertEquals(AccountFailure.CANCELLED, e.failure)
        }
        assertEquals(2, prompts.size)
        assertEquals(3, requests)
    }

    @Test fun oneNetworkHandoverRetriesWithoutOpeningConsent() = runTest {
        var requests = 0
        val token = requestAccountToken(
            request = {
                if (requests++ == 0) throw AccountAccessException(AccountFailure.NETWORK)
                AccountTokenResponse<String>(token = "ya29.connected")
            }, authorize = { fail("A recovered network request must not open consent") }
        )
        assertEquals("ya29.connected", token)
        assertEquals(2, requests)
    }

    @Test fun persistentNetworkFailureRetriesOnlyOnce() = runTest {
        var requests = 0
        try {
            requestAccountToken<String>(request = {
                requests++
                throw AccountAccessException(AccountFailure.NETWORK)
            }, authorize = {})
            fail("A persistent failure must be reported")
        } catch (e: AccountAccessException) {
            assertEquals(AccountFailure.NETWORK, e.failure)
        }
        assertEquals(2, requests)
    }

    @Test fun retryDelayUsesTheOriginalProviderDeadline() = runTest {
        var requests = 0
        try {
            requestAccountToken<String>(request = {
                requests++
                delay(800)
                throw AccountAccessException(AccountFailure.NETWORK)
            }, authorize = {}, timeoutMillis = 1_000)
            fail("Network retries must not reset the provider deadline")
        } catch (e: AccountAccessException) {
            assertEquals(AccountFailure.TIMEOUT, e.failure)
        }
        assertEquals(1, requests)
    }

    @Test fun permanentProviderFailuresNeverRetry() = runTest {
        for (failure in listOf(AccountFailure.ACCESS_DENIED, AccountFailure.CANCELLED,
            AccountFailure.PROVIDER, AccountFailure.SESSION_EXPIRED)) {
            var requests = 0
            try {
                requestAccountToken<String>(request = {
                    requests++
                    throw AccountAccessException(failure)
                }, authorize = {})
                fail("A permanent error must fail")
            } catch (e: AccountAccessException) {
                assertEquals(failure, e.failure)
            }
            assertEquals(1, requests)
        }
    }

    @Test fun readsTokenFromProviderAfterConsentReturns() = runTest {
        var requests = 0
        var authorized = false
        val token = requestAccountToken(
            request = {
                requests++
                if (authorized) AccountTokenResponse(token = "ya29.granted")
                else AccountTokenResponse(authorization = "provider-consent")
            },
            authorize = {
                assertEquals("provider-consent", it)
                authorized = true
            }
        )
        assertEquals("ya29.granted", token)
        assertEquals(2, requests)
    }

    @Test fun cancelledConsentNeverOpensItRepeatedly() = runTest {
        var requests = 0
        var prompts = 0
        try {
            requestAccountToken(
                request = {
                    requests++
                    AccountTokenResponse(authorization = "consent")
                },
                authorize = { prompts++ }
            )
            fail("Denied consent must not connect")
        } catch (e: AccountAccessException) {
            assertEquals(AccountFailure.CANCELLED, e.failure)
        }
        assertEquals(2, requests)
        assertEquals(1, prompts)
    }

    @Test fun unresponsiveProviderIsCancelledAndReportsTimeout() = runTest {
        var cancelled = false
        try {
            requestAccountToken<String>(
                request = {
                    try { awaitCancellation() } finally { cancelled = true }
                },
                authorize = { fail("A hanging provider cannot open consent") },
                timeoutMillis = 1_000
            )
            fail("A hanging provider must time out")
        } catch (e: AccountAccessException) {
            assertEquals(AccountFailure.TIMEOUT, e.failure)
            assertEquals("Account request failed", e.message)
            assertNull(e.cause)
        }
        assertTrue(cancelled)
    }

    @Test fun userConsentTimeDoesNotConsumeProviderDeadline() = runTest {
        var requests = 0
        val token = requestAccountToken(
            request = {
                requests++
                if (requests == 1) AccountTokenResponse(authorization = "consent")
                else AccountTokenResponse(token = "ya29.granted")
            },
            authorize = { delay(60_000) },
            timeoutMillis = 1_000
        )
        assertEquals("ya29.granted", token)
    }

    @Test fun callerCancellationCancelsProviderWithoutBecomingAFailure() = runTest {
        var cancelled = false
        var failure = false
        val job = launch {
            try {
                requestAccountToken<String>(
                    request = {
                        try { awaitCancellation() } finally { cancelled = true }
                    },
                    authorize = {}
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: AccountAccessException) {
                failure = true
            }
        }
        delay(1)
        job.cancelAndJoin()
        assertTrue(cancelled)
        assertFalse(failure)
    }

    @Test fun enclosingDeadlineRemainsCancellation() = runTest {
        try {
            withTimeout(10) {
                requestAccountToken<String>(
                    request = { awaitCancellation() }, authorize = {}, timeoutMillis = 1_000
                )
            }
            fail("Caller deadline must cancel the operation")
        } catch (_: TimeoutCancellationException) {
            // The inner deadline must not translate an outer cancellation into a provider failure.
        }
    }

    @Test fun invalidTokensAreRejectedWithoutOpeningConsent() = runTest {
        for (value in listOf("", "Bearer token", "token\r\nother")) {
            try {
                requestAccountToken(
                    request = { AccountTokenResponse(token = value, authorization = "consent") },
                    authorize = { fail("Invalid token responses must not be followed") }
                )
                fail("Invalid token must not connect")
            } catch (e: AccountAccessException) {
                assertEquals(AccountFailure.PROVIDER, e.failure)
            }
        }
    }

    @Test fun emptyResponseIsReportedAsProviderFailure() = runTest {
        try {
            requestAccountToken(
                request = { AccountTokenResponse<String>() },
                authorize = { fail("Empty responses cannot open consent") }
            )
            fail("Empty response must not connect")
        } catch (e: AccountAccessException) {
            assertEquals(AccountFailure.PROVIDER, e.failure)
        }
    }
}
