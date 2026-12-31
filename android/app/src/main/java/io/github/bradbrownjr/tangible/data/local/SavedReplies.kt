package io.github.bradbrownjr.tangible.data.local

import android.database.sqlite.SQLiteException
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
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
    fun <T> observe(key: String, type: Class<T>): Flow<List<T>> = observeOrNull(key, type).map { it.orEmpty() }

    /** The saved list, or null when there is none, or when it is too big for Android to read (2 MB). */
    fun <T> observeOrNull(key: String, type: Class<T>): Flow<List<T>?> =
        dao.observe(key).catch { if (it is SQLiteException || it is IllegalStateException) emit(null) else throw it }.distinctUntilChanged().map { json ->
            try {
                json?.let { adapter(type).fromJson(it) }
            } catch (e: JsonDataException) {
                // Saved by an app version with other fields. The next refresh replaces it.
                null
            } catch (e: IOException) {
                null
            }
        }

    suspend fun <T> save(key: String, type: Class<T>, rows: List<T>) =
        dao.upsert(SavedReplyEntity(key, adapter(type).toJson(rows)))

    /** Makes a change to the saved list, if there is one, when the server has made it too. */
    suspend fun <T> update(key: String, type: Class<T>, change: (List<T>) -> List<T>) {
        val rows = observeOrNull(key, type).first() ?: return
        save(key, type, change(rows))
    }

    private fun <T> adapter(type: Class<T>) =
        moshi.adapter<List<T>>(Types.newParameterizedType(List::class.java, type))
}
