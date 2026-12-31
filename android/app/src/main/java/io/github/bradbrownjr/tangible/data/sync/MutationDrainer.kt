package io.github.bradbrownjr.tangible.data.sync

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import io.github.bradbrownjr.tangible.data.auth.Account
import io.github.bradbrownjr.tangible.data.local.PendingMutationDao
import io.github.bradbrownjr.tangible.data.local.PendingMutationEntity
import io.github.bradbrownjr.tangible.data.local.SavedReplies
import io.github.bradbrownjr.tangible.data.local.ShoppingFeedItemDao
import io.github.bradbrownjr.tangible.data.remote.ChoreCompletePayloadDto
import io.github.bradbrownjr.tangible.data.remote.ChoreCreateDto
import io.github.bradbrownjr.tangible.data.remote.ItemPatch
import io.github.bradbrownjr.tangible.data.remote.PurchaseRequest
import io.github.bradbrownjr.tangible.data.remote.RestockRequest
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import io.github.bradbrownjr.tangible.data.remote.TaskCompleteDto
import io.github.bradbrownjr.tangible.data.remote.tangibleDetail
import io.github.bradbrownjr.tangible.data.repo.SavedCopy
import io.github.bradbrownjr.tangible.data.repo.addNew
import io.github.bradbrownjr.tangible.data.repo.choreChanged
import io.github.bradbrownjr.tangible.data.repo.choreCreated
import io.github.bradbrownjr.tangible.data.repo.taskClosed
import kotlinx.coroutines.flow.first
import retrofit2.HttpException
import java.io.IOException
import java.time.Instant
import javax.inject.Inject

/**
 * Sends the queued changes to the server.
 *
 * A change is deleted only when the server has it. If Tangible itself refused
 * it, it is marked as refused so the app can tell the user. Anything else (no
 * answer, a server error, an error page from a reverse proxy) keeps it for
 * another try. Every request carries the change's id as its Idempotency-Key, so
 * sending it twice is safe.
 */
class MutationDrainer @Inject constructor(
    private val api: TangibleApi,
    private val dao: PendingMutationDao,
    private val shoppingFeed: ShoppingFeedItemDao,
    private val saved: SavedReplies,
    private val copy: SavedCopy,
    private val moshi: Moshi,
) {
    /** Returns false when something is left that should be tried again later. */
    suspend fun drain(account: Account?): Boolean {
        var allSent = true
        // New entries the server refused, also in an earlier run that was cut short.
        val notAdded = dao.observeRefused().first().filter { it.type == ADD_SHOPPING_ENTRY }
            .associateByTo(mutableMapOf()) { it.payload(moshi)?.sentInOrder() }
        // Chores and entries with a change that has to be tried again. Later ones wait for it.
        val held = mutableSetOf<String>()
        for (mutation in dao.getWaiting()) {
            val payload = mutation.payload(moshi)
            if (payload?.belongsTo(account) == false) {
                // Waits until the person who made the change signs in again.
                continue
            }
            val subject = payload?.sentInOrder()
            if (subject in held) continue
            notAdded[subject]?.takeIf { subject != null }?.let { add ->
                if (mutation.type == DELETE_SHOPPING_ENTRY) {
                    // The user wants neither, so there is nothing to tell.
                    dao.delete(add.id)
                    dao.delete(mutation.id)
                } else {
                    dao.markRefused(mutation.id, add.refusedStatus ?: REFUSED_UNREADABLE, add.refusedDetail)
                }
                continue
            }
            try {
                if (payload == null || !send(mutation, payload)) {
                    // Cannot be read, which no retry would fix.
                    dao.markRefused(mutation.id, REFUSED_UNREADABLE, null)
                    continue
                }
            } catch (e: IOException) {
                // The server cannot be reached, so the rest would fail too.
                return false
            } catch (e: HttpException) {
                // Signed out. Signing in starts the queue again.
                if (e.code() == 401) return true
                val detail = refusalDetail(e)
                if (detail == null) {
                    // Later changes may still go through.
                    allSent = false
                    subject?.let(held::add)
                    continue
                }
                if (!alreadyDone(mutation, e)) {
                    dao.markRefused(mutation.id, e.code(), detail)
                    if (mutation.type == ADD_SHOPPING_ENTRY) {
                        notAdded[subject] = mutation.copy(refusedStatus = e.code(), refusedDetail = detail)
                    }
                    continue
                }
            } catch (e: JsonDataException) {
                // The server accepted the change; only its reply was unexpected.
            }
            // The saved lists first, or it would be back on them for a moment.
            if (mutation.type != ADD_SHOPPING_ENTRY) {
                payload?.shoppingEntryId()?.let { entry -> copy.change({}) { shoppingFeed.delete(entry) } }
            }
            payload?.task_id?.let { task -> copy.change({}) { saved.taskClosed(task) } }
            dao.delete(mutation.id)
        }
        return allSent
    }

    /** Returns false when the saved arguments are incomplete or the type is unknown. */
    private suspend fun send(mutation: PendingMutationEntity, payload: PendingPayload): Boolean {
        val madeAt = Instant.ofEpochMilli(mutation.createdAt).toString()
        when (mutation.type) {
            "PURCHASE_SHOPPING_ITEM" -> {
                val entryId = payload.entry_id ?: return false
                api.purchaseShoppingItem(entryId, PurchaseRequest(purchased_at = madeAt), mutation.id)
            }
            "RESTOCK_DEPLETED_ITEM" -> {
                val itemId = payload.item_id ?: return false
                api.restockItem(
                    itemId,
                    RestockRequest(
                        quantity = payload.quantity ?: 1,
                        purchased_at = madeAt,
                        mark_in_stock = true,
                    ),
                    idempotencyKey = mutation.id,
                )
            }
            ADD_SHOPPING_ENTRY -> {
                val entry = payload.new_entry ?: return false
                copy.change({ api.createShoppingItem(entry) }) { shoppingFeed.addNew(it) }
            }
            DELETE_SHOPPING_ENTRY -> api.deleteShoppingItem(payload.entry_id ?: return false)
            MARK_IN_STOCK -> api.patchItem(payload.item_id ?: return false, ItemPatch(depleted = false))
            "CREATE_CHORE" -> {
                val chore = ChoreCreateDto(
                    name = payload.name ?: return false,
                    notes = payload.notes,
                    interval_days = payload.interval_days,
                    next_due_at = payload.next_due_at,
                )
                copy.change({
                    if (payload.collection_id == null) api.createStandaloneChore(chore, mutation.id)
                    else api.createChore(payload.collection_id, chore, mutation.id)
                }) { saved.choreCreated(it) }
            }
            "COMPLETE_CHORE" -> {
                val choreId = payload.chore_id ?: return false
                val completion = ChoreCompletePayloadDto(completed_at = madeAt, notes = payload.notes)
                copy.change({ api.completeChore(choreId, completion, mutation.id) }) { saved.choreChanged(it) }
            }
            "COMPLETE_TASK" -> {
                val taskId = payload.task_id ?: return false
                api.completeTask(taskId, TaskCompleteDto(completed_at = madeAt))
            }
            else -> return false
        }
        return true
    }

    /**
     * An entry that is already purchased or deleted, or a task that is already
     * completed, is what the user wanted. It also happens when the first request arrived but its
     * reply was lost. Not for chores: a 409 can also mean that it is no longer due.
     */
    private fun alreadyDone(mutation: PendingMutationEntity, e: HttpException): Boolean = when (mutation.type) {
        "PURCHASE_SHOPPING_ITEM", "COMPLETE_TASK" -> e.code() == 409
        DELETE_SHOPPING_ENTRY, MARK_IN_STOCK -> e.code() == 404
        else -> false
    }

    /**
     * The reason given for a refusal that will not change, such as "no access".
     * Tangible sends those as JSON with a "detail" field. A reverse proxy also
     * answers 404 or 403 while Tangible is down, but with its own page, so that
     * returns null.
     */
    private fun refusalDetail(e: HttpException): String? {
        if (e.code() !in 400..499 || e.code() == 408 || e.code() == 429) return null
        return when (val detail = e.tangibleDetail(moshi)) {
            null -> null
            // Validation errors are a list with a "msg" in each.
            is List<*> -> detail.mapNotNull { (it as? Map<*, *>)?.get("msg") }.joinToString(". ")
            else -> detail.toString()
        }
    }
}
