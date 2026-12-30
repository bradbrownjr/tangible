package io.github.bradbrownjr.tangible.data.sync

import android.content.Context
import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.local.PendingMutationDao
import io.github.bradbrownjr.tangible.data.local.PendingMutationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Arguments of a queued change. Each mutation type uses only the fields it needs. */
@JsonClass(generateAdapter = true)
data class PendingPayload(
    val entry_id: String? = null,
    val item_id: String? = null,
    val quantity: Int? = null,
    val collection_id: String? = null,
    /** Name of the chore, or of the shopping entry, to show if the server refuses it. */
    val name: String? = null,
    val notes: String? = null,
    val interval_days: Int? = null,
    val next_due_at: String? = null,
    /** Who made the change, so it is never sent from somebody else's account. */
    val account: String? = null,
) {
    /** Changes saved by old versions have no account and belong to anyone. */
    fun belongsTo(username: String?): Boolean =
        account == null || account.equals(username, ignoreCase = true)
}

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
        combine(dao.observeRefused(), session.username) { rows, username ->
            refusedChanges(rows, username, moshi)
        }

    suspend fun dismiss(changes: List<RefusedChange>) = changes.forEach { dao.delete(it.id) }

    /** [id] must be the Idempotency-Key already used for the failed attempt. */
    suspend fun add(id: String, type: String, payload: PendingPayload) {
        val owned = payload.copy(account = session.username.first())
        dao.insert(PendingMutationEntity(id = id, type = type, payloadJson = adapter.toJson(owned)))
        // The phone can be online while the server is down, so do not wait for
        // the next connectivity change.
        MutationDrainerWorker.enqueue(context)
    }
}

internal fun refusedChanges(
    rows: List<PendingMutationEntity>,
    username: String?,
    moshi: Moshi,
): List<RefusedChange> {
    if (username == null) return emptyList()
    return rows.mapNotNull { row ->
        val payload = row.payload(moshi) ?: PendingPayload()
        if (!payload.belongsTo(username)) return@mapNotNull null
        RefusedChange(row.id, row.type, payload, row.refusedStatus ?: REFUSED_UNREADABLE, row.refusedDetail)
    }
}
