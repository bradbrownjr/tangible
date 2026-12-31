package io.github.bradbrownjr.tangible.data.sync

import android.content.Context
import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.bradbrownjr.tangible.data.auth.Account
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.local.PendingMutationDao
import io.github.bradbrownjr.tangible.data.local.PendingMutationEntity
import io.github.bradbrownjr.tangible.data.remote.ShoppingItemCreateRequest
import io.github.bradbrownjr.tangible.data.remote.isUnreachable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Arguments of a queued change. Each mutation type uses only the fields it needs. */
@JsonClass(generateAdapter = true)
data class PendingPayload(
    val entry_id: String? = null,
    val item_id: String? = null,
    val quantity: Int? = null,
    val collection_id: String? = null,
    val chore_id: String? = null,
    val task_id: String? = null,
    /** Name of the chore, the task or the shopping entry, to show if the server refuses it. */
    val name: String? = null,
    val notes: String? = null,
    val interval_days: Int? = null,
    val next_due_at: String? = null,
    /** The new entry of an [ADD_SHOPPING_ENTRY]. Its id is in [entry_id] too. */
    val new_entry: ShoppingItemCreateRequest? = null,
    /** Who made the change, so it is never sent from somebody else's account. */
    val account: String? = null,
    /** Two servers can have an account of the same name, but never with the same id. */
    val account_id: String? = null,
) {
    /** Changes saved by old versions have no account, or no id. Without an account they belong to anyone. */
    fun belongsTo(who: Account?): Boolean = when {
        account_id != null && who?.userId != null -> account_id == who.userId
        else -> account == null || account.equals(who?.username, ignoreCase = true)
    }
}

/** Puts an entry on a shopping list. The other changes with an entry take it off. */
const val ADD_SHOPPING_ENTRY = "ADD_SHOPPING_ENTRY"
const val DELETE_SHOPPING_ENTRY = "DELETE_SHOPPING_ENTRY"

/** Takes the entry for an out-of-stock item off the lists. */
const val MARK_IN_STOCK = "MARK_IN_STOCK"

/** The id the shopping list gives the entry for an out-of-stock item. */
fun depletedEntryId(itemId: String) = "item:$itemId"

/** The shopping list entry the change is about, if any. */
internal fun PendingPayload.shoppingEntryId(): String? = entry_id ?: item_id?.let(::depletedEntryId)

/**
 * What the change is about, if it has to be sent in the order it was made. The
 * server refuses a completion of a chore that is older than the last one it has, and
 * cannot check off or delete an entry before it was added.
 */
internal fun PendingPayload.sentInOrder(): String? = chore_id ?: shoppingEntryId()

/** The saved arguments, or null when they cannot be read. */
internal fun PendingMutationEntity.payload(moshi: Moshi): PendingPayload? = try {
    moshi.adapter(PendingPayload::class.java).fromJson(payloadJson)
} catch (e: IOException) {
    null
} catch (e: JsonDataException) {
    null
}

/** Stored in place of an HTTP status for a change the app itself could not read. */
const val REFUSED_UNREADABLE = 0

/** A queued change that was not saved, for telling the user. */
data class RefusedChange(
    val id: String,
    val type: String,
    val payload: PendingPayload,
    /** HTTP status, or [REFUSED_UNREADABLE]. */
    val status: Int,
    val detail: String?,
)

/** A queued change the server does not have yet. Screens already show it as made. */
data class WaitingChange(val type: String, val payload: PendingPayload, val madeAt: Instant)

/** Saves changes the server could not be reached for, and starts sending them. */
@Singleton
class MutationQueue @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: PendingMutationDao,
    private val session: SessionStore,
    private val moshi: Moshi,
) {
    private val adapter = moshi.adapter(PendingPayload::class.java)

    /** Refused changes made by the signed-in account, until [dismiss] is called for them. */
    val refused: Flow<List<RefusedChange>> =
        combine(dao.observeRefused(), session.account) { rows, account ->
            refusedChanges(rows, account, moshi)
        }

    /** Changes made by the signed-in account that are still to be sent, oldest first. */
    val waiting: Flow<List<WaitingChange>> =
        combine(dao.observeWaiting(), session.account) { rows, account ->
            waitingChanges(rows, account, moshi)
        }

    suspend fun dismiss(changes: List<RefusedChange>) = changes.forEach { dao.delete(it.id) }

    /**
     * Sends a change, or queues it if the server can't be reached. Returns the
     * reply, or null if it was queued. [send] must pass on the Idempotency-Key it
     * gets, unless the change can be made twice without harm: the server may have
     * got it even though no answer came back.
     * For the same reason a change is queued when the caller is cancelled, such as
     * when the user leaves the screen while it is being sent, and when an earlier
     * change in the queue must arrive first, see [sentInOrder].
     */
    suspend fun <T : Any> sendOrQueue(type: String, payload: PendingPayload, send: suspend (String) -> T): T? {
        // Before sending: somebody else may be signed in by the time it fails.
        val subject = payload.sentInOrder()
        val (account, hasToWait) = withContext(NonCancellable) {
            session.account.first() to
                (subject != null && waiting.first().any { it.payload.sentInOrder() == subject })
        }
        val id = UUID.randomUUID().toString()
        val madeAt = System.currentTimeMillis()
        // Once this starts it must finish: nothing else has the change.
        suspend fun queue() = withContext(NonCancellable) {
            val owned = payload.copy(account = account?.username, account_id = account?.userId)
            dao.insert(PendingMutationEntity(id, type, adapter.toJson(owned), createdAt = madeAt))
            // The phone can be online while the server is down, so do not wait for
            // the next connectivity change.
            MutationDrainerWorker.enqueue(context)
        }
        if (hasToWait) {
            queue()
            return null
        }
        return try {
            send(id)
        } catch (e: CancellationException) {
            queue()
            throw e
        } catch (t: Throwable) {
            if (!t.isUnreachable()) throw t
            queue()
            null
        }
    }
}

internal fun refusedChanges(
    rows: List<PendingMutationEntity>,
    account: Account?,
    moshi: Moshi,
): List<RefusedChange> {
    if (account == null) return emptyList()
    return rows.mapNotNull { row ->
        val payload = row.payload(moshi) ?: PendingPayload()
        if (!payload.belongsTo(account)) return@mapNotNull null
        RefusedChange(row.id, row.type, payload, row.refusedStatus ?: REFUSED_UNREADABLE, row.refusedDetail)
    }
}

internal fun waitingChanges(rows: List<PendingMutationEntity>, account: Account?, moshi: Moshi): List<WaitingChange> =
    rows.mapNotNull { row ->
        row.payload(moshi)?.takeIf { it.belongsTo(account) }
            ?.let { WaitingChange(row.type, it, Instant.ofEpochMilli(row.createdAt)) }
    }

/** Shopping entries that were purchased, restocked or deleted. The lists must not show them. */
internal fun List<WaitingChange>.goneEntryIds(): Set<String> =
    filter { it.type != ADD_SHOPPING_ENTRY }.mapNotNullTo(mutableSetOf()) { it.payload.shoppingEntryId() }
