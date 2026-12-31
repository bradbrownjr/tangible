package io.github.bradbrownjr.tangible.data.repo

import io.github.bradbrownjr.tangible.data.remote.ItemDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingFeedEntryDto
import java.text.Normalizer

// Same keys as the server's search (api/items.py).
private val BARCODE_KEYS = listOf("barcode", "ean", "ean13", "ean8", "upc", "upc_a", "upc_e", "isbn", "qr")
private val SERIAL_KEYS = listOf("serial", "sn", "serial_number", "service_tag", "imei")

/**
 * The server's item search, done on the phone when the server cannot be reached.
 * Tags and attached documents are not on the phone, so it does not look there.
 */
internal fun searchItems(
    items: List<ItemDto>,
    q: String,
    field: String?,
    includeArchived: Boolean,
    limit: Int,
): List<ItemDto> {
    return items
        .filter { includeArchived || it.archived_at == null }
        .bestMatches(q) { it.searchText(field) }
        .take(limit)
}

/** The entries people added to a list, as the server's search shows them. */
internal fun searchEntries(entries: List<ShoppingFeedEntryDto>, q: String): List<ItemDto> = entries
    // The others are out-of-stock items, which are found as items.
    .filter { it.source.kind == "ad_hoc" }
    .map {
        ItemDto(
            id = it.id,
            collection_id = it.collection_id,
            category_slug = it.category_slug,
            title = it.name,
            subtitle = it.brand,
            notes = it.notes,
            quantity = it.quantity,
            wanted = it.list_type == "wish_list",
            list_type = it.list_type,
        )
    }
    .bestMatches(q) { listOfNotNull(it.title, it.subtitle, it.notes, it.category_slug).joinToString(" ") }

private fun List<ItemDto>.bestMatches(q: String, text: (ItemDto) -> String): List<ItemDto> {
    val wanted = q.trim().folded()
    return mapNotNull { item ->
        val found = text(item).folded()
        when {
            found == wanted -> item to 2.0
            wanted in found -> item to wanted.length.toDouble() / found.length
            else -> null
        }
    }
        .sortedWith(compareByDescending<Pair<ItemDto, Double>> { it.second }.thenBy { it.first.title })
        .map { it.first }
}

private fun ItemDto.searchText(field: String?): String = when (field) {
    "title" -> listOf(title)
    "brand" -> listOf(listOf("brand", "manufacturer", "maker").firstNotNullOfOrNull { attrs.text(it) })
    "category" -> listOf(category_slug)
    "notes" -> listOf(subtitle, notes)
    "barcode" -> BARCODE_KEYS.map { identifiers.text(it) }
    "serial" -> SERIAL_KEYS.map { identifiers.text(it) } + SERIAL_KEYS.map { attrs.text(it) }
    else -> listOf(title, subtitle, notes) + attrs.keys.map { attrs.text(it) } +
        identifiers.keys.map { identifiers.text(it) } + category_slug
}.filterNot { it.isNullOrBlank() }.joinToString(" ")

private fun Map<String, Any?>.text(key: String): String? = when (val value = this[key]) {
    null -> null
    // JSON numbers are read as Double, which would turn 1959 into "1959.0".
    is Double -> if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
    else -> value.toString()
}?.takeIf { it.isNotBlank() }

private val ACCENTS = Regex("\\p{M}+")

private fun String.folded(): String = Normalizer.normalize(this, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()
