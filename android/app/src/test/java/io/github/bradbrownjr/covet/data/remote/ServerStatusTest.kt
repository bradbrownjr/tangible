package io.github.bradbrownjr.tangible.data.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ServerStatusTest {
    private val status = ServerStatus()
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().addInterceptor(status)
        .readTimeout(700, TimeUnit.MILLISECONDS).build()

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun call(path: String = "/") = client.newCall(Request.Builder().url(server.url(path)).build())
    private fun send(path: String = "/") = runCatching { call(path).execute().close() }

    private val noAnswer = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

    @Test fun `no answer means offline and any answer means online`() {
        server.enqueue(noAnswer)
        send()
        assertTrue(status.offline.value)
        server.enqueue(MockResponse().setResponseCode(404))
        send()
        assertFalse(status.offline.value)
    }

    @Test fun `a proxy saying the server is down means offline, but not an error from Tangible`() {
        for (body in listOf("<html>", "", "{}", """{"error":"no upstream"}""", """{"type":"x","detail":"down"}""")) {
            server.enqueue(MockResponse().setResponseCode(503).setBody(body).addHeader("Content-Type", "application/json"))
            assertTrue(body, send().exceptionOrNull()!!.isUnreachable())
            assertTrue(body, status.offline.value)
            server.enqueue(MockResponse().setResponseCode(502).setBody("""{"detail":"Could not fetch the photo"}"""))
            assertEquals("""{"detail":"Could not fetch the photo"}""", call().execute().use { it.body!!.string() })
            assertFalse(status.offline.value)
        }
        assertEquals(5, status.returns.value)
    }

    @Test fun `a proxy's error that stops halfway means offline too`() {
        server.enqueue(
            MockResponse().setResponseCode(503).setBody("x".repeat(100_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                .setHeader("Content-Encoding", "gzip"),
        )
        assertTrue(send().exceptionOrNull()!!.isUnreachable())
        assertTrue(status.offline.value)
    }

    @Test fun `an answer that stops halfway means offline`() {
        server.enqueue(MockResponse().setBody("x".repeat(100_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val error = runCatching { call().execute().use { it.body!!.string() } }.exceptionOrNull()
        assertTrue(error!!.isUnreachable())
        assertTrue(status.offline.value)
    }

    @Test fun `a new network is trusted until a request on it fails`() {
        status.networkChanged(available = false)
        assertTrue(status.offline.value)
        status.networkChanged(available = true)
        assertFalse(status.offline.value)
        server.enqueue(noAnswer)
        send()
        assertTrue(status.offline.value)
    }

    @Test fun `one slow request does not count while others are answered`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path == "/slow") MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) else MockResponse()
        }
        val slow = thread { assertTrue(send("/slow").isFailure) }
        Thread.sleep(200)
        send("/quick")
        slow.join()
        assertFalse(status.offline.value)
        send("/slow")
        assertTrue(status.offline.value)
    }

    @Test fun `a cancelled request says nothing about the server`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = call()
        val waiting = thread { runCatching { call.execute() } }
        Thread.sleep(200)
        call.cancel()
        waiting.join()
        assertFalse(status.offline.value)
    }
}
