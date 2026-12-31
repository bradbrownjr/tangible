package io.github.bradbrownjr.tangible.data.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.repo.ThumbnailRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes

/**
 * Downloads missing thumbnails, only on a connection that is not metered and while the
 * phone is charging. Without that, Android gives an app as little as ten minutes of
 * background time in hours, and queued changes have to be sent in the same time.
 * https://developer.android.com/topic/performance/power/power-details
 *
 * Started after every sync, so what one run does not finish the next one does.
 */
@HiltWorker
class ThumbnailWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val session: SessionStore,
    private val thumbnails: ThumbnailRepository,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!session.isLoggedIn()) return Result.success()
        return try {
            // Android stops a worker after ten minutes.
            withTimeoutOrNull(9.minutes) { thumbnails.update() }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure()
        }
    }

    companion object {
        private const val UNIQUE_NAME = "tangible-thumbnails"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<ThumbnailWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
        }

        /** Call it when the account changes. The list a run works through is of the old one. */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
