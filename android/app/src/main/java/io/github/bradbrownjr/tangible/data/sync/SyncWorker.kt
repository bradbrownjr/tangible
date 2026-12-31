package io.github.bradbrownjr.tangible.data.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.repo.ServerData
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Copies the account's data to the phone, so the screens have something to show
 * when the server cannot be reached. Runs every 15 minutes, after signing in and
 * after queued changes were sent.
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val session: SessionStore,
    private val data: ServerData,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Signing in starts it again.
        if (!session.isLoggedIn()) return Result.success()
        val result = try {
            data.refresh()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // Not retry(): its waits grow to hours, and the next run is minutes away.
            Result.failure()
        }
        // Also after a failure, which can be about something else than the items.
        ThumbnailWorker.enqueue(applicationContext)
        return result
    }

    companion object {
        const val UNIQUE_NAME = "tangible-sync"
        private const val UNIQUE_NAME_NOW = "tangible-sync-now"

        private val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints).build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_NAME_NOW, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
