package code.name.monkey.retromusic.streaming.account

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import code.name.monkey.retromusic.streaming.StreamingFavoriteSyncScheduler
import code.name.monkey.retromusic.streaming.StreamingSettings
import java.util.concurrent.TimeUnit

/** One serial chain per account. Appending prevents a final worker/next-heart-tap race. */
class StreamingFavoriteWorkScheduler(context: Context,
    private val settings: StreamingSettings) : StreamingFavoriteSyncScheduler {
    private val appContext = context.applicationContext
    private val manager get() = WorkManager.getInstance(appContext)

    override fun schedule(accountKey: String) {
        require(accountKey.matches(Regex("[a-f0-9]{64}")))
        if (!settings.automaticFavoriteSync.value) return
        val work = OneTimeWorkRequestBuilder<StreamingFavoriteSyncWorker>()
            .setInputData(workDataOf(StreamingFavoriteSyncWorker.KEY_ACCOUNT to accountKey))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        manager.enqueueUniqueWork(workName(accountKey), ExistingWorkPolicy.APPEND_OR_REPLACE, work)
    }

    override fun cancel(accountKey: String) {
        if (accountKey.matches(Regex("[a-f0-9]{64}"))) manager.cancelUniqueWork(workName(accountKey))
    }

    private fun workName(accountKey: String): String = "$TAG:$accountKey"

    private companion object { const val TAG = "retro_yt_favorite_sync" }
}
