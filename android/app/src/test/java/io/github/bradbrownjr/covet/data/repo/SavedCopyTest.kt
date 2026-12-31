package io.github.bradbrownjr.tangible.data.repo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedCopyTest {
    private val copy = SavedCopy()
    private var onServer = listOf("milk", "bread")
    private var onPhone = emptyList<String>()

    private suspend fun checkOff(entry: String) =
        copy.change({ onServer = onServer - entry }) { onPhone = onPhone - entry }

    @Test fun `an answer from before a change is not saved but asked for again`() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        var reads = 0
        val refresh = async {
            copy.refresh(
                read = { onServer.also { if (++reads == 1) slow.await() } },
                save = { onPhone = it },
            )
        }
        yield()
        checkOff("milk")
        slow.complete(Unit)
        assertEquals(listOf("bread"), refresh.await())
        assertEquals(listOf("bread"), onPhone)
        assertEquals(2, reads)
    }

    @Test fun `constant changes do not keep a refresh going forever`() = runBlocking {
        var reads = 0
        val changes = mutableListOf<Job>()
        copy.refresh(
            read = {
                reads++
                onServer.also {
                    changes += launch { checkOff("milk") }
                    delay(20)
                }
            },
            save = { onPhone = it },
        )
        changes.joinAll()
        assertEquals(3, reads)
        assertEquals("the last change is saved after the answer", listOf("bread"), onPhone)
    }

    @Test fun `answers for the previous account are thrown away`() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val refresh = async { runCatching { copy.refresh({ slow.await(); onServer }) { onPhone = it } } }
        val change = async { copy.change({ slow.await() }) { onPhone = listOf("changed") } }
        yield()
        copy.startOver { onPhone = emptyList() }
        slow.complete(Unit)
        change.await()
        assertTrue(refresh.await().exceptionOrNull() is AccountChangedException)
        assertTrue(onPhone.isEmpty())
    }

    @Test fun `a failed change leaves the saved copy alone`() = runBlocking {
        onPhone = onServer
        runCatching { copy.change<Unit>({ error("refused") }) { onPhone = emptyList() } }
        assertEquals(onServer, onPhone)
    }

    @Test fun `only what differs is sent and emptied text becomes null`() {
        val fields = buildMap<String, Any?> {
            putChanged("name", " Milk ", "Milk")
            putChanged("brand", "", "Acme")
            putChanged("notes", " 2 percent", null)
            putChanged("category_slug", "", null)
        }
        assertEquals(mapOf("brand" to null, "notes" to "2 percent"), fields)
    }
}
