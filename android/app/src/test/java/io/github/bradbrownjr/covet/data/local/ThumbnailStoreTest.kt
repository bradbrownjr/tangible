package io.github.bradbrownjr.tangible.data.local

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = folder.root.resolve("thumbnails")
    private val store by lazy { ThumbnailStore(dir, maxBytes = 100) }

    private fun saved() = dir.list().orEmpty().sorted()

    /** Returns the ids that were downloaded. */
    private fun update(vararg wanted: String, size: Int = 40): List<String> = runBlocking {
        val asked = mutableListOf<String>()
        store.update(wanted.toList()) { id, save ->
            asked += id
            if (id != "broken") save(ByteArray(size))
        }
        asked
    }

    @Test fun `only missing ones are downloaded and others are deleted`() {
        assertEquals(listOf("b", "a"), update("b", "a"))
        assertEquals(listOf("c"), update("c", "b"))
        assertEquals(listOf("b", "c"), saved())
        assertEquals(emptyList<String>(), update("c", "b"))
        assertEquals(emptyList<String>(), update())
        assertEquals(emptyList<String>(), saved())
    }

    @Test fun `it stops when it is full`() {
        assertEquals(listOf("e", "d", "c"), update("e", "d", "c", "b", "a"))
        assertEquals(listOf("d", "e"), saved())
    }

    @Test fun `a new photo takes the place of the oldest`() {
        update("d", "c", "b")
        update("e", "d", "c", "b", size = 20)
        assertEquals(listOf("c", "d", "e"), saved())
        update("f", "e", "d", "c", "b", size = 60)
        assertEquals(listOf("e", "f"), saved())
        assertEquals(80, dir.listFiles()!!.sumOf { it.length() })
    }

    @Test fun `one that is too big deletes nothing`() {
        update("b", "a")
        update("b", "c", "a", size = 70)
        assertEquals(listOf("a", "b"), saved())
    }

    @Test fun `one that cannot be loaded is skipped`() {
        assertEquals(listOf("broken", "a"), update("broken", "a"))
        assertEquals(listOf("a"), saved())
    }

    @Test fun `half a file is not a thumbnail and an id is not a path`() {
        dir.mkdirs()
        dir.resolve("a.part").writeText("half")
        assertEquals(listOf("a"), update("../evil", "a"))
        assertEquals(listOf("a"), saved())
        assertFalse(folder.root.resolve("evil").exists())
        store.clear()
        assertFalse(dir.exists())
    }
}
