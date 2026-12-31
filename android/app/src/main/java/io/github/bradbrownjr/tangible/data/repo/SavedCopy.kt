package io.github.bradbrownjr.tangible.data.repo

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** The answer was for an account that is no longer signed in, so it was thrown away. */
class AccountChangedException : Exception()

/**
 * Every write of server data to the phone goes through here, because an answer
 * can arrive too late to be saved:
 *
 * - It belongs to an account that has signed out since.
 * - It was read before a change that has been sent since, and would undo it on
 *   the screen. Somebody who then checks off the same entry again would restock
 *   the item twice.
 *
 * Do not call one of these functions from inside a `read` or `save`.
 */
@Singleton
class SavedCopy @Inject constructor() {
    private val lock = Mutex()
    private var account = 0
    private var changes = 0

    /** Saves what [read] gets. Reads it again if something was changed in the meantime. */
    suspend fun <T> refresh(read: suspend () -> T, save: suspend (T) -> Unit): T {
        val owner = lock.withLock { account }
        fun checkOwner() {
            if (owner != account) throw AccountChangedException()
        }
        repeat(2) {
            val before = lock.withLock { changes }
            val answer = read()
            lock.withLock {
                checkOwner()
                if (before == changes) {
                    save(answer)
                    return answer
                }
            }
        }
        // Changes keep coming. Now let them wait: each is saved after this answer.
        lock.withLock {
            checkOwner()
            return read().also { save(it) }
        }
    }

    /** Sends a change, then lets [save] make the same change to the saved copy. */
    suspend fun <T> change(send: suspend () -> T, save: suspend (T) -> Unit = {}): T {
        val owner = lock.withLock { account }
        val answer = send()
        lock.withLock {
            if (owner == account) {
                changes++
                save(answer)
            }
        }
        return answer
    }

    /** Runs [clear] and refuses every answer that is still on its way. */
    suspend fun startOver(clear: suspend () -> Unit) = lock.withLock {
        account++
        clear()
    }
}
