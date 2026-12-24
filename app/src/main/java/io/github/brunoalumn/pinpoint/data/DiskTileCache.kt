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
    private var generation = 0L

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
        val gen = synchronized(this) { generation }
        val file = File(dir, key)
        var temp: File? = null
        try {
            file.parentFile?.mkdirs()
            temp = File.createTempFile("tile", ".tmp", file.parentFile)
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                temp.delete()
                return
            }
            temp = null
        } catch (_: IOException) {
            temp?.delete()
            return
        }
        val toDelete = ArrayList<File>()
        synchronized(this) {
            if (gen != generation) {
                toDelete += file
            } else {
                ensureLoaded()
                index.remove(key)?.let { total -= it.size }
                index[key] = Meta(bytes.size.toLong(), clock())
                total += bytes.size
                val oldest = index.entries.iterator()
                while (total > maxBytes && oldest.hasNext()) {
                    val (staleKey, meta) = oldest.next()
                    if (staleKey == key) continue
                    toDelete += File(dir, staleKey)
                    total -= meta.size
                    oldest.remove()
                }
            }
        }
        for (stale in toDelete) {
            stale.delete()
            pruneEmptyParents(stale.parentFile)
        }
    }

    @Synchronized
    fun clear() {
        generation++
        dir.deleteRecursively()
        index.clear()
        total = 0
        loaded = true
    }

    private fun pruneEmptyParents(start: File?) {
        var cur = start
        while (cur != null && cur != dir) {
            if (!cur.delete()) break
            cur = cur.parentFile
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!dir.exists()) return
        val entries = ArrayList<Triple<String, Long, Long>>()
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            if (f.name.endsWith(".tmp")) {
                f.delete()
            } else {
                val len = f.length()
                val mod = f.lastModified()
                entries += Triple(f.relativeTo(dir).invariantSeparatorsPath, len, mod)
            }
        }
        entries.sortBy { it.third }
        for ((rel, len, mod) in entries) {
            index[rel] = Meta(len, mod)
            total += len
        }
    }
}
