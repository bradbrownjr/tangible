package io.github.bradbrownjr.tangible.ui.screen.item

import io.github.bradbrownjr.tangible.data.remote.ItemDto
import io.github.bradbrownjr.tangible.data.repo.putChanged

/** What the edit sheet holds, as typed. */
data class ItemForm(
    val title: String = "",
    val subtitle: String = "",
    val notes: String = "",
    val condition: String = "",
    val quantity: String = "1",
    val purchasePrice: String = "",
    val currentValue: String = "",
    val currency: String = "",
    val locationId: String = "",
    val brand: String = "",
) {
    /**
     * The sheet opens with the saved copy, and the server's may come in later.
     * Takes over what is new in [fresh], except in fields the user has changed
     * since [old].
     */
    fun rebase(old: ItemForm, fresh: ItemForm): ItemForm {
        fun pick(field: ItemForm.() -> String) = if (field() == old.field()) fresh.field() else field()
        return ItemForm(
            title = pick { title },
            subtitle = pick { subtitle },
            notes = pick { notes },
            condition = pick { condition },
            quantity = pick { quantity },
            purchasePrice = pick { purchasePrice },
            currentValue = pick { currentValue },
            currency = pick { currency },
            locationId = pick { locationId },
            brand = pick { brand },
        )
    }

    /**
     * The fields to send for the changes since [old], where null empties a field.
     * Only these, so that an old saved copy never overwrites newer data. Numbers
     * that cannot be read are left out. The brand is not here: it is part of attrs.
     */
    fun changesSince(old: ItemForm): Map<String, Any?> = buildMap {
        fun text(name: String, field: ItemForm.() -> String) = putChanged(name, field(), old.field())
        fun number(name: String, field: ItemForm.() -> String) {
            if (field().isBlank()) text(name, field)
            else if (field() != old.field()) field().trim().toDoubleOrNull()?.let { put(name, it) }
        }
        if (title.isNotBlank()) text("title") { title }
        text("subtitle") { subtitle }
        text("notes") { notes }
        text("condition") { condition }
        if (quantity != old.quantity) quantity.toIntOrNull()?.let { put("quantity", it) }
        number("purchase_price") { purchasePrice }
        number("current_value") { currentValue }
        text("currency") { currency }
        text("location_id") { locationId }
    }
}

fun ItemDto.toForm() = ItemForm(
    title = title,
    subtitle = subtitle.orEmpty(),
    notes = notes.orEmpty(),
    condition = condition.orEmpty(),
    quantity = quantity.toString(),
    purchasePrice = purchase_price?.toString().orEmpty(),
    currentValue = current_value?.toString().orEmpty(),
    currency = currency.orEmpty(),
    locationId = location_id.orEmpty(),
    brand = (attrs["brand"] as? String).orEmpty(),
)
