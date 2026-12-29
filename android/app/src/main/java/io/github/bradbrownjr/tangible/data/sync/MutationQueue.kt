package io.github.bradbrownjr.tangible.data.sync

import android.content.Context
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.local.PendingMutationDao
import io.github.bradbrownjr.tangible.data.local.PendingMutationEntity
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Arguments of a queued change. Each mutation type uses only the fields it needs. */
@JsonClass(generateAdapter = true)
data class PendingPayload(
    val entry_id: String? = null,
    val item_id: String? = null,
    val quantity: Int? = null,
    val collection_id: String? = null,
    val name: String? = null,
    val notes: String? = null,
    val interval_days: Int? = null,
    val next_due_at: String? = null,
    /** Who made the change, so it is never sent from somebody else's account. */
    val account: String? = null,
)

/** Saves changes the server could not be reached for, and starts sending them. */
@Singleton
class MutationQueue @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: PendingMutationDao,
    private val session: SessionStore,
    moshi: Moshi,
) {
    private val adapter = moshi.adapter(PendingPayload::class.java)

    /** [id] must be the Idempotency-Key already used for the failed attempt. */
    suspend fun add(id: String, type: String, payload: PendingPayload) {
        val owned = payload.copy(account = session.username.first())
        dao.insert(PendingMutationEntity(id = id, type = type, payloadJson = adapter.toJson(owned)))
        // The phone can be online while the server is down, so do not wait for
        // the next connectivity change.
        MutationDrainerWorker.enqueue(context)
    }
}
