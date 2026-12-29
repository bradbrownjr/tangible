package io.github.bradbrownjr.tangible.data.sync

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.github.bradbrownjr.tangible.data.local.PendingMutationDao
import io.github.bradbrownjr.tangible.data.local.PendingMutationEntity
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

private class FakeDao(vararg rows: PendingMutationEntity) : PendingMutationDao {
    val rows = rows.toMutableList()
    override suspend fun getAll() = rows.toList()
    override fun observeCount(): Flow<Int> = flowOf(rows.size)
    override suspend fun insert(mutation: PendingMutationEntity) { rows.add(mutation) }
    override suspend fun delete(id: String) { rows.removeAll { it.id == id } }
    override suspend fun clear() = rows.clear()
}

class MutationDrainerTest {
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val server = MockWebServer()

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun purchase(id: String, account: String? = "brad") = PendingMutationEntity(
        id = id,
        type = "PURCHASE_SHOPPING_ITEM",
        payloadJson = moshi.adapter(PendingPayload::class.java)
            .toJson(PendingPayload(entry_id = "entry-$id", account = account)),
        createdAt = 1_767_000_000_000,
    )

    private fun reply(code: Int, body: String = "{}") {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
    }

    private fun drain(dao: PendingMutationDao, account: String? = "brad"): Boolean {
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/"))
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(TangibleApi::class.java)
        return runBlocking { MutationDrainer(api, dao, moshi).drain(account) }
    }

    @Test fun `sent change leaves the queue with its key and original date`() {
        val dao = FakeDao(purchase("a"))
        reply(200)
        assertTrue(drain(dao))
        assertTrue(dao.rows.isEmpty())
        val request = server.takeRequest()
        assertEquals("/api/lists/entry-a/purchase", request.path)
        assertEquals("a", request.getHeader("Idempotency-Key"))
        assertEquals("{\"purchased_at\":\"2025-12-29T09:20:00Z\"}", request.body.readUtf8())
    }

    @Test fun `server errors keep the change and later ones still go`() {
        for (code in listOf(500, 502, 503, 408, 429)) {
            val dao = FakeDao(purchase("a"), purchase("b"))
            reply(code, "{\"detail\":\"later\"}")
            // OkHttp repeats a request once by itself after a 408.
            if (code == 408) reply(code, "{\"detail\":\"later\"}")
            reply(200)
            assertFalse("$code", drain(dao))
            assertEquals("$code", listOf("a"), dao.rows.map { it.id })
        }
    }

    @Test fun `lost connection keeps everything`() {
        val dao = FakeDao(purchase("a"), purchase("b"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertFalse(drain(dao))
        assertEquals(2, dao.rows.size)
    }

    @Test fun `refusal from Tangible drops the change`() {
        for (code in listOf(400, 403, 404, 409, 422)) {
            val dao = FakeDao(purchase("a"))
            reply(code, "{\"detail\":\"no\"}")
            assertTrue("$code", drain(dao))
            assertTrue("$code", dao.rows.isEmpty())
        }
    }

    @Test fun `error page from a proxy keeps the change`() {
        for (body in listOf("404 page not found", "<html></html>", "", "[]")) {
            val dao = FakeDao(purchase("a"))
            reply(404, body)
            assertFalse(body, drain(dao))
            assertEquals(body, 1, dao.rows.size)
        }
    }

    @Test fun `signed out keeps everything and stops`() {
        val dao = FakeDao(purchase("a"), purchase("b"))
        reply(401, "{\"detail\":\"Not authenticated\"}")
        assertTrue(drain(dao))
        assertEquals(2, dao.rows.size)
        assertEquals(1, server.requestCount)
    }

    @Test fun `change from another account waits for that account`() {
        val dao = FakeDao(purchase("a", account = "amy"))
        assertTrue(drain(dao, account = "brad"))
        assertEquals(0, server.requestCount)
        assertEquals(1, dao.rows.size)
        reply(200)
        assertTrue(drain(dao, account = "Amy"))
        assertTrue(dao.rows.isEmpty())
    }

    @Test fun `chore queued by the previous version is still sent`() {
        val dao = FakeDao(
            PendingMutationEntity(
                id = "c",
                type = "CREATE_CHORE",
                payloadJson = "{\"collection_id\":null,\"name\":\"Gutters\",\"notes\":null,\"interval_days\":30}",
            )
        )
        reply(201, "{\"id\":\"1\",\"name\":\"Gutters\"}")
        assertTrue(drain(dao))
        assertTrue(dao.rows.isEmpty())
        val request = server.takeRequest()
        assertEquals("/api/chores", request.path)
        assertEquals("c", request.getHeader("Idempotency-Key"))
        assertEquals("{\"name\":\"Gutters\",\"interval_days\":30}", request.body.readUtf8())
    }

    @Test fun `unreadable and unknown changes do not block the queue`() {
        val dao = FakeDao(
            PendingMutationEntity(id = "x", type = "PURCHASE_SHOPPING_ITEM", payloadJson = "not json"),
            PendingMutationEntity(id = "y", type = "NO_SUCH_TYPE", payloadJson = "{}"),
            purchase("a"),
        )
        reply(200)
        assertTrue(drain(dao))
        assertTrue(dao.rows.isEmpty())
    }
}
