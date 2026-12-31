package io.github.bradbrownjr.tangible.data.repo

import io.github.bradbrownjr.tangible.data.newId
import io.github.bradbrownjr.tangible.data.remote.PhotoDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingFeedEntryDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingItemCreateRequest
import io.github.bradbrownjr.tangible.data.remote.ShoppingSourceDto
import io.github.bradbrownjr.tangible.data.remote.UserListTypeDto
import io.github.bradbrownjr.tangible.data.sync.ADD_SHOPPING_ENTRY
import io.github.bradbrownjr.tangible.data.sync.DELETE_SHOPPING_ENTRY
import io.github.bradbrownjr.tangible.data.sync.MARK_IN_STOCK
import io.github.bradbrownjr.tangible.data.sync.PendingPayload
import io.github.bradbrownjr.tangible.data.sync.WaitingChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ShoppingFeedTest {
    private fun entry(id: String, kind: String = "ad_hoc") =
        ShoppingFeedEntryDto(id, ShoppingSourceDto(kind), collection_id = "c1", name = id, created_at = "x")

    private fun change(type: String, payload: PendingPayload) = WaitingChange(type, payload, Instant.EPOCH)

    private fun added(id: String, list: String = "groceries") = change(
        ADD_SHOPPING_ENTRY,
        PendingPayload(
            entry_id = id,
            new_entry = ShoppingItemCreateRequest(id, "c1", name = id, quantity = 3, notes = "ripe", list_type = list),
        ),
    )

    @Test fun `waiting changes are shown as made`() {
        val saved = listOf(entry("bread"), entry("milk"), entry("item:rice", "depleted_item"))
        val shown = saved.withWaiting(
            listOf(
                added("apples"),
                added("screws", list = "hardware"),
                added("typo"),
                change(DELETE_SHOPPING_ENTRY, PendingPayload(entry_id = "typo")),
                change("PURCHASE_SHOPPING_ITEM", PendingPayload(entry_id = "milk")),
                change(MARK_IN_STOCK, PendingPayload(item_id = "rice")),
            ),
        )
        assertEquals(listOf("screws", "apples", "bread"), shown.map { it.id })
        assertEquals(listOf("hardware", "groceries", "groceries"), shown.map { it.list_type })
        assertEquals(3 to "ripe", shown[1].quantity to shown[1].notes)
    }

    @Test fun `an entry the server has is not shown twice`() {
        assertEquals(1, listOf(entry("apples")).withWaiting(listOf(added("apples"))).size)
    }

    @Test fun `an item is copied to a list that exists`() {
        fun list(slug: String, collection: String? = null) =
            UserListTypeDto(id = slug, slug = slug, label = slug, linked_collection_id = collection)
        val lists = listOf(list("books", "c-books"), list("groceries", "c-food"), list("hardware"))
        assertEquals("books", lists.listFor("c-books")?.slug)
        assertEquals("groceries", lists.listFor("shared")?.slug)
        assertEquals("books", (lists - lists[1]).listFor("shared")?.slug)
        assertEquals(null, emptyList<UserListTypeDto>().listFor("c-books"))
    }

    @Test fun `the main photo is shown before the list of photos is saved`() {
        assertEquals(listOf("p1"), emptyList<PhotoDto>().withMain("i", "p1").map { it.id })
        val both = emptyList<PhotoDto>().withMain("i", "p2").withMain("i", "p1")
        assertEquals(listOf("p1", "p2"), both.map { it.id })
        assertEquals(both, both.withMain("i", "p2"))
        assertEquals(both, both.withMain("i", null))
    }

    @Test fun `new ids have the format the server accepts`() {
        val ids = List(1000) { newId() }
        assertTrue(ids.all { Regex("[0-7][0-9A-HJKMNP-TV-Z]{25}").matches(it) })
        assertEquals(1000, ids.toSet().size)
        // The first ten characters are the time, so later ones sort last.
        assertTrue(newId(1_000).take(10) < newId(2_000).take(10))
        assertEquals("0000000001", newId(1).take(10))
    }
}
