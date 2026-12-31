package io.github.bradbrownjr.tangible.data.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** A reverse proxy answered that Tangible is down. As good as no answer at all. */
class ServerDownException(code: Int) : IOException("HTTP $code from a proxy")

/**
 * Knows whether the server can be reached, judged by the app's own requests.
 *
 * Having a network is not enough: away from home the phone can be online while
 * a server on the home network does not answer.
 */
@Singleton
class ServerStatus @Inject constructor() : Interceptor {
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    private val _returns = MutableStateFlow(0)

    /** How many times the server came back. */
    val returns: StateFlow<Int> = _returns.asStateFlow()

    private var hasNetwork = true
    private var lastAnswer: Long? = null

    /** A new network gets the benefit of the doubt until a request on it fails. */
    @Synchronized
    fun networkChanged(available: Boolean) {
        hasNetwork = available
        setOffline(!available)
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val started = System.nanoTime()
        val response = try {
            chain.proceed(chain.request())
        } catch (e: IOException) {
            if (!chain.call().isCanceled()) noAnswer(started)
            throw e
        }
        if (response.isFromProxyOfDownServer()) {
            response.close()
            noAnswer(started)
            throw ServerDownException(response.code)
        }
        answered()
        val body = response.body ?: return response
        return response.newBuilder().body(watched(body, chain.call())).build()
    }

    /** The connection can also be lost while the rest of an answer is coming in. */
    private fun watched(body: ResponseBody, call: Call): ResponseBody =
        object : ForwardingSource(body.source()) {
            private var lastRead = System.nanoTime()

            override fun read(sink: Buffer, byteCount: Long): Long = try {
                super.read(sink, byteCount).also { lastRead = System.nanoTime() }
            } catch (e: IOException) {
                if (!call.isCanceled()) noAnswer(lastRead)
                throw e
            }
        }.buffer().asResponseBody(body.contentType(), body.contentLength())

    @Synchronized
    private fun answered() {
        lastAnswer = System.nanoTime()
        setOffline(!hasNetwork)
    }

    /** One slow request does not count while others are being answered. */
    @Synchronized
    private fun noAnswer(since: Long) {
        val answer = lastAnswer
        if (answer == null || answer - since < 0) setOffline(true)
    }

    private fun setOffline(offline: Boolean) {
        if (_offline.value && !offline) _returns.value++
        _offline.value = offline
    }
}

/** Tangible's own errors are always {"detail": ...}. Proxies send a page, or JSON of their own. */
private val TANGIBLE_ERROR = Regex("""^\s*\{\s*"detail"\s*:""")

private fun Response.isFromProxyOfDownServer(): Boolean = code in 502..504 && try {
    !TANGIBLE_ERROR.containsMatchIn(peekBody(1024).string())
} catch (e: IOException) {
    true
}

/** True when the request never got an answer from Tangible, so saved data is the best there is. */
fun Throwable.isUnreachable(): Boolean = this is IOException
