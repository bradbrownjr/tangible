package io.github.bradbrownjr.tangible.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Local cache backing the offline-first repository layer.
 *
 * Screens show what is in here by observing Flows. Each `refresh()` replaces rows
 * with the server's current ones, so the screens update by themselves. Most
 * changes go straight to the server; the few that can wait are kept in
 * [PendingMutationEntity].
 */

@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String?,
    val icon: String?,
    @ColumnInfo(name = "is_public") val isPublic: Boolean,
    @ColumnInfo(name = "owner_id") val ownerId: String,
    @ColumnInfo(name = "default_category_slug") val defaultCategorySlug: String?,
    @ColumnInfo(name = "linked_list_type_slug") val linkedListTypeSlug: String?,
    @ColumnInfo(name = "my_role") val myRole: String?,
    @ColumnInfo(name = "cached_at") val cachedAt: Long,
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "parent_id") val parentId: String?,
    val slug: String,
    val name: String,
    val description: String?,
    val position: Int,
    @ColumnInfo(name = "cached_at") val cachedAt: Long,
)

@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "collection_id", index = true) val collectionId: String,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "category_slug") val categorySlug: String?,
    @ColumnInfo(name = "primary_photo_id") val primaryPhotoId: String?,
    val title: String,
    val subtitle: String?,
    val notes: String?,
    val condition: String?,
    val quantity: Int,
    @ColumnInfo(name = "purchase_price") val purchasePrice: Double?,
    @ColumnInfo(name = "current_value") val currentValue: Double?,
    @ColumnInfo(name = "rollup_current_value") val rollupCurrentValue: Double?,
    val currency: String?,
    @ColumnInfo(name = "location_id") val locationId: String?,
    /** JSON-encoded List<String> root-first path; null when unassigned. */
    @ColumnInfo(name = "location_path_json") val locationPathJson: String?,
    /** JSON blob (Map<String, Any?>) — kept as text to avoid a converter explosion. */
    val identifiersJson: String,
    val attrsJson: String,
    val depleted: Boolean,
    val wanted: Boolean,
    @ColumnInfo(name = "archived_at") val archivedAt: String?,
    @ColumnInfo(name = "purchased_at") val purchasedAt: String?,
    @ColumnInfo(name = "use_by_date") val useByDate: String?,
    @ColumnInfo(name = "date_frozen") val dateFrozen: String?,
    @ColumnInfo(name = "date_opened") val dateOpened: String?,
    @ColumnInfo(name = "cached_at") val cachedAt: Long,
)

@Entity(tableName = "locations")
data class LocationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "collection_id", index = true) val collectionId: String,
    @ColumnInfo(name = "parent_id") val parentId: String?,
    val name: String,
    val kind: String,
    val notes: String?,
    @ColumnInfo(name = "qr_slug") val qrSlug: String?,
    @ColumnInfo(name = "item_count") val itemCount: Int,
    @ColumnInfo(name = "cached_at") val cachedAt: Long,
)

@Dao
interface CollectionDao {
    @Query("SELECT * FROM collections ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<CollectionEntity>>

    @Upsert
    suspend fun upsertAll(rows: List<CollectionEntity>)

    /** Also forgets what was saved for collections that are gone or no longer shared. */
    @Transaction
    suspend fun replaceAll(rows: List<CollectionEntity>) {
        clear()
        upsertAll(rows)
        deleteOrphanedItems()
        deleteOrphanedLocations()
        deleteOrphanedChores()
    }

    @Transaction
    suspend fun delete(id: String) {
        deleteRow(id)
        deleteOrphanedItems()
        deleteOrphanedLocations()
        deleteOrphanedChores()
    }

    @Query("DELETE FROM collections WHERE id = :id")
    suspend fun deleteRow(id: String)

    @Query("DELETE FROM items WHERE collection_id NOT IN (SELECT id FROM collections)")
    suspend fun deleteOrphanedItems()

    @Query("DELETE FROM locations WHERE collection_id NOT IN (SELECT id FROM collections)")
    suspend fun deleteOrphanedLocations()

    /** Those are saved under "chores:" and the collection's id, see ChoreRepository. */
    @Query("DELETE FROM saved_replies WHERE `key` LIKE 'chores:%' AND substr(`key`, 8) NOT IN (SELECT id FROM collections)")
    suspend fun deleteOrphanedChores()

    @Query("DELETE FROM collections")
    suspend fun clear()
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY position ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Upsert
    suspend fun upsertAll(rows: List<CategoryEntity>)

    @Transaction
    suspend fun replaceAll(rows: List<CategoryEntity>) {
        clear()
        upsertAll(rows)
    }

    @Query("DELETE FROM categories")
    suspend fun clear()
}

@Dao
interface ItemDao {
    @Query("SELECT * FROM items WHERE archived_at IS NULL ORDER BY title COLLATE NOCASE ASC, id")
    fun observeActive(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE id = :id")
    fun observe(id: String): Flow<ItemEntity?>

    @Query("SELECT * FROM items ORDER BY title COLLATE NOCASE ASC, id")
    suspend fun getAll(): List<ItemEntity>

    @Upsert
    suspend fun upsertAll(rows: List<ItemEntity>)

    @Transaction
    suspend fun replaceIn(collectionId: String, rows: List<ItemEntity>) {
        deleteIn(collectionId)
        upsertAll(rows)
    }

    /** Not the archived ones: the server leaves those out of a collection's list. */
    @Query("DELETE FROM items WHERE collection_id = :collectionId AND archived_at IS NULL")
    suspend fun deleteIn(collectionId: String)

    /** The main photo of every item, the newest first, and those of archived items last. */
    @Query("SELECT primary_photo_id FROM items WHERE primary_photo_id IS NOT NULL ORDER BY archived_at IS NOT NULL, primary_photo_id DESC")
    suspend fun mainPhotoIds(): List<String>

    /** For a photo that was deleted. The next refresh brings the item's new main photo. */
    @Query("UPDATE items SET primary_photo_id = NULL WHERE primary_photo_id = :photoId")
    suspend fun forgetPhoto(photoId: String)

    @Query("UPDATE items SET primary_photo_id = :photoId WHERE id = :id")
    suspend fun setMainPhoto(id: String, photoId: String?)

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM items")
    suspend fun clear()
}

@Dao
interface LocationDao {
    @Query("SELECT * FROM locations WHERE collection_id = :collectionId ORDER BY name COLLATE NOCASE ASC")
    fun observeForCollection(collectionId: String): Flow<List<LocationEntity>>

    @Upsert
    suspend fun upsertAll(rows: List<LocationEntity>)

    @Transaction
    suspend fun replaceIn(collectionId: String, rows: List<LocationEntity>) {
        deleteIn(collectionId)
        upsertAll(rows)
    }

    @Query("DELETE FROM locations WHERE collection_id = :collectionId")
    suspend fun deleteIn(collectionId: String)

    @Query("DELETE FROM locations")
    suspend fun clear()
}

class Converters {
    @TypeConverter fun fromBoolean(v: Boolean): Int = if (v) 1 else 0
    @TypeConverter fun toBoolean(v: Int): Boolean = v != 0
}

/** An out-of-stock item is on every list, so the id alone is not unique. */
@Entity(tableName = "shopping_feed_cache", primaryKeys = ["list_type", "id"])
data class ShoppingFeedItemEntity(
    val id: String,
    @ColumnInfo(name = "list_type") val listType: String,
    /** Place in the server's order. */
    val position: Int,
    val name: String,
    val subtitle: String?,
    val quantity: Int,
    val unit: String?,
    val brand: String?,
    val notes: String?,
    @ColumnInfo(name = "category_slug") val categorySlug: String?,
    @ColumnInfo(name = "collection_id") val collectionId: String?,
    @ColumnInfo(name = "source_kind") val sourceKind: String,
    @ColumnInfo(name = "source_item_id") val sourceItemId: String?,
    @ColumnInfo(name = "linked_item_id") val linkedItemId: String?,
    @ColumnInfo(name = "purchased_at") val purchasedAt: String?,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "cached_at") val cachedAt: Long,
)

@Dao
interface ShoppingFeedItemDao {
    @Query("SELECT * FROM shopping_feed_cache ORDER BY list_type, position")
    fun observeAll(): Flow<List<ShoppingFeedItemEntity>>

    @Upsert
    suspend fun upsertAll(rows: List<ShoppingFeedItemEntity>)

    @Transaction
    suspend fun replaceIn(listType: String, rows: List<ShoppingFeedItemEntity>) {
        deleteIn(listType)
        upsertAll(rows)
    }

    @Query("DELETE FROM shopping_feed_cache WHERE list_type = :listType")
    suspend fun deleteIn(listType: String)

    /** Puts a new entry first, as the server does. */
    @Transaction
    suspend fun add(entry: ShoppingFeedItemEntity) = upsertAll(listOf(entry.copy(position = topOf(entry.listType) - 1)))

    @Query("SELECT COALESCE(MIN(position), 0) FROM shopping_feed_cache WHERE list_type = :listType")
    suspend fun topOf(listType: String): Int

    /** Takes the entry off every list it is on. */
    @Query("DELETE FROM shopping_feed_cache WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM shopping_feed_cache")
    suspend fun clear()
}

/** A whole server reply, for short lists that are only ever read together. */
@Entity(tableName = "saved_replies")
data class SavedReplyEntity(
    @PrimaryKey val key: String,
    val json: String,
)

@Dao
interface SavedReplyDao {
    @Query("SELECT json FROM saved_replies WHERE `key` = :key")
    fun observe(key: String): Flow<String?>

    @Upsert
    suspend fun upsert(row: SavedReplyEntity)

    @Query("DELETE FROM saved_replies")
    suspend fun clear()
}

/**
 * Queue of mutations that could not be sent to the server (offline).
 * The MutationDrainerWorker drains this table whenever network is available.
 * A change the server refused stays here, no longer sent, until the user has
 * seen it.
 */
@Entity(tableName = "pending_mutations")
data class PendingMutationEntity(
    /** UUID — also used as the Idempotency-Key header sent to the server. */
    @PrimaryKey val id: String,
    /** One of: PURCHASE_SHOPPING_ITEM, RESTOCK_DEPLETED_ITEM, CREATE_CHORE,
     *  COMPLETE_CHORE, COMPLETE_TASK. */
    val type: String,
    /** JSON-encoded mutation arguments. */
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    /** HTTP status of the refusal. Null while the change is waiting to be sent. */
    @ColumnInfo(name = "refused_status") val refusedStatus: Int? = null,
    /** The server's own words for the refusal, if it gave any. */
    @ColumnInfo(name = "refused_detail") val refusedDetail: String? = null,
)

@Dao
interface PendingMutationDao {
    @Query("SELECT * FROM pending_mutations WHERE refused_status IS NULL ORDER BY created_at ASC")
    suspend fun getWaiting(): List<PendingMutationEntity>

    @Query("SELECT * FROM pending_mutations WHERE refused_status IS NULL ORDER BY created_at ASC")
    fun observeWaiting(): Flow<List<PendingMutationEntity>>

    @Query("SELECT * FROM pending_mutations WHERE refused_status IS NOT NULL ORDER BY created_at ASC")
    fun observeRefused(): Flow<List<PendingMutationEntity>>

    @Query("UPDATE pending_mutations SET refused_status = :status, refused_detail = :detail WHERE id = :id")
    suspend fun markRefused(id: String, status: Int, detail: String?)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(mutation: PendingMutationEntity)

    @Query("DELETE FROM pending_mutations WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM pending_mutations")
    suspend fun clear()
}

@Database(
    entities = [
        CollectionEntity::class,
        CategoryEntity::class,
        ItemEntity::class,
        LocationEntity::class,
        ShoppingFeedItemEntity::class,
        SavedReplyEntity::class,
        PendingMutationEntity::class,
    ],
    version = 11,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class TangibleDatabase : RoomDatabase() {
    abstract fun collections(): CollectionDao
    abstract fun categories(): CategoryDao
    abstract fun items(): ItemDao
    abstract fun locations(): LocationDao
    abstract fun shoppingFeedItems(): ShoppingFeedItemDao
    abstract fun savedReplies(): SavedReplyDao
    abstract fun pendingMutations(): PendingMutationDao

    /** Forgets everything copied from the server. Changes waiting to be sent stay. */
    suspend fun clearServerData() = withTransaction {
        collections().clear()
        categories().clear()
        items().clear()
        locations().clear()
        shoppingFeedItems().clear()
        savedReplies().clear()
    }
}

/** Adds the refusal columns. Keeps the rows: they may be the only copy of a change. */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE pending_mutations ADD COLUMN refused_status INTEGER")
        db.execSQL("ALTER TABLE pending_mutations ADD COLUMN refused_detail TEXT")
    }
}

/**
 * Adds columns to the copies of server data. The copies start again empty and
 * fill up on the next refresh: older versions kept them when another account
 * signed in, and saved only the first 100 items of a collection. Changes waiting
 * to be sent are kept.
 */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        listOf("collections", "items", "shopping_feed_cache").forEach { db.execSQL("DROP TABLE `$it`") }
        listOf("categories", "locations").forEach { db.execSQL("DELETE FROM `$it`") }
        db.execSQL(
            """CREATE TABLE `collections` (
                `id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT, `icon` TEXT,
                `is_public` INTEGER NOT NULL, `owner_id` TEXT NOT NULL, `default_category_slug` TEXT,
                `linked_list_type_slug` TEXT, `my_role` TEXT, `cached_at` INTEGER NOT NULL, PRIMARY KEY(`id`)
            )""",
        )
        db.execSQL(
            """CREATE TABLE `items` (
                `id` TEXT NOT NULL, `collection_id` TEXT NOT NULL, `category_id` TEXT, `category_slug` TEXT,
                `primary_photo_id` TEXT, `title` TEXT NOT NULL, `subtitle` TEXT, `notes` TEXT, `condition` TEXT,
                `quantity` INTEGER NOT NULL, `purchase_price` REAL, `current_value` REAL,
                `rollup_current_value` REAL, `currency` TEXT, `location_id` TEXT, `location_path_json` TEXT,
                `identifiersJson` TEXT NOT NULL, `attrsJson` TEXT NOT NULL, `depleted` INTEGER NOT NULL,
                `wanted` INTEGER NOT NULL, `archived_at` TEXT, `purchased_at` TEXT, `use_by_date` TEXT,
                `date_frozen` TEXT, `date_opened` TEXT, `cached_at` INTEGER NOT NULL, PRIMARY KEY(`id`)
            )""",
        )
        db.execSQL(
            """CREATE TABLE `shopping_feed_cache` (
                `id` TEXT NOT NULL, `list_type` TEXT NOT NULL, `position` INTEGER NOT NULL,
                `name` TEXT NOT NULL, `subtitle` TEXT, `quantity` INTEGER NOT NULL, `unit` TEXT, `brand` TEXT,
                `notes` TEXT, `category_slug` TEXT, `collection_id` TEXT, `source_kind` TEXT NOT NULL,
                `source_item_id` TEXT, `linked_item_id` TEXT, `purchased_at` TEXT, `created_at` TEXT NOT NULL,
                `cached_at` INTEGER NOT NULL, PRIMARY KEY(`list_type`, `id`)
            )""",
        )
        db.execSQL(
            """CREATE TABLE `saved_replies` (
                `key` TEXT NOT NULL, `json` TEXT NOT NULL, PRIMARY KEY(`key`)
            )""",
        )
        db.execSQL("CREATE INDEX `index_items_collection_id` ON `items` (`collection_id`)")
    }
}
