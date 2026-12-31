package io.github.bradbrownjr.tangible.data.local

import java.io.File

/**
 * Thumbnails on the phone, one file per photo id, never more than [maxBytes] together.
 *
 * This is not left to Coil's cache, which drops what was not used for longest: with
 * more thumbnails than fit, each update would download all of them again.
 */
class ThumbnailStore(private val dir: File, private val maxBytes: Long) {

    /** Where the thumbnail of the photo is, if there is one. */
    fun file(photoId: String) = File(dir, photoId)

    fun clear() {
        dir.deleteRecursively()
    }

    /**
     * Deletes the thumbnails that are not [wanted] and calls [download] for the ones
     * that are missing, until there is no more room. [wanted] has the most important
     * first: they replace later ones. [download] may leave one out by not saving it.
     */
    suspend fun update(wanted: List<String>, download: suspend (id: String, save: (ByteArray) -> Unit) -> Unit) {
        // An id becomes a file name, so nothing with a slash.
        val rank = wanted.filter { id -> id.all(Char::isLetterOrDigit) }.withIndex().associate { it.value to it.index }
        files().forEach { if (it.name !in rank) it.delete() }
        for (id in rank.keys) {
            if (file(id).exists()) continue
            var full = false
            download(id) { bytes -> full = !save(id, bytes, rank) }
            if (full) return
        }
    }

    /** Returns false if there is no room, even without the less important ones. */
    private fun save(id: String, bytes: ByteArray, rank: Map<String, Int>): Boolean {
        val (keep, less) = files().partition { rank.getValue(it.name) < rank.getValue(id) }
        val room = maxBytes - keep.sumOf { it.length() } - bytes.size
        if (room < 0) return false
        var used = less.sumOf { it.length() }
        for (file in less.sortedByDescending { rank.getValue(it.name) }) {
            if (used <= room) break
            used -= file.length()
            file.delete()
        }
        dir.mkdirs()
        // Renamed when complete, so that half a file is never taken for a thumbnail.
        val part = File(dir, "$id$PART")
        part.writeBytes(bytes)
        part.renameTo(file(id))
        return true
    }

    private fun files(): List<File> = dir.listFiles().orEmpty().filter { file ->
        if (file.name.endsWith(PART)) file.delete()
        !file.name.endsWith(PART)
    }

    private companion object {
        const val PART = ".part"
    }
}
