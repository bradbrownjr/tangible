package io.github.bradbrownjr.tangible.data.repo

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.bradbrownjr.tangible.data.local.ItemDao
import io.github.bradbrownjr.tangible.data.local.ThumbnailStore
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** About 3,000 thumbnails. */
private const val MAX_BYTES = 100L * 1024 * 1024

/** The server answers 300 requests a minute, and the screens need them too. */
private const val PAUSE_MS = 1_000L

/** A thumbnail of each item's main photo, to show when the server cannot be reached. */
@Singleton
class ThumbnailRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val api: TangibleApi,
    private val items: ItemDao,
    private val copy: SavedCopy,
) {
    private val store = ThumbnailStore(File(context.cacheDir, "thumbnails"), MAX_BYTES)

    fun file(photoId: String): File = store.file(photoId)

    /** Call it inside [SavedCopy.startOver]. */
    fun clear() = store.clear()

    /** Downloads what is missing. Slow the first time. It can be stopped and continued later. */
    suspend fun update() = withContext(Dispatchers.IO) {
        store.update(items.mainPhotoIds()) { id, save ->
            try {
                copy.refresh({ download(id) }, save)
            } catch (e: HttpException) {
                // Any other error is about this photo only, such as a file that is gone.
                if (e.code() == 401 || e.code() == 429) throw e
            }
            delay(PAUSE_MS)
        }
    }

    private suspend fun download(id: String): ByteArray = api.getThumbnail(id).use { body ->
        // Such as the sign-in page of a public Wi-Fi network.
        if (body.contentType()?.type != "image") throw IOException("Not an image")
        body.bytes()
    }
}
