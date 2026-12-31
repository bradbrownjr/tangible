package io.github.bradbrownjr.tangible.data.repo

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.github.bradbrownjr.tangible.data.local.ItemDao
import io.github.bradbrownjr.tangible.data.local.ItemEntity
import io.github.bradbrownjr.tangible.data.local.toDto
import io.github.bradbrownjr.tangible.data.remote.ItemDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingFeedEntryDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingSourceDto
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

private class FakeItemDao : ItemDao {
    val rows = linkedMapOf<String, ItemEntity>()
    override fun observeActive(): Flow<List<ItemEntity>> = flowOf(rows.values.toList())
    override fun observe(id: String): Flow<ItemEntity?> = flowOf(rows[id])
    override suspend fun getAll() = rows.values.toList()
    override suspend fun upsertAll(rows: List<ItemEntity>) = synchronized(this) { rows.forEach { this.rows[it.id] = it } }
    override suspend fun deleteIn(collectionId: String) {
        synchronized(this) { rows.values.removeAll { it.collectionId == collectionId && it.archivedAt == null } }
    }
    override suspend fun mainPhotoIds() = rows.values.mapNotNull { it.primaryPhotoId }
    override suspend fun forgetPhoto(photoId: String) = Unit
    override suspend fun setMainPhoto(id: String, photoId: String?) = Unit
    override suspend fun delete(id: String) { rows.remove(id) }
    override suspend fun clear() = rows.clear()
}

class ItemRepositoryTest {
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val server = MockWebServer()
    private val dao = FakeItemDao()
    private lateinit var repo: ItemRepository

    @Before fun start() {
        server.start()
        val api = Retrofit.Builder().baseUrl(server.url("/api/"))
            .addConverterFactory(MoshiConverterFactory.create(moshi)).build().create(TangibleApi::class.java)
        repo = ItemRepository(api, dao, moshi, SavedCopy())
    }
    @After fun stop() = server.shutdown()

    private fun json(id: String, collection: String = "c1") =
        """{"id":"$id","collection_id":"$collection","title":"Item $id","notes":"n"}"""

    /** Answers like the server: at most `limit` items from `offset` on. */
    private fun serve(counts: Map<String, Int>, refuse: Set<String> = emptySet()) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val collection = url.queryParameter("collection_id")!!
                if (collection in refuse) return MockResponse().setResponseCode(500)
                val from = url.queryParameter("offset")!!.toInt()
                val limit = url.queryParameter("limit")!!.toInt()
                check(limit <= 500) { "the server refuses more" }
                val until = minOf(from + limit, counts.getValue(collection))
                return MockResponse().setBody((from until until).joinToString(",", "[", "]") { json("$collection-$it", collection) })
            }
        }
    }

    @Test fun `every page of a large collection is saved`() = runBlocking {
        for ((count, requests) in listOf(0 to 1, 499 to 1, 500 to 2, 1203 to 3)) {
            serve(mapOf("c1" to count))
            val before = server.requestCount
            repo.refreshIn("c1")
            assertEquals(count, dao.rows.size)
            assertEquals(requests, server.requestCount - before)
        }
    }

    @Test fun `archived items that were opened before are kept`() = runBlocking {
        server.enqueue(MockResponse().setBody(json("old").replace("}", ""","archived_at":"2026-01-01T00:00:00Z"}""")))
        repo.refresh("old")
        serve(mapOf("c1" to 2))
        repo.refreshIn("c1")
        assertEquals(setOf("old", "c1-0", "c1-1"), dao.rows.keys)
    }

    @Test fun `an edit is not undone by a list that was read before it`() = runBlocking {
        var lists = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.method == "PATCH" -> MockResponse().setBody(json("a").replace("Item a", "New name"))
                ++lists == 1 -> MockResponse().setBody("[${json("a")}]").setHeadersDelay(500, TimeUnit.MILLISECONDS)
                else -> MockResponse().setBody("[${json("a").replace("Item a", "New name")}]")
            }
        }
        val refresh = async(Dispatchers.IO) { repo.refreshIn("c1") }
        while (server.requestCount == 0) delay(10)
        repo.updateFields("a", mapOf("title" to "New name"))
        refresh.await()
        assertEquals("New name", dao.rows.getValue("a").title)
        assertEquals(2, lists)
    }

    @Test fun `entries people added to a list are found, out-of-stock items are not found twice`() {
        fun entry(id: String, kind: String, name: String, brand: String? = null) = ShoppingFeedEntryDto(
            id = id, source = ShoppingSourceDto(kind = kind), collection_id = "c", name = name, brand = brand,
            list_type = "pantry", created_at = "2026-12-31T00:00:00Z",
        )
        val entries = listOf(entry("1", "ad_hoc", "Oat milk"), entry("item:2", "depleted_item", "Milk"), entry("3", "ad_hoc", "Butter", "Milky"))
        val found = searchEntries(entries, "milk")
        assertEquals(setOf("1", "3"), found.map { it.id }.toSet())
        assertEquals("pantry", found.first().list_type)
    }

    @Test fun `one failing collection keeps its saved items and does not stop the others`() {
        serve(mapOf("c1" to 3, "c2" to 2, "c3" to 1))
        runBlocking { repo.refreshAll(listOf("c1", "c2", "c3")) }
        serve(mapOf("c1" to 1, "c2" to 0, "c3" to 4), refuse = setOf("c2"))
        assertThrows(HttpException::class.java) { runBlocking { repo.refreshAll(listOf("c1", "c2", "c3")) } }
        assertEquals(mapOf("c1" to 1, "c2" to 2, "c3" to 4), dao.rows.values.groupingBy { it.collectionId }.eachCount())
    }

    @Test fun `a deleted item is forgotten, but not because of a proxy's error page`() = runBlocking {
        server.enqueue(MockResponse().setBody(json("a")))
        repo.refresh("a")
        for ((body, kept) in listOf("<html>not found</html>" to 1, """{"detail":"Not found"}""" to 0)) {
            server.enqueue(MockResponse().setResponseCode(404).setBody(body))
            assertThrows(HttpException::class.java) { runBlocking { repo.refresh("a") } }
            assertEquals(kept, dao.rows.size)
        }
    }

    @Test fun `emptied fields are sent as null`() = runBlocking {
        server.enqueue(MockResponse().setBody(json("a")))
        repo.updateFields("a", mapOf("notes" to null, "quantity" to 2, "attrs" to mapOf("brand" to "Acme")))
        assertEquals("""{"notes":null,"quantity":2,"attrs":{"brand":"Acme"}}""", server.takeRequest().body.readUtf8())
        assertEquals("Item a", dao.rows.getValue("a").toDto(moshi).title)
    }

    @Test fun `saved items are searched like on the server`() {
        fun item(id: String, title: String, brand: String? = null, archived: Boolean = false) = ItemDto(
            id = id, collection_id = "c", title = title, category_slug = "food.dairy",
            attrs = buildMap { brand?.let { put("brand", it) }; put("year", 1959.0) },
            identifiers = mapOf("upc" to "0123456"), archived_at = if (archived) "2026-01-01T00:00:00Z" else null,
        )
        val items = listOf(
            item("1", "Crème brûlée", "Acme"), item("2", "Creme"), item("3", "Ice cream"), item("4", "Old creme", archived = true),
        )
        fun find(q: String, field: String = "all", archived: Boolean = false) =
            searchItems(items, q, field, archived, limit = 50).map { it.id }
        assertEquals(listOf("2", "1"), find(" CRÈME ", "title"))
        assertEquals(listOf("2", "4", "1"), find("creme", "title", archived = true))
        assertEquals(listOf("1"), find("acme"))
        assertEquals(listOf("1"), find("acme", "brand"))
        assertEquals(emptyList<String>(), find("acme", "title"))
        assertEquals(3, find("1959").size)
        assertEquals(emptyList<String>(), find("1959.0"))
        assertEquals(3, find("0123", "barcode").size)
        assertEquals(3, find("dairy", "category").size)
        assertEquals(1, searchItems(items, "c", "all", false, limit = 1).size)
    }
}
