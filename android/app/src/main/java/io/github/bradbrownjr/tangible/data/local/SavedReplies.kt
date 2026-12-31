package io.github.bradbrownjr.tangible.data.local

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject

/** Keeps short lists from the server as they came, see [SavedReplyEntity]. */
class SavedReplies @Inject constructor(
    private val dao: SavedReplyDao,
    private val moshi: Moshi,
) {
    /** The saved list, or an empty one when there is none. */
    fun <T> observe(key: String, type: Class<T>): Flow<List<T>> =
        dao.observe(key).distinctUntilChanged().map { json ->
            try {
                json?.let { adapter(type).fromJson(it) }.orEmpty()
            } catch (e: JsonDataException) {
                // Saved by an app version with other fields. The next refresh replaces it.
                emptyList()
            } catch (e: IOException) {
                emptyList()
            }
        }

    suspend fun <T> save(key: String, type: Class<T>, rows: List<T>) =
        dao.upsert(SavedReplyEntity(key, adapter(type).toJson(rows)))

    /** Makes a change to the saved list, when the server has made it too. */
    suspend fun <T> update(key: String, type: Class<T>, change: (List<T>) -> List<T>) =
        save(key, type, change(observe(key, type).first()))

    private fun <T> adapter(type: Class<T>) =
        moshi.adapter<List<T>>(Types.newParameterizedType(List::class.java, type))
}
