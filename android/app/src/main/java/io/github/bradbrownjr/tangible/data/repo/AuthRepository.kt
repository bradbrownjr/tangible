package io.github.bradbrownjr.tangible.data.repo

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.auth.SignInClient
import io.github.bradbrownjr.tangible.data.auth.SignInStep
import io.github.bradbrownjr.tangible.data.auth.normalizedBaseUrl
import io.github.bradbrownjr.tangible.data.sync.MutationDrainerWorker
import io.github.bradbrownjr.tangible.data.sync.SyncWorker
import io.github.bradbrownjr.tangible.data.sync.ThumbnailWorker
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Login flow:
 *   1. POST /auth/login with username/password against user-supplied base URL
 *   2. If the account uses two-factor, POST /auth/totp/confirm-login with the code
 *   3. Use returned cookie to POST /auth/tokens?name=<device> for a long-lived bearer token
 *   4. Persist (baseUrl, token, username, user id) in [SessionStore]
 */
@Singleton
class AuthRepository @Inject constructor(
    private val session: SessionStore,
    private val signInClient: SignInClient,
    private val data: ServerData,
    @ApplicationContext private val context: Context,
) {
    private val deviceName = "android-${android.os.Build.MODEL}".take(64)

    /** Returns null when signed in, or the ticket for [confirmCode] when a code is needed. */
    suspend fun login(serverUrl: String, username: String, password: String): String? {
        val base = serverUrl.normalizedBaseUrl()
        return when (val step = signInClient.signIn(base, username, password, deviceName)) {
            is SignInStep.NeedsCode -> step.ticket
            is SignInStep.Done -> {
                saveSession(base, step, username)
                null
            }
        }
    }

    suspend fun confirmCode(serverUrl: String, username: String, ticket: String, code: String) {
        val base = serverUrl.normalizedBaseUrl()
        saveSession(base, signInClient.confirmCode(base, ticket, code, deviceName), username)
    }

    /** Finishes even though saving the session closes the sign-in screen that called it. */
    private suspend fun saveSession(
        base: String,
        signedIn: SignInStep.Done,
        username: String,
    ) = withContext(NonCancellable) {
        // It may be another account, or the same name on another server.
        ThumbnailWorker.cancel(context)
        data.clear()
        session.save(base, signedIn.token, username, signedIn.userId)
        // Send anything that was still queued when this account was signed out.
        MutationDrainerWorker.enqueue(context)
        SyncWorker.runNow(context)
    }

    suspend fun testConnection(serverUrl: String) = signInClient.checkServer(serverUrl.normalizedBaseUrl())

    /** Finishes even though signing out closes the screen that called it. */
    suspend fun logout() = withContext(NonCancellable) {
        session.clear()
        ThumbnailWorker.cancel(context)
        data.clear()
    }
}
