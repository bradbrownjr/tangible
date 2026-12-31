package io.github.bradbrownjr.tangible.data.repo

import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import io.github.bradbrownjr.tangible.data.local.TangibleDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Everything this phone has copied from the server for the signed-in account. */
class ServerData @Inject constructor(
    private val db: TangibleDatabase,
    private val copy: SavedCopy,
    private val images: ImageLoader,
    private val collections: CollectionRepository,
    private val categories: CategoryRepository,
    private val items: ItemRepository,
    private val locations: LocationRepository,
    private val shopping: ShoppingRepository,
    private val chores: ChoreRepository,
    private val tasks: TaskRepository,
    private val alerts: AlertRepository,
    private val thumbnails: ThumbnailRepository,
) {
    /** Copies it all again, or as much as the server gives. Throws if that is not everything. */
    suspend fun refresh() {
        val ids = collections.refresh().map { it.id }
        refreshEach(
            listOf<suspend () -> Unit>(
                { categories.refresh() },
                { items.refreshAll(ids) },
                { shopping.refresh() },
                { chores.refresh(null) },
                { tasks.refresh() },
                { tasks.refreshScoreboard() },
                { alerts.refresh() },
            ) + ids.flatMap { id -> listOf<suspend () -> Unit>({ locations.refresh(id) }, { chores.refresh(id) }) },
        )
    }

    /** Another account must never see it, so call this whenever the account can change. */
    @OptIn(ExperimentalCoilApi::class)
    suspend fun clear() = withContext(Dispatchers.IO) {
        copy.startOver {
            db.clearServerData()
            thumbnails.clear()
        }
        images.memoryCache?.clear()
        images.diskCache?.clear()
    }
}

/**
 * Runs all of [refreshes] at once. One that fails does not stop the others, and
 * its saved copy stays. Throws the failure when all are done, or the first of them.
 */
internal suspend fun refreshEach(refreshes: List<suspend () -> Any?>) = coroutineScope {
    val failures = refreshes.map { refresh ->
        async {
            try {
                refresh()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                t
            }
        }
    }.awaitAll()
    failures.firstNotNullOfOrNull { it }?.let { throw it }
}
