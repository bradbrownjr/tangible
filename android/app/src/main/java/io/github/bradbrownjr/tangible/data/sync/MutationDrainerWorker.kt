package io.github.bradbrownjr.tangible.data.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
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
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Runs [MutationDrainer] in the background, and again later while changes are
 * left. Started when a change is queued, when the device gets a connection, and
 * after signing in.
 */
@HiltWorker
class MutationDrainerWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val drainer: MutationDrainer,
    private val session: SessionStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Nothing can be sent while signed out; signing in starts the queue again.
        if (!session.isLoggedIn()) return Result.success()
        return if (drainer.drain(session.username.first())) Result.success() else Result.retry()
    }

    companion object {
        const val UNIQUE_NAME = "tangible-mutation-drainer"

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<MutationDrainerWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
                .build()
            // REPLACE, not KEEP: a run waiting for its next try would otherwise
            // block the one started by a new connection. Stopping a run halfway
            // is safe because every request can be repeated.
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
