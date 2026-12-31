package io.github.bradbrownjr.tangible.data.auth

import com.squareup.moshi.Moshi
import io.github.bradbrownjr.tangible.data.remote.AuthInterceptor
import io.github.bradbrownjr.tangible.data.remote.BaseUrlInterceptor
import io.github.bradbrownjr.tangible.data.remote.LoginRequest
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import io.github.bradbrownjr.tangible.data.remote.TotpLoginRequest
import io.github.bradbrownjr.tangible.data.remote.tangibleDetail
import io.github.bradbrownjr.tangible.di.NetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.JavaNetCookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.HttpException
import java.io.IOException
import java.net.CookieManager
import javax.inject.Inject

sealed interface SignInStep {
    /** Signed in; [token] is the long-lived API token. */
    data class Done(val token: String, val userId: String?) : SignInStep

    /** The password was right, but the account also needs a two-factor code. */
    data class NeedsCode(val ticket: String) : SignInStep
}

/** The two-factor code was refused. [startOver] means the password step has to be repeated. */
class CodeRejectedException(val startOver: Boolean) : Exception()

/** The server requires two-factor, and this account has not set it up yet. */
class TwoFactorSetupRequiredException : Exception()

/**
 * Talks to the server address the user typed, before there is a session.
 *
 * The app's shared client sends every request to the saved server with the saved
 * token. Neither may happen here: the user may be signing in to another server.
 */
class SignInClient @Inject constructor(
    private val moshi: Moshi,
    client: OkHttpClient,
) {
    private val client = client.newBuilder()
        .apply {
            interceptors().removeAll { it is ServerStatus || it is BaseUrlInterceptor || it is AuthInterceptor }
        }
        .build()

    suspend fun signIn(base: String, username: String, password: String, deviceName: String): SignInStep {
        val api = apiWithCookies(base)
        val reply = api.login(LoginRequest(username, password))
        if (reply.totp_required) {
            return SignInStep.NeedsCode(reply.ticket ?: error("Server did not return a sign-in ticket"))
        }
        return SignInStep.Done(createToken(api, deviceName), reply.user?.id)
    }

    /** [code] is a 6-digit authenticator code or a backup code. */
    suspend fun confirmCode(base: String, ticket: String, code: String, deviceName: String): SignInStep.Done {
        val api = apiWithCookies(base)
        val session = try {
            // Authenticator apps show codes as "123 456".
            api.confirmTotpLogin(TotpLoginRequest(ticket, code.filterNot { it.isWhitespace() }))
        } catch (e: HttpException) {
            throw when (e.code()) {
                401 -> CodeRejectedException(startOver = e.tangibleDetail(moshi) != "Invalid TOTP code")
                422 -> CodeRejectedException(startOver = false) // too short or too long
                else -> e
            }
        }
        return SignInStep.Done(createToken(api, deviceName), session.user.id)
    }

    /** Throws unless a working Tangible API answers at [base]. */
    suspend fun checkServer(base: String) = withContext(Dispatchers.IO) {
        // "/healthz" without "/api" returns the web page, whatever state the API is in.
        client.newCall(Request.Builder().url("$base/api/healthz").build()).execute().use { response ->
            if (!response.isSuccessful) error("Server returned HTTP ${response.code}")
            val status = runCatching {
                moshi.adapter(Map::class.java).fromJson(response.body!!.string())?.get("status")
            }.getOrNull()
            if (status != "ok") throw IOException()
        }
    }

    /**
     * Signing in sets a session cookie, and the next call uses it to create the
     * API token, so the cookies are kept for just those two calls.
     */
    private fun apiWithCookies(base: String): TangibleApi =
        NetworkModule.apiFor(base, moshi, client.newBuilder().cookieJar(JavaNetCookieJar(CookieManager())).build())

    private suspend fun createToken(api: TangibleApi, deviceName: String): String = try {
        api.createToken(deviceName).token ?: error("Server did not return a token value")
    } catch (e: HttpException) {
        // Right after signing in, the only thing Tangible refuses this for.
        if (e.code() == 403 && e.tangibleDetail(moshi) != null) throw TwoFactorSetupRequiredException()
        throw e
    }
}
