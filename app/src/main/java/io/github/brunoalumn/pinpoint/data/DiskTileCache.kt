package io.github.brunoalumn.pinpoint.data

import java.io.File
import java.io.IOException

/** Map tiles on disk, bounded by size. The least recently used tiles go first. */
class DiskTileCache(
    private val dir: File,
    private val maxBytes: Long = 30L * 1024 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class Entry(val bytes: ByteArray, val ageMs: Long)

    private class Meta(var size: Long, var storedAt: Long)

    // Access order makes iteration run from least to most recently used.
    private val index = LinkedHashMap<String, Meta>(256, 0.75f, true)
    private var total = 0L
    private var loaded = false

    val sizeBytes: Long
        @Synchronized get() {
            ensureLoaded()
            return total
        }

    fun get(key: String): Entry? {
        val storedAt = synchronized(this) {
            ensureLoaded()
            index[key]?.storedAt ?: return null
        }
        return try {
            Entry(File(dir, key).readBytes(), clock() - storedAt)
        } catch (_: IOException) {
            synchronized(this) { index.remove(key)?.let { total -= it.size } }
            null
        }
    }

    fun put(key: String, bytes: ByteArray) {
        if (bytes.size > maxBytes) return
        val file = File(dir, key)
        try {
            file.parentFile?.mkdirs()
            val temp = File.createTempFile("tile", ".tmp", file.parentFile)
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                temp.delete()
                return
            }
        } catch (_: IOException) {
            return
        }
        synchronized(this) {
            ensureLoaded()
            index.remove(key)?.let { total -= it.size }
            index[key] = Meta(bytes.size.toLong(), clock())
            total += bytes.size
            val oldest = index.entries.iterator()
            while (total > maxBytes && oldest.hasNext()) {
                val (staleKey, meta) = oldest.next()
                if (staleKey == key) continue
                File(dir, staleKey).delete()
                total -= meta.size
                oldest.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        dir.deleteRecursively()
        index.clear()
        total = 0
        loaded = true
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        dir.walkTopDown().filter { it.isFile }.sortedBy { it.lastModified() }.forEach { f ->
            if (f.name.endsWith(".tmp")) {
                f.delete()
            } else {
                index[f.relativeTo(dir).invariantSeparatorsPath] = Meta(f.length(), f.lastModified())
                total += f.length()
            }
        }
    }
}
