package io.github.bradbrownjr.tangible.data.local

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import io.github.bradbrownjr.tangible.data.remote.CollectionDto
import io.github.bradbrownjr.tangible.data.remote.ItemDto

class MappersTest {

    private val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    @Test
    fun `collection round-trips dto to entity to dto`() {
        val dto = CollectionDto(
            id = "c1",
            name = "Vinyl",
            description = "Records",
            icon = null,
            is_public = false,
            owner_id = "u1",
            default_category_slug = "music",
            linked_list_type_slug = "vinyl",
            my_role = "owner",
        )
        val back = dto.toEntity().toDto()
        assertEquals(dto, back)
    }

    @Test
    fun `item round-trips with identifiers`() {
        val dto = ItemDto(
            id = "i1",
            collection_id = "c1",
            category_id = "cat-vinyl",
            category_slug = "music.vinyl",
            primary_photo_id = "p1",
            title = "Kind of Blue",
            subtitle = "Miles Davis",
            notes = null,
            condition = "VG+",
            quantity = 1,
            purchase_price = 19.99,
            current_value = null,
            rollup_current_value = 25.5,
            currency = "USD",
            location_id = "loc1",
            location_path = listOf("Home", "Office", "Shelf A"),
            identifiers = mapOf("upc" to "074646493427"),
            attrs = mapOf("year" to 1959.0),
            wanted = true,
            archived_at = "2026-12-01T00:00:00Z",
        )
        val back = dto.toEntity(moshi).toDto(moshi)
        assertEquals(dto, back)
    }
}

