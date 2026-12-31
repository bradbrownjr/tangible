package io.github.bradbrownjr.tangible.data.auth

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException

class SignInClientTest {
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val server = MockWebServer()
    private val client = SignInClient(moshi, OkHttpClient())
    private val session = "{\"user\":{\"id\":\"1\",\"username\":\"alice\"},\"expires_at\":\"2027-01-01T00:00:00Z\"}"
    private val token = "{\"id\":\"1\",\"name\":\"phone\",\"token\":\"raw\",\"created_at\":\"2026-12-30T00:00:00Z\"}"

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private val base get() = server.url("/").toString().trimEnd('/')

    private fun reply(code: Int, body: String, cookie: String? = null) {
        val response = MockResponse().setResponseCode(code).setBody(body)
        if (cookie != null) response.addHeader("Set-Cookie", "$cookie; Path=/; HttpOnly")
        server.enqueue(response)
    }

    @Test fun `password only account gets a token`() = runBlocking {
        reply(200, session, cookie = "s=abc")
        reply(201, token)
        assertEquals(SignInStep.Done("raw", "1"), client.signIn(base, "alice", "pw", "phone"))
        server.takeRequest()
        assertEquals("s=abc", server.takeRequest().getHeader("Cookie"))
    }

    @Test fun `two-factor account asks for a code and then gets a token`() = runBlocking {
        reply(200, "{\"totp_required\":true,\"ticket\":\"t1\"}")
        assertEquals(SignInStep.NeedsCode("t1"), client.signIn(base, "alice", "pw", "phone"))
        assertEquals(1, server.requestCount)
        server.takeRequest()

        reply(200, session, cookie = "s=abc")
        reply(201, token)
        assertEquals(SignInStep.Done("raw", "1"), client.confirmCode(base, "t1", " 123 456", "phone"))
        val confirm = server.takeRequest()
        assertEquals("/api/auth/totp/confirm-login", confirm.path)
        assertEquals("{\"ticket\":\"t1\",\"code\":\"123456\"}", confirm.body.readUtf8())
        assertEquals("s=abc", server.takeRequest().getHeader("Cookie"))
    }

    @Test fun `account that must set up two-factor first is told so`() {
        reply(200, session, cookie = "s=abc")
        reply(403, "{\"detail\":\"Two-factor sign-in is required.\"}")
        assertThrows(TwoFactorSetupRequiredException::class.java) {
            runBlocking { client.signIn(base, "alice", "pw", "phone") }
        }
        reply(200, session, cookie = "s=abc")
        reply(403, "<html>blocked by a proxy</html>")
        assertThrows(HttpException::class.java) {
            runBlocking { client.signIn(base, "alice", "pw", "phone") }
        }
    }

    private fun rejected(code: Int, body: String): Boolean {
        reply(code, body)
        return assertThrows(CodeRejectedException::class.java) {
            runBlocking { client.confirmCode(base, "t1", "000000", "phone") }
        }.startOver
    }

    @Test fun `wrong code can be typed again but an old ticket cannot`() {
        assertEquals(false, rejected(401, "{\"detail\":\"Invalid TOTP code\"}"))
        assertEquals(false, rejected(422, "{\"detail\":[]}"))
        assertEquals(true, rejected(401, "{\"detail\":\"TOTP ticket expired or invalid\"}"))
        assertEquals(true, rejected(401, "{\"detail\":\"Invalid credentials\"}"))
    }

    @Test fun `too many tries is reported as it is`() {
        reply(429, "{\"error\":\"Rate limit exceeded\"}")
        val e = assertThrows(HttpException::class.java) {
            runBlocking { client.confirmCode(base, "t1", "000000", "phone") }
        }
        assertEquals(429, e.code())
    }

    @Test fun `connection test passes only for a working Tangible API`() {
        reply(200, "{\"status\":\"ok\"}")
        runBlocking { client.checkServer(base) }
        assertEquals("/api/healthz", server.takeRequest().path)
        for ((code, body) in listOf(200 to "<!doctype html>", 200 to "", 200 to "[]", 503 to "down", 404 to "{}")) {
            reply(code, body)
            assertThrows("$code $body", Exception::class.java) { runBlocking { client.checkServer(base) } }
        }
    }
}
