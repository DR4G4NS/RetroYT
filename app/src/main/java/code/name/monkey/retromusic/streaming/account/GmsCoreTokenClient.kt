package code.name.monkey.retromusic.streaming.account

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.util.Log
import androidx.core.os.BundleCompat
import code.name.monkey.retromusic.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * GmsCore's exported GetToken service uses the same foreground OAuth flow as GoogleAuthUtil.
 * It verifies our actual Binder identity; compatibility metadata is handled by GmsCore itself.
 * The protocol is pinned to upstream IAuthManagerService and never enters the media HTTP client.
 */
internal class GmsCoreTokenClient(context: Context) {
    private val appContext = context.applicationContext
    // A Binder transaction cannot be interrupted after it starts. Bound the worker and its queue so
    // an unresponsive external provider cannot accumulate threads when the user retries.
    private val worker = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1),
        { runnable -> Thread(runnable, "Retro-GmsCore-auth").apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }

    suspend fun isSupported(): Boolean = withContext(Dispatchers.IO) {
        try {
            @Suppress("DEPRECATION")
            val service = appContext.packageManager.getServiceInfo(COMPONENT, 0)
            if (!service.enabled || !service.exported || service.packageName != GmsCoreCompanion.PACKAGE_NAME) {
                throw AccountAccessException(AccountFailure.PROVIDER)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: SecurityException) {
            throw AccountAccessException(AccountFailure.PROVIDER)
        }
    }

    suspend fun request(account: Account, scope: String): AccountTokenResponse<Intent> {
        val result = transact(GET_TOKEN_WITH_ACCOUNT) { parcel ->
            parcel.writeInt(1)
            account.writeToParcel(parcel, 0)
            parcel.writeString(scope)
            parcel.writeInt(1)
            requestExtras().writeToParcel(parcel, 0)
        }
        val token = result.getString(AccountManager.KEY_AUTHTOKEN)
        val returnedName = result.getString(AccountManager.KEY_ACCOUNT_NAME)
        val returnedType = result.getString(AccountManager.KEY_ACCOUNT_TYPE)
        if ((returnedName != null && returnedName != account.name) ||
            (returnedType != null && returnedType != account.type) ||
            (token != null && (returnedName == null || returnedType == null))) {
            throw AccountAccessException(AccountFailure.PROVIDER)
        }
        val recovery = BundleCompat.getParcelable(result, "userRecoveryIntent", Intent::class.java)
        if (recovery != null && recovery.component?.packageName != GmsCoreCompanion.PACKAGE_NAME) {
            throw AccountAccessException(AccountFailure.PROVIDER)
        }
        val response = try {
            accountServiceResponse(token, recovery, result.getString("Error"))
        } catch (e: AccountAccessException) {
            trace("token_rejected:${e.failure.name}")
            throw e
        }
        // tokenDetails is a nested Bundle: Android defers decoding its provider TokenData even
        // before API 33. Do not enumerate, deep-copy, or read that nested Bundle.
        trace(when {
            response.authorization != null -> "consent_required"
            response.token != null -> "token_received"
            else -> "empty_response"
        })
        return response
    }

    suspend fun invalidate(token: String) {
        if (!isValidAccountToken(token)) throw AccountAccessException(AccountFailure.PROVIDER)
        val result = withTimeoutOrNull(10_000L) {
            transact(CLEAR_TOKEN) { parcel ->
                parcel.writeString(token)
                parcel.writeInt(1)
                requestExtras().writeToParcel(parcel, 0)
            }
        } ?: throw AccountAccessException(AccountFailure.TIMEOUT)
        if (!isAccountTokenCleared(result.getString("Error"), result.getBoolean(AccountManager.KEY_BOOLEAN_RESULT))) {
            throw AccountAccessException(accountServiceFailure(result.getString("Error")) ?: AccountFailure.PROVIDER)
        }
    }

    private fun requestExtras() = Bundle().apply {
        putString(AccountManager.KEY_ANDROID_PACKAGE_NAME, appContext.packageName)
        putInt(AccountManager.KEY_CALLER_UID, Process.myUid())
        putInt(AccountManager.KEY_CALLER_PID, Process.myPid())
        putBoolean("handle_notification", false)
        // Do not include from_account_manager: GmsCore's consent checks the key's presence.
    }

    private suspend fun transact(code: Int, write: (Parcel) -> Unit): Bundle =
        suspendCancellableCoroutine { continuation ->
            val bound = AtomicBoolean(false)
            val completed = AtomicBoolean(false)
            val task = AtomicReference<FutureTask<Unit>?>(null)
            lateinit var connection: ServiceConnection

            fun unbind() {
                if (bound.compareAndSet(true, false)) {
                    try { appContext.unbindService(connection) } catch (_: IllegalArgumentException) { }
                }
            }

            fun fail() {
                unbind()
                if (completed.compareAndSet(false, true) && continuation.isActive) {
                    trace("binder_failed:$code")
                    continuation.resumeWithException(AccountAccessException(AccountFailure.PROVIDER))
                }
            }

            connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (!continuation.isActive) { unbind(); return }
                    trace("binder_connected:$code")
                    val transaction = FutureTask<Unit> {
                        val input = Parcel.obtain()
                        val output = Parcel.obtain()
                        try {
                            if (!continuation.isActive) return@FutureTask Unit
                            if (name != COMPONENT || service.interfaceDescriptor != DESCRIPTOR) {
                                throw AccountAccessException(AccountFailure.PROVIDER)
                            }
                            input.writeInterfaceToken(DESCRIPTOR)
                            write(input)
                            trace("binder_request:$code")
                            if (!service.transact(code, input, output, 0)) {
                                throw AccountAccessException(AccountFailure.PROVIDER)
                            }
                            output.readException()
                            if (output.readInt() == 0) throw AccountAccessException(AccountFailure.PROVIDER)
                            val response = Bundle.CREATOR.createFromParcel(output)
                            trace("binder_reply:$code")
                            unbind()
                            if (completed.compareAndSet(false, true) && continuation.isActive) continuation.resume(response)
                        } catch (_: Exception) {
                            fail()
                        } finally {
                            input.recycle()
                            output.recycle()
                        }
                    }
                    task.set(transaction)
                    if (!continuation.isActive) { transaction.cancel(true); unbind(); return }
                    try { worker.execute(transaction) } catch (_: java.util.concurrent.RejectedExecutionException) { fail() }
                }

                override fun onServiceDisconnected(name: ComponentName) = fail()
                override fun onBindingDied(name: ComponentName) = fail()
                override fun onNullBinding(name: ComponentName) = fail()
            }
            continuation.invokeOnCancellation {
                completed.set(true)
                trace("binder_cancelled:$code")
                task.get()?.let { it.cancel(true); worker.remove(it) }
                unbind()
            }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            try {
                trace("bind_started:$code")
                bound.set(appContext.bindService(Intent().setComponent(COMPONENT), connection, Context.BIND_AUTO_CREATE))
                if (!bound.get()) fail()
                else if (!continuation.isActive) unbind()
            } catch (_: Exception) {
                fail()
            }
        }

    private fun trace(stage: String) {
        if (BuildConfig.DEBUG) Log.d("RetroGmsCoreAuth", stage)
    }

    private companion object {
        val COMPONENT = ComponentName(GmsCoreCompanion.PACKAGE_NAME, "com.google.android.gms.auth.GetToken")
        const val DESCRIPTOR = "com.google.android.auth.IAuthManagerService"
        const val GET_TOKEN_WITH_ACCOUNT = IBinder.FIRST_CALL_TRANSACTION + 4
        const val CLEAR_TOKEN = IBinder.FIRST_CALL_TRANSACTION + 1
    }
}
