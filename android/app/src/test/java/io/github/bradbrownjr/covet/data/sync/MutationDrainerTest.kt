package io.github.bradbrownjr.tangible.data.sync

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.github.bradbrownjr.tangible.data.auth.Account
import io.github.bradbrownjr.tangible.data.local.PendingMutationDao
import io.github.bradbrownjr.tangible.data.local.PendingMutationEntity
import io.github.bradbrownjr.tangible.data.local.SavedReplies
import io.github.bradbrownjr.tangible.data.local.SavedReplyDao
import io.github.bradbrownjr.tangible.data.local.SavedReplyEntity
import io.github.bradbrownjr.tangible.data.local.ShoppingFeedItemDao
import io.github.bradbrownjr.tangible.data.local.ShoppingFeedItemEntity
import io.github.bradbrownjr.tangible.data.remote.ShoppingItemCreateRequest
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import io.github.bradbrownjr.tangible.data.repo.SavedCopy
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
    override suspend fun getWaiting() = rows.filter { it.refusedStatus == null }
    override fun observeWaiting(): Flow<List<PendingMutationEntity>> =
        flowOf(rows.filter { it.refusedStatus == null })
    override fun observeRefused(): Flow<List<PendingMutationEntity>> =
        flowOf(rows.filter { it.refusedStatus != null })
    override suspend fun markRefused(id: String, status: Int, detail: String?) {
        rows.replaceAll { if (it.id == id) it.copy(refusedStatus = status, refusedDetail = detail) else it }
    }
    override suspend fun insert(mutation: PendingMutationEntity) { rows.add(mutation) }
    override suspend fun delete(id: String) { rows.removeAll { it.id == id } }
    override suspend fun clear() = rows.clear()
}

private class FakeFeed(vararg ids: String) : ShoppingFeedItemDao {
    val ids = ids.toMutableList()
    override fun observeAll(): Flow<List<ShoppingFeedItemEntity>> = flowOf(emptyList())
    override suspend fun upsertAll(rows: List<ShoppingFeedItemEntity>) { ids += rows.map { it.id } }
    override suspend fun topOf(listType: String) = 0
    override suspend fun deleteIn(listType: String) = Unit
    override suspend fun delete(id: String) { ids.remove(id) }
    override suspend fun clear() = ids.clear()
}

private class FakeReplies : SavedReplyDao {
    val rows = mutableMapOf<String, String>()
    override fun observe(key: String): Flow<String?> = flowOf(rows[key])
    override suspend fun upsert(row: SavedReplyEntity) { rows[row.key] = row.json }
    override suspend fun clear() = rows.clear()
}

class MutationDrainerTest {
    private val replies = FakeReplies()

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

    private fun drain(
        dao: PendingMutationDao,
        account: String? = "brad",
        userId: String? = null,
        feed: ShoppingFeedItemDao = FakeFeed(),
    ): Boolean {
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/"))
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(TangibleApi::class.java)
        return runBlocking {
            MutationDrainer(api, dao, feed, SavedReplies(replies, moshi), SavedCopy(), moshi)
                .drain(account?.let { Account(it, userId) })
        }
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

    @Test fun `refusal from Tangible is kept for the user and not sent again`() {
        for (code in listOf(400, 403, 404, 422)) {
            val dao = FakeDao(purchase("a"), purchase("b"))
            reply(code, "{\"detail\":\"no\"}")
            reply(200)
            assertTrue("$code", drain(dao))
            assertEquals("$code", listOf("a"), dao.rows.map { it.id })
            assertEquals(code, dao.rows.single().refusedStatus)
            assertEquals("no", dao.rows.single().refusedDetail)

            val sent = server.requestCount
            assertTrue("$code", drain(dao))
            assertEquals("$code", sent, server.requestCount)
        }
    }

    @Test fun `already purchased counts as sent`() {
        val dao = FakeDao(purchase("a"))
        reply(409, "{\"detail\":\"Already purchased\"}")
        assertTrue(drain(dao))
        assertTrue(dao.rows.isEmpty())
    }

    @Test fun `conflict on a chore is a refusal`() {
        val dao = FakeDao(
            PendingMutationEntity(id = "c", type = "CREATE_CHORE", payloadJson = "{\"name\":\"Gutters\"}"),
        )
        reply(409, "{\"detail\":\"Idempotency-Key already used\"}")
        assertTrue(drain(dao))
        assertEquals(409, dao.rows.single().refusedStatus)
    }

    @Test fun `validation errors are kept as readable text`() {
        val dao = FakeDao(purchase("a"))
        reply(422, "{\"detail\":[{\"loc\":[\"body\",\"name\"],\"msg\":\"Too long\"},{\"msg\":\"Bad date\"}]}")
        assertTrue(drain(dao))
        assertEquals("Too long. Bad date", dao.rows.single().refusedDetail)
    }

    @Test fun `refused changes are shown only to the account that made them`() {
        val rows = listOf(
            purchase("a", account = "amy").copy(refusedStatus = 404),
            purchase("b", account = "Brad").copy(refusedStatus = 403, refusedDetail = "Forbidden"),
            purchase("old", account = null).copy(refusedStatus = 404),
            PendingMutationEntity(
                id = "x", type = "CREATE_CHORE", payloadJson = "not json", refusedStatus = REFUSED_UNREADABLE,
            ),
        )
        assertEquals(listOf("b", "old", "x"), refusedChanges(rows, Account("brad", null), moshi).map { it.id })
        assertEquals(listOf("a", "old", "x"), refusedChanges(rows, Account("amy", null), moshi).map { it.id })
        assertTrue(refusedChanges(rows, null, moshi).isEmpty())
        assertEquals("entry-b", refusedChanges(rows, Account("brad", null), moshi).first().payload.entry_id)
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

    @Test fun `the same name on another server is another account`() {
        val dao = FakeDao(
            PendingMutationEntity("c", "CREATE_CHORE", """{"name":"Dust","account":"brad","account_id":"home"}"""),
        )
        assertTrue(drain(dao, userId = "work"))
        assertEquals(0, server.requestCount)
        reply(201, """{"id":"1","name":"Dust"}""")
        assertTrue(drain(dao, userId = "home"))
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
        assertEquals(listOf("x", "y"), dao.rows.map { it.id })
        assertTrue(dao.rows.all { it.refusedStatus == REFUSED_UNREADABLE })
    }

    @Test fun `sent entries leave the saved shopping list and refused ones stay`() {
        val restock = PendingMutationEntity(
            id = "c",
            type = "RESTOCK_DEPLETED_ITEM",
            payloadJson = """{"item_id":"milk","quantity":1,"account":"brad"}""",
        )
        val feed = FakeFeed("entry-a", "entry-b", "item:milk", "entry-other")
        reply(200)
        reply(403, """{"detail":"Not allowed"}""")
        reply(200, """{"id":"l","item_id":"milk","quantity":1,"created_at":"2026-12-31T00:00:00Z"}""")
        assertTrue(drain(FakeDao(purchase("a"), purchase("b"), restock), feed = feed))
        assertEquals(listOf("entry-b", "entry-other"), feed.ids)
    }

    @Test fun `waiting entries are hidden only for the account that checked them off`() {
        val restock = PendingMutationEntity("c", "RESTOCK_DEPLETED_ITEM", """{"item_id":"milk","account":"brad"}""")
        val chore = PendingMutationEntity("d", "CREATE_CHORE", """{"name":"Dust","account":"brad"}""")
        val rows = listOf(purchase("a"), purchase("b", account = "amy"), restock, chore)
        assertEquals(setOf("entry-a", "item:milk"), waitingChanges(rows, Account("brad", null), moshi).goneEntryIds())
        assertEquals(setOf("entry-b"), waitingChanges(rows, Account("Amy", null), moshi).goneEntryIds())
    }

    private fun onEntry(id: String, type: String, entry: String = "e1") = PendingMutationEntity(
        id = id,
        type = type,
        payloadJson = moshi.adapter(PendingPayload::class.java).toJson(
            PendingPayload(
                entry_id = entry,
                name = "Milk",
                new_entry = ShoppingItemCreateRequest(id = entry, collection_id = "c1", name = "Milk", quantity = 2)
                    .takeIf { type == ADD_SHOPPING_ENTRY },
            ),
        ),
    )

    private val added = """{"id":"e1","collection_id":"c1","name":"Milk","quantity":2,"created_at":"x"}"""

    @Test fun `an entry added offline is sent before it is checked off`() {
        val feed = FakeFeed()
        reply(201, added)
        reply(200)
        assertTrue(drain(FakeDao(onEntry("a", ADD_SHOPPING_ENTRY), onEntry("b", "PURCHASE_SHOPPING_ITEM")), feed = feed))
        val request = server.takeRequest()
        assertEquals("POST /api/lists", "${request.method} ${request.path}")
        assertEquals(
            """{"id":"e1","collection_id":"c1","name":"Milk","quantity":2,"list_type":"groceries"}""",
            request.body.readUtf8(),
        )
        assertEquals("/api/lists/e1/purchase", server.takeRequest().path)
        assertTrue(feed.ids.isEmpty())

        reply(201, added)
        assertTrue(drain(FakeDao(onEntry("a", ADD_SHOPPING_ENTRY)), feed = feed))
        assertEquals(listOf("e1"), feed.ids)

        // The answer to the first attempt was lost, and somebody purchased it since.
        reply(201, added.replace("}", ""","purchased_at":"x"}"""))
        assertTrue(drain(FakeDao(onEntry("a", ADD_SHOPPING_ENTRY)), feed = feed))
        assertTrue(feed.ids.isEmpty())
    }

    @Test fun `changes to an entry wait until it is added`() {
        val dao = FakeDao(
            onEntry("a", ADD_SHOPPING_ENTRY), onEntry("b", "PURCHASE_SHOPPING_ITEM"),
            onEntry("c", DELETE_SHOPPING_ENTRY, "e2"),
        )
        reply(500)
        reply(204, "")
        assertFalse(drain(dao))
        assertEquals(listOf("a", "b"), dao.rows.map { it.id })
        assertEquals(2, server.requestCount)
    }

    @Test fun `an entry that could not be added cannot be checked off either`() {
        val dao = FakeDao(onEntry("a", ADD_SHOPPING_ENTRY), onEntry("b", "PURCHASE_SHOPPING_ITEM"))
        reply(403, """{"detail":"Forbidden"}""")
        assertTrue(drain(dao))
        assertEquals(1, server.requestCount)
        assertEquals(listOf("a" to 403, "b" to 403), dao.rows.map { it.id to it.refusedStatus })
    }

    @Test fun `a refused entry is remembered when sending is cut short`() {
        val refused = onEntry("a", ADD_SHOPPING_ENTRY).copy(refusedStatus = 403, refusedDetail = "Forbidden")
        val dao = FakeDao(refused, onEntry("b", "PURCHASE_SHOPPING_ITEM"))
        assertTrue(drain(dao))
        assertEquals(listOf("a" to 403, "b" to 403), dao.rows.map { it.id to it.refusedStatus })
        val deleted = FakeDao(refused, onEntry("b", DELETE_SHOPPING_ENTRY))
        assertTrue(drain(deleted))
        assertTrue(deleted.rows.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun `an entry that could not be added and was deleted needs no message`() {
        val dao = FakeDao(onEntry("a", ADD_SHOPPING_ENTRY), onEntry("b", DELETE_SHOPPING_ENTRY))
        reply(403, """{"detail":"Forbidden"}""")
        assertTrue(drain(dao))
        assertEquals(1, server.requestCount)
        assertTrue(dao.rows.isEmpty())
    }

    @Test fun `an entry that is gone counts as deleted`() {
        val inStock = PendingMutationEntity("c", MARK_IN_STOCK, """{"item_id":"milk","name":"Milk"}""")
        val feed = FakeFeed("e1", "item:milk", "e2")
        reply(404, """{"detail":"Not found"}""")
        reply(200, """{"id":"milk"}""")
        reply(403, """{"detail":"Forbidden"}""")
        val dao = FakeDao(onEntry("a", DELETE_SHOPPING_ENTRY), inStock, onEntry("b", DELETE_SHOPPING_ENTRY, "e2"))
        assertTrue(drain(dao, feed = feed))
        assertEquals("DELETE /api/lists/e1", server.takeRequest().let { "${it.method} ${it.path}" })
        val request = server.takeRequest()
        assertEquals("PATCH /api/items/milk", "${request.method} ${request.path}")
        assertEquals("""{"depleted":false}""", request.body.readUtf8())
        assertEquals(listOf("b" to 403), dao.rows.map { it.id to it.refusedStatus })
        assertEquals(listOf("e2"), feed.ids)
    }

    private fun completion(id: String, type: String, payload: String) =
        PendingMutationEntity(id, type, payload, createdAt = 1_767_000_000_000)

    private fun chore(id: String, lastDone: String? = null, interval: Int? = 7) =
        """{"id":"$id","name":"Chore $id","collection_id":"c1","created_at":"x","updated_at":"x"""" +
            (interval?.let { ""","interval_days":$it""" } ?: "") +
            (lastDone?.let { ""","last_completed_at":"$it"}""" } ?: "}")

    @Test fun `completed chore is sent with its time and updates the saved lists`() {
        replies.rows["chores:c1"] = "[${chore("1")},${chore("2")},${chore("3", interval = null)}]"
        replies.rows["alerts"] = """[{"id":"chore-1","kind":"chore_due","severity":"critical","title":"a"},
            {"id":"chore-2","kind":"chore_due","severity":"critical","title":"b"}]"""
        val dao = FakeDao(
            completion("a", "COMPLETE_CHORE", """{"chore_id":"1","name":"Chore 1","notes":"wiped"}"""),
            completion("b", "COMPLETE_CHORE", """{"chore_id":"3","name":"Chore 3"}"""),
        )
        reply(200, chore("1", lastDone = "2025-12-29T09:20:00Z").replace("}", ""","next_due_at":"2026-01-05T09:20:00Z"}"""))
        reply(200, chore("3", lastDone = "2025-12-29T09:20:00Z", interval = null))
        assertTrue(drain(dao))
        assertTrue(dao.rows.isEmpty())
        val request = server.takeRequest()
        assertEquals("/api/chores/1/complete", request.path)
        assertEquals("a", request.getHeader("Idempotency-Key"))
        assertEquals("""{"completed_at":"2025-12-29T09:20:00Z","notes":"wiped"}""", request.body.readUtf8())
        // The one-time chore is done for good, the other one stays with its new date.
        val saved = replies.rows.getValue("chores:c1")
        assertTrue(saved, "\"last_completed_at\":\"2025-12-29T09:20:00Z\"" in saved && "Chore 2" in saved)
        assertFalse(saved, "Chore 3" in saved)
        val alerts = replies.rows.getValue("alerts")
        assertTrue(alerts, "2026-01-05T09:20:00Z" in alerts.substringBefore("chore-2") && "chore-2" in alerts)
    }

    @Test fun `later completions of a chore wait for the first one`() {
        val dao = FakeDao(
            completion("a", "COMPLETE_CHORE", """{"chore_id":"1"}"""),
            completion("b", "COMPLETE_CHORE", """{"chore_id":"1"}"""),
            completion("c", "COMPLETE_CHORE", """{"chore_id":"2"}"""),
        )
        reply(500)
        reply(200, chore("2"))
        assertFalse(drain(dao))
        assertEquals(listOf("a", "b"), dao.rows.map { it.id })
        assertEquals(2, server.requestCount)
    }

    @Test fun `a new chore goes on the saved list`() {
        replies.rows["chores:c1"] = "[${chore("1")}]"
        reply(201, chore("2"))
        assertTrue(drain(FakeDao(completion("a", "CREATE_CHORE", """{"collection_id":"c1","name":"Chore 2"}"""))))
        assertTrue("Chore 2" in replies.rows.getValue("chores:c1"))
    }

    @Test fun `chore that is no longer due is a refusal, a completed task is not`() {
        replies.rows["tasks"] =
            """[{"id":"t","collection_id":"c1","title":"Tap","created_at":"x","updated_at":"x"}]"""
        val dao = FakeDao(
            completion("a", "COMPLETE_CHORE", """{"chore_id":"1","name":"Dust"}"""),
            completion("b", "COMPLETE_TASK", """{"task_id":"t","name":"Tap"}"""),
        )
        reply(409, """{"detail":"Not due until 2026-01-07"}""")
        reply(409, """{"detail":"Task already completed"}""")
        assertTrue(drain(dao))
        assertEquals(listOf("a"), dao.rows.map { it.id })
        assertEquals(409, dao.rows.single().refusedStatus)
        assertEquals("[]", replies.rows["tasks"])
        server.takeRequest()
        val request = server.takeRequest()
        assertEquals("/api/tasks/t/complete", request.path)
        assertEquals("""{"completed_at":"2025-12-29T09:20:00Z"}""", request.body.readUtf8())
    }

    @Test fun `a list that was never saved is not made up`() {
        val dao = FakeDao(completion("b", "COMPLETE_TASK", """{"task_id":"t","name":"Tap"}"""))
        reply(200)
        assertTrue(drain(dao))
        assertTrue(replies.rows.isEmpty())
    }
}
