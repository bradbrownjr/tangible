package io.github.bradbrownjr.tangible.data.repo

import android.content.Context
import com.squareup.moshi.Moshi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.auth.normalizedBaseUrl
import io.github.bradbrownjr.tangible.data.remote.LoginRequest
import io.github.bradbrownjr.tangible.data.sync.MutationDrainerWorker
import io.github.bradbrownjr.tangible.di.NetworkModule
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Login flow:
 *   1. POST /auth/login with username/password against user-supplied base URL
 *   2. Use returned cookie to POST /auth/tokens?name=<device> for a long-lived bearer token
 *   3. Persist (baseUrl, token, username) in [SessionStore]
 *
 * The Hilt-provided [TangibleApi] reads its base URL on construction so callers must
 * restart the Activity after login (handled by AuthViewModel emitting a session
 * event the UI observes).
 */
@Singleton
class AuthRepository @Inject constructor(
    private val session: SessionStore,
    private val moshi: Moshi,
    private val client: OkHttpClient,
    @ApplicationContext private val context: Context,
) {
    suspend fun login(serverUrl: String, username: String, password: String) {
        val base = serverUrl.normalizedBaseUrl()
        // OkHttp doesn't keep cookies across calls without a CookieJar — so we
        // attach one for the login flow only. POST /auth/login sets the session
        // cookie; the very next call (POST /auth/tokens) reuses it to mint a
        // long-lived bearer that we persist for all subsequent requests.
        val jar = okhttp3.JavaNetCookieJar(java.net.CookieManager())
        val authedClient = client.newBuilder().cookieJar(jar).build()
        val authedApi = NetworkModule.apiFor(base, moshi, authedClient)
        authedApi.login(LoginRequest(username, password))
        val deviceName = "android-${android.os.Build.MODEL}".take(64)
        val token = authedApi.createToken(deviceName)
        val raw = token.token ?: error("Server did not return a token value")
        session.save(base, raw, username)
        // Send anything that was still queued when this account was signed out.
        MutationDrainerWorker.enqueue(context)
    }

    suspend fun testConnection(serverUrl: String) {
        withContext(Dispatchers.IO) {
            val base = serverUrl.normalizedBaseUrl()
            val request = okhttp3.Request.Builder()
                .url("$base/healthz")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Server returned HTTP ${response.code}")
            }
        }
    }

    suspend fun logout() = session.clear()
}
