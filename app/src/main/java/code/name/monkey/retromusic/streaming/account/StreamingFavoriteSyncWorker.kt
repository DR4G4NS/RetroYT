package code.name.monkey.retromusic.streaming.account

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import code.name.monkey.retromusic.streaming.StreamingFavoriteSyncFailure
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingSettings
import code.name.monkey.retromusic.streaming.favoriteChangesNeedBackgroundSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext
import java.io.IOException

/** Network recovery retries committed likes with provider-cached consent, never an activity. */
class StreamingFavoriteSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val library: StreamingLibraryRepository by lazy { GlobalContext.get().get() }
    private val account: GmsCoreCompanion by lazy { GlobalContext.get().get() }
    private val settings: StreamingSettings by lazy { GlobalContext.get().get() }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!settings.automaticFavoriteSync.value) return@withContext Result.success()
        val accountKey = inputData.getString(KEY_ACCOUNT)?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
            ?: return@withContext Result.failure()
        try {
            if (!favoriteChangesNeedBackgroundSync(library.load().pendingFavoriteChanges, accountKey)) {
                return@withContext Result.success()
            }
            if (!account.ensureFavoriteSyncAccount(accountKey)) {
                val state = account.accountState.value
                return@withContext if (state.accountKey == accountKey && (state.loading ||
                    state.failure == AccountFailure.NETWORK || state.failure == AccountFailure.TIMEOUT)) Result.retry()
                else Result.success() // Account changed, disconnected, or needs foreground consent.
            }
            withTimeoutOrNull(MAX_RUN_MS) {
                val started = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - started < MAX_RUN_MS) {
                    currentCoroutineContext().ensureActive()
                    if (!settings.automaticFavoriteSync.value) return@withTimeoutOrNull Result.success()
                    if (account.selectedAccountKey != accountKey) return@withTimeoutOrNull Result.success()
                    val before = library.state.value.pendingFavoriteChanges.filter { it.accountKey == accountKey }
                    library.syncFavorites(maxChanges = 10, retryPermanentFailures = false,
                        expectedAccountKey = accountKey)
                    val pending = library.state.value.pendingFavoriteChanges.filter { it.accountKey == accountKey }
                    if (!favoriteChangesNeedBackgroundSync(pending, accountKey)) return@withTimeoutOrNull Result.success()
                    if (account.selectedAccountKey != accountKey) return@withTimeoutOrNull Result.success()
                    if (pending.any { it.failure == StreamingFavoriteSyncFailure.SESSION_EXPIRED ||
                        it.failure == StreamingFavoriteSyncFailure.PROVIDER }) return@withTimeoutOrNull Result.success()
                    if (pending.any { it.failure == StreamingFavoriteSyncFailure.NETWORK ||
                        it.failure == StreamingFavoriteSyncFailure.TIMEOUT }) return@withTimeoutOrNull Result.retry()
                    // A full disk can prevent acknowledging an accepted request. Back off, rather
                    // than sending that same request continuously while the intent cannot commit.
                    if (pending == before) return@withTimeoutOrNull Result.retry()
                }
                Result.retry()
            } ?: Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_ACCOUNT = "favorite_sync_account"
        private const val MAX_RUN_MS = 6 * 60_000L
    }
}
