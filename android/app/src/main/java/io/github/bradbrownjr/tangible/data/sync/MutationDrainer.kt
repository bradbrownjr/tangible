package io.github.bradbrownjr.tangible.data.sync

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import io.github.bradbrownjr.tangible.data.local.PendingMutationDao
import io.github.bradbrownjr.tangible.data.local.PendingMutationEntity
import io.github.bradbrownjr.tangible.data.remote.ChoreCreateDto
import io.github.bradbrownjr.tangible.data.remote.PurchaseRequest
import io.github.bradbrownjr.tangible.data.remote.RestockRequest
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import retrofit2.HttpException
import java.io.IOException
import java.time.Instant
import javax.inject.Inject

/**
 * Sends the queued changes to the server.
 *
 * A change leaves the queue only when the server accepted it or Tangible itself
 * refused it. Anything else (no answer, a server error, an error page from a
 * reverse proxy) keeps it for another try. Every request carries the change's
 * id as its Idempotency-Key, so sending it twice is safe.
 */
class MutationDrainer @Inject constructor(
    private val api: TangibleApi,
    private val dao: PendingMutationDao,
    private val moshi: Moshi,
) {
    /** Returns false when something is left that should be tried again later. */
    suspend fun drain(account: String?): Boolean {
        var allSent = true
        for (mutation in dao.getAll()) {
            val payload = parse(mutation)
            if (payload?.account != null && !payload.account.equals(account, ignoreCase = true)) {
                // Waits until the person who made the change signs in again.
                continue
            }
            try {
                if (payload != null) send(mutation, payload)
            } catch (e: IOException) {
                // The server cannot be reached, so the rest would fail too.
                return false
            } catch (e: HttpException) {
                // Signed out. Signing in starts the queue again.
                if (e.code() == 401) return true
                if (!refusedByTangible(e)) {
                    // Later changes may still go through.
                    allSent = false
                    continue
                }
            } catch (e: JsonDataException) {
                // The server accepted the change; only its reply was unexpected.
            }
            dao.delete(mutation.id)
        }
        return allSent
    }

    /** Null when the saved arguments cannot be read, which no retry would fix. */
    private fun parse(mutation: PendingMutationEntity): PendingPayload? = try {
        moshi.adapter(PendingPayload::class.java).fromJson(mutation.payloadJson)
    } catch (e: IOException) {
        null
    } catch (e: JsonDataException) {
        null
    }

    private suspend fun send(mutation: PendingMutationEntity, payload: PendingPayload) {
        val madeAt = Instant.ofEpochMilli(mutation.createdAt).toString()
        when (mutation.type) {
            "PURCHASE_SHOPPING_ITEM" -> {
                val entryId = payload.entry_id ?: return
                api.purchaseShoppingItem(entryId, PurchaseRequest(purchased_at = madeAt), mutation.id)
            }
            "RESTOCK_DEPLETED_ITEM" -> {
                val itemId = payload.item_id ?: return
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
            "CREATE_CHORE" -> {
                val chore = ChoreCreateDto(
                    name = payload.name ?: return,
                    notes = payload.notes,
                    interval_days = payload.interval_days,
                    next_due_at = payload.next_due_at,
                )
                if (payload.collection_id == null) {
                    api.createStandaloneChore(chore, mutation.id)
                } else {
                    api.createChore(payload.collection_id, chore, mutation.id)
                }
            }
        }
    }

    /**
     * True for a refusal that will not change, such as "no access" or "already
     * purchased". Tangible sends those as JSON with a "detail" field. A reverse
     * proxy also answers 404 or 403 while Tangible is down, but with its own page.
     */
    private fun refusedByTangible(e: HttpException): Boolean {
        if (e.code() !in 400..499 || e.code() == 408 || e.code() == 429) return false
        val body = try {
            e.response()?.errorBody()?.string()
        } catch (_: IOException) {
            null
        }
        return runCatching {
            moshi.adapter(Map::class.java).fromJson(body.orEmpty())?.containsKey("detail") == true
        }.getOrDefault(false)
    }
}
