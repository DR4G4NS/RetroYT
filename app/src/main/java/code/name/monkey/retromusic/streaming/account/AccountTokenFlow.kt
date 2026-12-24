package code.name.monkey.retromusic.streaming.account

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class AccountTokenResponse<T>(val token: String? = null, val authorization: T? = null)

internal fun accountServiceFailure(error: String?): AccountFailure? = when (error) {
    "OK", "Ok", "NeedPermission" -> null
    "NetworkError" -> AccountFailure.NETWORK
    "BadAuthentication" -> AccountFailure.SESSION_EXPIRED
    "UserCancel", "Cancelled", "Canceled" -> AccountFailure.CANCELLED
    "AccessDenied", "Unauthorized", "InvalidClient", "UnregisteredOnApiConsole" -> AccountFailure.ACCESS_DENIED
    else -> AccountFailure.PROVIDER
}

internal fun isAccountTokenCleared(error: String?, cleared: Boolean): Boolean =
    (error == "OK" || error == "Ok") && cleared

internal fun accountFailureEndsSession(failure: AccountFailure, hasToken: Boolean): Boolean =
    !hasToken || failure == AccountFailure.SESSION_EXPIRED || failure == AccountFailure.PROVIDER

/**
 * Library refresh, imports and expired API requests share the same provider transaction.
 * A result belongs to the session that started it, even if consent returns after disconnecting.
 */
internal suspend fun acquireAccountToken(
    mutex: Mutex,
    currentToken: () -> String?,
    ensureSession: () -> Unit,
    publishToken: (String?) -> Unit,
    request: suspend () -> String,
    invalidate: suspend (String) -> Unit,
    rejectedToken: String? = null
): String {
    val observedToken = currentToken()
    return mutex.withLock {
        ensureSession()
        val cached = currentToken()
        // Reuse the replacement produced while waiting for another provider request or consent.
        if (cached != null && cached != (rejectedToken ?: observedToken)) return@withLock cached
        if (rejectedToken != null) {
            publishToken(null)
            invalidate(rejectedToken)
            ensureSession()
        }
        request().also {
            ensureSession()
            publishToken(it)
        }
    }
}

internal fun <T> accountServiceResponse(
    token: String?, authorization: T?, error: String?
): AccountTokenResponse<T> {
    // The caller validates the recovery destination before passing it here.
    if (token == null && authorization != null) return AccountTokenResponse(authorization = authorization)
    accountServiceFailure(error)?.let { throw AccountAccessException(it) }
    return AccountTokenResponse(token = token)
}

/** Provider waits have a deadline; time spent choosing in its consent UI belongs to the user. */
internal suspend fun <T> requestAccountToken(
    request: suspend () -> AccountTokenResponse<T>,
    authorize: suspend (T) -> Unit,
    timeoutMillis: Long = 30_000L,
    authorizationKey: (T) -> String = { "provider" }
): String {
    suspend fun response(): AccountTokenResponse<T> =
        withTimeoutOrNull(timeoutMillis) {
            try {
                request()
            } catch (failure: AccountAccessException) {
                // A network handover can fail the first provider request. Retry once within the
                // original deadline; permission failures and caller cancellation never retry.
                if (failure.failure != AccountFailure.NETWORK) throw failure
                delay(400)
                request()
            }
        }
            ?: throw AccountAccessException(AccountFailure.TIMEOUT)

    fun token(response: AccountTokenResponse<T>): String? = response.token?.also {
        if (!isValidAccountToken(it)) throw AccountAccessException(AccountFailure.PROVIDER)
    }

    val prompted = HashSet<String>()
    while (true) {
        val result = response()
        token(result)?.let { return it }
        val authorization = result.authorization ?: throw AccountAccessException(AccountFailure.PROVIDER)
        // Android may grant access to credentials before GmsCore asks for the OAuth permission.
        // Permit those distinct steps, but never reopen a denied screen or follow an endless chain.
        if (prompted.size == 2 || !prompted.add(authorizationKey(authorization))) {
            throw AccountAccessException(AccountFailure.CANCELLED)
        }
        authorize(authorization)
        // AccountAuthenticatorActivity reports through AccountAuthenticatorResponse, not the
        // Activity result code. Only a fresh provider token confirms that consent succeeded.
    }
}
