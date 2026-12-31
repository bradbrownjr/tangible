package io.github.bradbrownjr.tangible.ui.screen.item

import org.junit.Assert.assertEquals
import org.junit.Test

class ItemFormTest {
    private val saved = ItemForm(title = "Drill", notes = "Garage", quantity = "1", purchasePrice = "20.0", locationId = "l1")

    @Test fun `newer data from the server does not replace what the user typed`() {
        val typed = saved.copy(notes = "Lent to Sam")
        val fresh = saved.copy(title = "Cordless drill", notes = "Basement", quantity = "2")
        assertEquals(fresh.copy(notes = "Lent to Sam"), typed.rebase(saved, fresh))
        assertEquals(fresh, saved.rebase(saved, fresh))
    }

    @Test fun `only changed fields are sent and emptied ones as null`() {
        assertEquals(emptyMap<String, Any?>(), saved.changesSince(saved))
        assertEquals(emptyMap<String, Any?>(), saved.copy(title = "Drill ").changesSince(saved))
        assertEquals(
            mapOf("title" to "Cordless drill", "notes" to null, "quantity" to 3, "purchase_price" to null, "current_value" to 12.5, "location_id" to null),
            saved.copy(title = " Cordless drill", notes = " ", quantity = "3", purchasePrice = "", currentValue = "12.5", locationId = "")
                .changesSince(saved),
        )
    }

    @Test fun `values the server cannot use are left out`() {
        assertEquals(emptyMap<String, Any?>(), saved.copy(title = " ", quantity = "", purchasePrice = "20,5").changesSince(saved))
    }
}
