package io.github.bradbrownjr.tangible.data.repo

import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import io.github.bradbrownjr.tangible.data.local.CategoryDao
import io.github.bradbrownjr.tangible.data.local.CollectionDao
import io.github.bradbrownjr.tangible.data.local.ItemDao
import io.github.bradbrownjr.tangible.data.local.LocationDao
import io.github.bradbrownjr.tangible.data.local.SavedReplies
import io.github.bradbrownjr.tangible.data.local.ShoppingFeedItemDao
import io.github.bradbrownjr.tangible.data.local.flattenToEntities
import io.github.bradbrownjr.tangible.data.local.toDto
import io.github.bradbrownjr.tangible.data.local.toEntity
import io.github.bradbrownjr.tangible.data.local.toFeedEntry
import io.github.bradbrownjr.tangible.data.local.toTreeDtos
import io.github.bradbrownjr.tangible.data.remote.CategoryDto
import io.github.bradbrownjr.tangible.data.remote.PurchaseRequest
import io.github.bradbrownjr.tangible.data.newId
import io.github.bradbrownjr.tangible.data.sync.ADD_SHOPPING_ENTRY
import io.github.bradbrownjr.tangible.data.sync.DELETE_SHOPPING_ENTRY
import io.github.bradbrownjr.tangible.data.sync.MARK_IN_STOCK
import io.github.bradbrownjr.tangible.data.sync.MutationQueue
import io.github.bradbrownjr.tangible.data.sync.PendingPayload
import io.github.bradbrownjr.tangible.data.sync.WaitingChange
import io.github.bradbrownjr.tangible.data.sync.depletedEntryId
import io.github.bradbrownjr.tangible.data.sync.goneEntryIds
import io.github.bradbrownjr.tangible.data.remote.ContactDto
import io.github.bradbrownjr.tangible.data.remote.CollectionCreate
import io.github.bradbrownjr.tangible.data.remote.CollectionDto
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import io.github.bradbrownjr.tangible.data.remote.ItemCreate
import io.github.bradbrownjr.tangible.data.remote.ItemBulkArchiveRequest
import io.github.bradbrownjr.tangible.data.remote.ItemBulkDeleteRequest
import io.github.bradbrownjr.tangible.data.remote.ItemBulkLendRequest
import io.github.bradbrownjr.tangible.data.remote.ItemBulkPatchRequest
import io.github.bradbrownjr.tangible.data.remote.ItemBulkRestoreRequest
import io.github.bradbrownjr.tangible.data.remote.ItemBulkTagRequest
import io.github.bradbrownjr.tangible.data.remote.ItemDto
import io.github.bradbrownjr.tangible.data.remote.ItemPatch
import io.github.bradbrownjr.tangible.data.remote.LocationCreate
import io.github.bradbrownjr.tangible.data.remote.LocationDto
import io.github.bradbrownjr.tangible.data.remote.LocationPatch
import io.github.bradbrownjr.tangible.data.remote.ManualBundleDto
import io.github.bradbrownjr.tangible.data.remote.PhotoDto
import io.github.bradbrownjr.tangible.data.remote.RestockRequest
import io.github.bradbrownjr.tangible.data.remote.TagDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingFeedEntryDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingItemCreateRequest
import io.github.bradbrownjr.tangible.data.remote.ShoppingItemReadDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingSourceDto
import io.github.bradbrownjr.tangible.data.remote.UserListTypeDto
import io.github.bradbrownjr.tangible.data.remote.tangibleDetail
import io.github.bradbrownjr.tangible.data.remote.ShoppingStoreDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingAisleDto
import io.github.bradbrownjr.tangible.data.remote.ShoppingStoreCreate
import io.github.bradbrownjr.tangible.data.remote.ShoppingStorePatch
import io.github.bradbrownjr.tangible.data.remote.ShoppingAisleCreate
import io.github.bradbrownjr.tangible.data.remote.ShoppingAislePatch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/*
 * Reading works the same in every repository: `observe...()` gives what is saved
 * on the phone, now and after every change, and `refresh...()` replaces that with
 * the server's current data or throws. Screens show the first and call the second.
 * Both kinds of write, after a refresh and after a change, go through [SavedCopy].
 */

@Singleton
class CollectionRepository @Inject constructor(
    private val api: TangibleApi,
    private val dao: CollectionDao,
    private val moshi: Moshi,
    private val copy: SavedCopy,
) {
    fun observe(): Flow<List<CollectionDto>> =
        dao.observeAll().map { rows -> rows.map { it.toDto() } }.distinctUntilChanged()

    suspend fun refresh(): List<CollectionDto> =
        copy.refresh(api::listCollections) { remote -> dao.replaceAll(remote.map { it.toEntity() }) }

    private suspend fun save(collection: CollectionDto) = dao.upsertAll(listOf(collection.toEntity()))

    suspend fun create(
        name: String,
        description: String? = null,
        defaultCategorySlug: String? = null,
    ): CollectionDto {
        val new = CollectionCreate(
            name = name,
            description = description,
            default_category_slug = defaultCategorySlug,
        )
        return copy.change({ api.createCollection(new) }, ::save)
    }

    /** Sends only [fields], where null empties a field. */
    suspend fun updateFields(id: String, fields: Map<String, Any?>): CollectionDto =
        copy.change({ api.patchCollection(id, moshi.fieldsBody(fields)) }, ::save)

    suspend fun delete(id: String) = copy.change({ api.deleteCollection(id) }) { dao.delete(id) }
}

@Singleton
class CategoryRepository @Inject constructor(
    private val api: TangibleApi,
    private val dao: CategoryDao,
    private val copy: SavedCopy,
) {
    fun observe(): Flow<List<CategoryDto>> =
        dao.observeAll().map { rows -> rows.map { it.toDto() } }.distinctUntilChanged()

    suspend fun refresh() =
        copy.refresh(api::listCategories) { remote -> dao.replaceAll(remote.map { it.toEntity() }) }
}

@Singleton
class ItemRepository @Inject constructor(
    private val api: TangibleApi,
    private val dao: ItemDao,
    private val moshi: Moshi,
    private val copy: SavedCopy,
) {
    suspend fun listTags(): List<TagDto> = api.listTags()

    suspend fun listContacts(): List<ContactDto> = api.listContacts()

    /** Items that are not archived, by collection id. */
    fun observeByCollection(): Flow<Map<String, List<ItemDto>>> =
        dao.observeActive().conflate()
            .map { rows -> rows.map { it.toDto(moshi) }.groupBy { it.collection_id } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observe(id: String): Flow<ItemDto?> =
        dao.observe(id).map { it?.toDto(moshi) }.distinctUntilChanged()

    suspend fun refreshAll(collectionIds: List<String>) =
        refreshEach(collectionIds.map { id -> { refreshIn(id) } })

    suspend fun refreshIn(collectionId: String) = withContext(Dispatchers.Default) {
        copy.refresh(
            read = {
                val rows = mutableListOf<ItemDto>()
                do {
                    val page = api.listItems(collectionId, limit = PAGE_SIZE, offset = rows.size)
                    rows += page
                } while (page.size == PAGE_SIZE)
                rows.map { it.toEntity(moshi) }
            },
            save = { dao.replaceIn(collectionId, it) },
        )
    }

    private suspend fun save(item: ItemDto) = dao.upsertAll(listOf(item.toEntity(moshi)))

    suspend fun create(
        collectionId: String,
        categorySlug: String,
        title: String,
        subtitle: String? = null,
        identifiers: Map<String, String> = emptyMap(),
        attrs: Map<String, Any?> = emptyMap(),
        templateId: String? = null,
    ): ItemDto {
        val new = ItemCreate(
            collection_id = collectionId,
            category = categorySlug,
            title = title,
            subtitle = subtitle,
            identifiers = identifiers,
            attrs = attrs,
            template_id = templateId,
        )
        return copy.change({ api.createItem(new) }, ::save)
    }

    suspend fun refresh(id: String): ItemDto = copy.refresh<Result<ItemDto>>(
        read = {
            try {
                Result.success(api.getItem(id))
            } catch (e: HttpException) {
                // Deleted or no longer shared. A proxy's own 404 page says nothing about the item.
                if (e.code() !in setOf(403, 404) || e.tangibleDetail(moshi) == null) throw e
                Result.failure(e)
            }
        },
        save = { answer -> answer.fold({ save(it) }, { dao.delete(id) }) },
    ).getOrThrow()

    /** Sends only [fields], where null empties a field. */
    suspend fun updateFields(id: String, fields: Map<String, Any?>): ItemDto =
        copy.change({ api.patchItemFields(id, moshi.fieldsBody(fields)) }, ::save)

    suspend fun update(id: String, patch: io.github.bradbrownjr.tangible.data.remote.ItemPatch): ItemDto =
        copy.change({ api.patchItem(id, patch) }, ::save)

    suspend fun update(id: String, depleted: Boolean? = null): ItemDto {
        val patch = ItemPatch(depleted = depleted)
        return update(id, patch)
    }

    suspend fun shoppingList(): List<ItemDto> {
        return api.getShoppingList()
    }

    suspend fun search(q: String, field: String, includeArchived: Boolean, limit: Int): List<ItemDto> =
        api.searchItems(q = q, field = field, includeArchived = includeArchived, limit = limit)

    /** [search] among the items saved on the phone. */
    suspend fun searchSaved(q: String, field: String, includeArchived: Boolean, limit: Int): List<ItemDto> =
        withContext(Dispatchers.Default) {
            searchItems(dao.getAll().map { it.toDto(moshi) }, q, field, includeArchived, limit)
        }

    suspend fun restock(itemId: String, quantity: Int = 1, useByDate: String? = null) {
        api.restockItem(
            itemId,
            RestockRequest(
                quantity = quantity,
                purchased_at = java.time.OffsetDateTime.now().toString(),
                use_by_date = useByDate,
                mark_in_stock = true,
            ),
        )
    }

    suspend fun delete(id: String) = copy.change({ api.deleteItem(id) }) { dao.delete(id) }

    suspend fun bulkPatch(
        collectionId: String,
        itemIds: List<String>,
        depleted: Boolean? = null,
        wanted: Boolean? = null,
        locationId: String? = null,
    ) {
        if (itemIds.isEmpty()) return
        api.bulkPatchItems(
            ItemBulkPatchRequest(
                collection_id = collectionId,
                item_ids = itemIds,
                depleted = depleted,
                wanted = wanted,
                location_id = locationId,
            ),
        )
    }

    suspend fun bulkMoveLocation(collectionId: String, itemIds: List<String>, locationId: String?) {
        if (itemIds.isEmpty()) return
        api.bulkPatchItems(
            ItemBulkPatchRequest(
                collection_id = collectionId,
                item_ids = itemIds,
                location_id = locationId,
            ),
        )
    }

    suspend fun bulkArchive(collectionId: String, itemIds: List<String>) {
        if (itemIds.isEmpty()) return
        api.bulkArchiveItems(
            ItemBulkArchiveRequest(collection_id = collectionId, item_ids = itemIds),
        )
    }

    suspend fun bulkRestore(collectionId: String, itemIds: List<String>) {
        if (itemIds.isEmpty()) return
        api.bulkRestoreItems(
            ItemBulkRestoreRequest(collection_id = collectionId, item_ids = itemIds),
        )
    }

    suspend fun bulkDelete(collectionId: String, itemIds: List<String>) {
        if (itemIds.isEmpty()) return
        api.bulkDeleteItems(
            ItemBulkDeleteRequest(collection_id = collectionId, item_ids = itemIds),
        )
    }

    suspend fun bulkTag(collectionId: String, itemIds: List<String>, tagId: String, mode: String) {
        if (itemIds.isEmpty()) return
        api.bulkTagItems(
            ItemBulkTagRequest(
                collection_id = collectionId,
                item_ids = itemIds,
                tag_ids = listOf(tagId),
                mode = mode,
            ),
        )
    }

    suspend fun bulkLend(collectionId: String, itemIds: List<String>, contactId: String) {
        if (itemIds.isEmpty()) return
        api.bulkLendItems(
            ItemBulkLendRequest(
                collection_id = collectionId,
                item_ids = itemIds,
                contact_id = contactId,
            ),
        )
    }
}

@Singleton
class PhotoRepository @Inject constructor(
    private val api: TangibleApi,
    private val saved: SavedReplies,
    private val copy: SavedCopy,
    private val items: ItemDao,
) {
    /** The list is saved once the item was opened. Before that, only its main photo is known. */
    fun observe(itemId: String): Flow<List<PhotoDto>> =
        combine(saved.observe(key(itemId), PhotoDto::class.java), items.observe(itemId)) { photos, item ->
            photos.withMain(itemId, item?.primaryPhotoId)
        }.distinctUntilChanged()

    suspend fun refresh(itemId: String) =
        copy.refresh({ api.listPhotos(itemId) }) { photos ->
            saved.save(key(itemId), PhotoDto::class.java, photos)
            // The saved item can be older, and its photo may be gone.
            items.setMainPhoto(itemId, photos.find { it.is_primary }?.id)
        }

    suspend fun delete(itemId: String, photoId: String) = copy.change({ api.deletePhoto(photoId) }) {
        // First, or observe() adds the photo to the list again.
        items.forgetPhoto(photoId)
        saved.update(key(itemId), PhotoDto::class.java) { photos -> photos.filter { it.id != photoId } }
    }

    suspend fun upload(itemId: String, bytes: ByteArray, mimeType: String): List<PhotoDto> {
        val body = bytes.toRequestBody(mimeType.toMediaType())
        val part = MultipartBody.Part.createFormData("files", "photo.jpg", body)
        return copy.change({ api.uploadPhotos(itemId, part) })
    }

    private fun key(itemId: String) = "photos:$itemId"
}

/** Adds the item's main photo if the list does not have it. */
internal fun List<PhotoDto>.withMain(itemId: String, mainId: String?): List<PhotoDto> =
    if (mainId == null || any { it.id == mainId }) this
    else listOf(
        PhotoDto(
            id = mainId, item_id = itemId, sha256 = "", mime_type = "image/jpeg", byte_size = 0,
            sort_order = 0, is_primary = true, created_at = "",
        ),
    ) + this

@Singleton
class LocationRepository @Inject constructor(
    private val api: TangibleApi,
    private val dao: LocationDao,
    private val copy: SavedCopy,
) {
    fun observeTree(collectionId: String): Flow<List<LocationDto>> =
        dao.observeForCollection(collectionId).map { rows -> rows.toTreeDtos() }.distinctUntilChanged()

    suspend fun refresh(collectionId: String) =
        copy.refresh({ api.listLocations(collectionId) }) { dao.replaceIn(collectionId, it.flattenToEntities()) }

    suspend fun create(
        collectionId: String,
        name: String,
        kind: String = "container",
        parentId: String? = null,
        notes: String? = null,
    ): LocationDto {
        val new = LocationCreate(
            collection_id = collectionId,
            name = name,
            kind = kind,
            parent_id = parentId,
            notes = notes,
        )
        val created = copy.change({ api.createLocation(new) })
        refresh(collectionId)
        return created
    }

    suspend fun update(
        id: String,
        collectionId: String,
        name: String? = null,
        kind: String? = null,
        parentId: String? = null,
        notes: String? = null,
    ): LocationDto {
        val patch = LocationPatch(name = name, kind = kind, parent_id = parentId, notes = notes)
        val updated = copy.change({ api.patchLocation(id, patch) })
        refresh(collectionId)
        return updated
    }

    suspend fun delete(id: String, collectionId: String) {
        copy.change({ api.deleteLocation(id) })
        refresh(collectionId)
    }
}

@Singleton
class BundleRepository @Inject constructor(
    private val api: TangibleApi,
    private val saved: SavedReplies,
    private val copy: SavedCopy,
) {
    suspend fun listForCollection(collectionId: String): List<ManualBundleDto> =
        api.listBundles(collectionId)

    fun observeForItem(itemId: String): Flow<List<ManualBundleDto>> =
        saved.observe(key(itemId), ManualBundleDto::class.java)

    suspend fun refreshForItem(itemId: String) =
        copy.refresh({ api.listItemBundles(itemId) }) { saved.save(key(itemId), ManualBundleDto::class.java, it) }

    private fun key(itemId: String) = "bundles:$itemId"

    suspend fun get(bundleId: String): ManualBundleDto =
        api.getBundle(bundleId)
}

@Singleton
class ShoppingRepository @Inject constructor(
    private val api: TangibleApi,
    private val dao: ShoppingFeedItemDao,
    private val saved: SavedReplies,
    private val mutations: MutationQueue,
    private val moshi: Moshi,
    private val copy: SavedCopy,
    private val items: ItemRepository,
) {
    /** Entries by list type. Changes that wait to be sent are shown as made. */
    fun observeFeeds(): Flow<Map<String, List<ShoppingFeedEntryDto>>> =
        combine(dao.observeAll(), mutations.waiting) { rows, waiting ->
            rows.map { it.toDto() }.withWaiting(waiting).groupBy { it.list_type }
        }.distinctUntilChanged()

    /** The entries people added to a list, which the server's item search finds too. */
    suspend fun searchSaved(q: String): List<ItemDto> = searchEntries(observeFeeds().first().values.flatten(), q)

    suspend fun refreshFeed(listType: String) = copy.refresh({ api.getShoppingFeed(listType) }) { entries ->
        dao.replaceIn(listType, entries.mapIndexed { index, entry -> entry.toEntity(listType, index) })
    }

    /** Null until the lists were loaded once. */
    fun observeListTypes(): Flow<List<UserListTypeDto>?> = saved.observeOrNull("list_types", UserListTypeDto::class.java)

    suspend fun refreshListTypes(): List<UserListTypeDto> =
        copy.refresh(api::listUserListTypes) { saved.save("list_types", UserListTypeDto::class.java, it) }

    suspend fun deleteListType(id: String) = copy.change({ api.deleteUserListType(id) }) {
        saved.update("list_types", UserListTypeDto::class.java) { types -> types.filter { it.id != id } }
    }

    /** Every list, with the names of the lists and the stores. */
    suspend fun refresh() {
        val types = refreshListTypes()
        refreshEach(
            types.map { type -> suspend { refreshFeed(type.slug) } } + suspend { refreshStores() },
        )
    }

    /** Adds an entry, or queues it. */
    suspend fun addItem(
        collectionId: String,
        name: String,
        quantity: Int = 1,
        brand: String? = null,
        notes: String? = null,
        categorySlug: String? = null,
        listType: String,
    ) {
        val new = ShoppingItemCreateRequest(
            id = newId(),
            collection_id = collectionId,
            name = name,
            quantity = quantity,
            brand = brand,
            notes = notes,
            category_slug = categorySlug,
            list_type = listType,
        )
        val payload = PendingPayload(entry_id = new.id, name = name, notes = notes, new_entry = new)
        val added = mutations.sendOrQueue(ADD_SHOPPING_ENTRY, payload) {
            copy.change({ api.createShoppingItem(new) }) { dao.addNew(it) }
        }
        if (added != null) refreshAfterChange { refreshFeed(listType) }
    }

    /** Sends only [fields], where null empties a field. */
    suspend fun updateFields(id: String, listType: String, fields: Map<String, Any?>) {
        copy.change({ api.patchShoppingItem(id, moshi.fieldsBody(fields)) })
        refreshAfterChange { refreshFeed(listType) }
    }

    /** Deletes an entry somebody added, or queues that. */
    suspend fun deleteItem(id: String, name: String) {
        mutations.sendOrQueue(DELETE_SHOPPING_ENTRY, PendingPayload(entry_id = id, name = name)) {
            copy.change({ api.deleteShoppingItem(id) }) { dao.delete(id) }
        }
    }

    /**
     * Marks an item as out of stock, which puts it on every list. An entry of its
     * own would be there a second time.
     */
    suspend fun moveItemToList(itemId: String) {
        items.update(itemId, depleted = true)
        refreshAfterChange { refresh() }
    }

    /**
     * Takes an out-of-stock item off the lists without restocking it, or queues
     * that. It is on them until it is marked as in stock.
     */
    suspend fun markInStock(itemId: String, name: String) {
        mutations.sendOrQueue(MARK_IN_STOCK, PendingPayload(item_id = itemId, name = name)) {
            items.update(itemId, depleted = false)
            copy.change({}) { dao.delete(depletedEntryId(itemId)) }
        }
    }

    /**
     * Mark a shopping-list entry purchased. Sends the Idempotency-Key so
     * the server deduplicates replays. If offline, queues the mutation for
     * later replay by MutationDrainerWorker and returns without throwing.
     * [name] is only for telling the user if the server refuses it then.
     */
    suspend fun purchaseItem(id: String, name: String) {
        val purchase = PurchaseRequest(purchased_at = java.time.OffsetDateTime.now().toString())
        mutations.sendOrQueue("PURCHASE_SHOPPING_ITEM", PendingPayload(entry_id = id, name = name)) { key ->
            copy.change({ api.purchaseShoppingItem(id, purchase, idempotencyKey = key) }) { dao.delete(id) }
        }
    }

    /**
     * Restock an existing depleted Item from a shopping feed entry. Feed
     * entries representing depleted Items have IDs prefixed with "item:" and
     * have no backing ShoppingItem row, so they can't be POST'd to /purchase.
     * Instead, call the inventory restock endpoint to add a lot and clear
     * the depleted flag on the underlying Item.
     *
     * Idempotency-Key prevents duplicate lots on replay. If offline, queues
     * the mutation for later replay by MutationDrainerWorker.
     */
    suspend fun restockDepletedItem(itemId: String, name: String, quantity: Int) {
        val restock = RestockRequest(
            quantity = quantity,
            purchased_at = java.time.OffsetDateTime.now().toString(),
            mark_in_stock = true,
        )
        val payload = PendingPayload(item_id = itemId, name = name, quantity = quantity)
        mutations.sendOrQueue("RESTOCK_DEPLETED_ITEM", payload) { key ->
            copy.change({ api.restockItem(itemId, restock, idempotencyKey = key) }) {
                dao.delete(depletedEntryId(itemId))
            }
        }
    }

    // Stores
    fun observeStores(): Flow<List<ShoppingStoreDto>> = saved.observe("stores", ShoppingStoreDto::class.java)

    suspend fun refreshStores() =
        copy.refresh(api::listShoppingStores) { saved.save("stores", ShoppingStoreDto::class.java, it) }

    private suspend fun updateSavedStores(change: (List<ShoppingStoreDto>) -> List<ShoppingStoreDto>) =
        saved.update("stores", ShoppingStoreDto::class.java, change)

    suspend fun createStore(name: String): ShoppingStoreDto =
        copy.change({ api.createShoppingStore(ShoppingStoreCreate(name)) }) { new -> updateSavedStores { stores -> stores.filter { it.id != new.id } + new } }

    suspend fun updateStore(id: String, name: String): ShoppingStoreDto =
        copy.change({ api.updateShoppingStore(id, ShoppingStorePatch(name)) })

    suspend fun deleteStore(id: String) = copy.change({ api.deleteShoppingStore(id) }) {
        updateSavedStores { stores -> stores.filter { it.id != id } }
    }

    // Aisles
    suspend fun listAisles(storeId: String): List<ShoppingAisleDto> =
        api.listShoppingAisles(storeId)

    suspend fun createAisle(
        storeId: String,
        name: String,
        position: Int = 0,
        categorySlugs: List<String> = emptyList(),
    ): ShoppingAisleDto {
        val new = ShoppingAisleCreate(name = name, position = position, category_slugs = categorySlugs)
        return copy.change({ api.createShoppingAisle(storeId, new) })
    }

    suspend fun updateAisle(
        storeId: String,
        aisleId: String,
        name: String? = null,
        position: Int? = null,
        categorySlugs: List<String>? = null,
    ): ShoppingAisleDto {
        val patch = ShoppingAislePatch(name = name, position = position, category_slugs = categorySlugs)
        return copy.change({ api.updateShoppingAisle(storeId, aisleId, patch) })
    }

    suspend fun deleteAisle(storeId: String, aisleId: String) =
        copy.change({ api.deleteShoppingAisle(storeId, aisleId) }) {
            updateSavedStores { stores ->
                stores.map { store ->
                    if (store.id != storeId) store
                    else store.copy(aisles = store.aisles.filter { it.id != aisleId })
                }
            }
        }

    suspend fun reorderAisles(storeId: String, aisleIds: List<String>) =
        copy.change({ api.reorderShoppingAisles(storeId, aisleIds) })
}

/**
 * The list an item of the collection is copied to: the one made together with it,
 * or else Groceries, or else the first. Null if the account has no lists.
 */
internal fun List<UserListTypeDto>.listFor(collectionId: String): UserListTypeDto? =
    find { it.linked_collection_id == collectionId } ?: find { it.slug == "groceries" } ?: firstOrNull()

/** Puts an entry the server added on its saved list. Call it inside [SavedCopy.change]. */
internal suspend fun ShoppingFeedItemDao.addNew(entry: ShoppingItemReadDto) {
    // Purchased already, if the server got it before and only its answer was lost.
    if (entry.purchased_at != null) delete(entry.id)
    else add(entry.toFeedEntry().toEntity(entry.list_type, position = 0))
}

/** The entries as they will be once the server has got the changes that are waiting. */
internal fun List<ShoppingFeedEntryDto>.withWaiting(waiting: List<WaitingChange>): List<ShoppingFeedEntryDto> {
    val saved = mapTo(mutableSetOf()) { it.id }
    val gone = waiting.goneEntryIds()
    // The newest first, as the server has them.
    val added = waiting.asReversed().filter { it.type == ADD_SHOPPING_ENTRY }.mapNotNull { change ->
        change.payload.new_entry?.takeIf { it.id !in saved }?.let { new ->
            ShoppingFeedEntryDto(
                id = new.id,
                source = ShoppingSourceDto(kind = "ad_hoc"),
                collection_id = new.collection_id,
                name = new.name,
                quantity = new.quantity,
                unit = new.unit,
                brand = new.brand,
                notes = new.notes,
                category_slug = new.category_slug,
                list_type = new.list_type,
                created_at = change.madeAt.toString(),
            )
        }
    }
    return (added + this).filter { it.id !in gone }
}

private const val PAGE_SIZE = 500 // the most the server gives at once

/** The change itself worked, so a failure to read the result back is not reported. */
internal suspend fun refreshAfterChange(refresh: suspend () -> Unit) {
    try {
        refresh()
    } catch (_: IOException) {
    } catch (_: HttpException) {
    }
}
