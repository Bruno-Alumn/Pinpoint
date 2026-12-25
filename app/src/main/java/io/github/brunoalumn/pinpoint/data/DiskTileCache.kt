package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import java.io.File
import java.io.IOException

/** Disk usage summary for one tile prefix (e.g. "clean", "imagery", "topo", "elevation"). */
@Immutable
data class PrefixStats(val bytes: Long = 0L, val count: Int = 0)

/** Snapshot of on-disk tile cache usage across all layers. */
@Immutable
data class CacheStats(
    val totalBytes: Long = 0L,
    val tileCount: Int = 0,
    val byPrefix: Map<String, PrefixStats> = emptyMap(),
) {
    fun bytesFor(prefixes: Set<String>): Long = prefixes.sumOf { byPrefix[it]?.bytes ?: 0L }
    fun countFor(prefixes: Set<String>): Int = prefixes.sumOf { byPrefix[it]?.count ?: 0 }

    companion object {
        val EMPTY = CacheStats()
    }
}

/** Map tiles on disk, bounded by size. The least recently used tiles go first. */
class DiskTileCache(
    private val dir: File,
    maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class Entry(val bytes: ByteArray, val ageMs: Long)

    private class Meta(var size: Long, var storedAt: Long)

    // Metadata lookup that never mutates LRU order (used by contains/ageMs/bytesOf/stats).
    private val metaByKey = HashMap<String, Meta>(256)
    // Access-ordered key set so iteration runs from least to most recently used on get()/put().
    private val lru = LinkedHashMap<String, Boolean>(256, 0.75f, true)
    private var limitBytes: Long = maxBytes.coerceAtLeast(1L)
    private var total = 0L
    private var loaded = false
    private var generation = 0L

    val maxBytes: Long
        @Synchronized get() = limitBytes

    val sizeBytes: Long
        @Synchronized get() {
            ensureLoaded()
            return total
        }

    /** Updates the disk budget and immediately evicts least-recently-used tiles if over limit. */
    fun setMaxBytes(newMaxBytes: Long) {
        val bounded = newMaxBytes.coerceAtLeast(1L)
        val toDelete = ArrayList<File>()
        synchronized(this) {
            val shrinking = bounded < limitBytes
            limitBytes = bounded
            if (!shrinking && (!loaded || total <= limitBytes)) return
            ensureLoaded()
            evictToLimit(keepKey = null, out = toDelete)
        }
        deleteFiles(toDelete)
    }

    /** Age in milliseconds of a cached key without reading its file or changing LRU order, or null if absent. */
    @Synchronized
    fun ageMs(key: String): Long? {
        ensureLoaded()
        val meta = metaByKey[key] ?: return null
        return (clock() - meta.storedAt).coerceAtLeast(0L)
    }

    @Synchronized
    fun contains(key: String): Boolean {
        ensureLoaded()
        return key in metaByKey
    }

    /** Total cached bytes on disk across [keys] without changing LRU order. */
    @Synchronized
    fun bytesOf(keys: Collection<String>): Long {
        ensureLoaded()
        var sum = 0L
        for (key in keys) {
            sum += metaByKey[key]?.size ?: 0L
        }
        return sum
    }

    /** Snapshot of total and per-prefix cache size and tile count. */
    @Synchronized
    fun stats(): CacheStats {
        ensureLoaded()
        if (metaByKey.isEmpty()) return CacheStats.EMPTY
        val bytesByPrefix = HashMap<String, Long>()
        val countByPrefix = HashMap<String, Int>()
        for ((key, meta) in metaByKey) {
            val prefix = key.substringBefore('/')
            bytesByPrefix[prefix] = (bytesByPrefix[prefix] ?: 0L) + meta.size
            countByPrefix[prefix] = (countByPrefix[prefix] ?: 0) + 1
        }
        val map = LinkedHashMap<String, PrefixStats>(bytesByPrefix.size)
        for ((prefix, bytes) in bytesByPrefix) {
            map[prefix] = PrefixStats(bytes, countByPrefix[prefix] ?: 0)
        }
        return CacheStats(totalBytes = total, tileCount = metaByKey.size, byPrefix = map)
    }

    fun get(key: String): Entry? {
        val storedAt = synchronized(this) {
            ensureLoaded()
            val meta = metaByKey[key] ?: return null
            if (lru[key] == null) lru[key] = true // Touch access order so this key becomes most recently used.
            meta.storedAt
        }
        return try {
            Entry(File(dir, key).readBytes(), (clock() - storedAt).coerceAtLeast(0L))
        } catch (_: IOException) {
            synchronized(this) {
                lru.remove(key)
                metaByKey.remove(key)?.let { total = (total - it.size).coerceAtLeast(0L) }
            }
            null
        }
    }

    fun put(key: String, bytes: ByteArray) {
        val (gen, currentLimit) = synchronized(this) { generation to limitBytes }
        if (bytes.size > currentLimit) return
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
                metaByKey.remove(key)?.let { total = (total - it.size).coerceAtLeast(0L) }
                lru.remove(key)
                metaByKey[key] = Meta(bytes.size.toLong(), clock())
                lru[key] = true
                total += bytes.size
                evictToLimit(keepKey = key, out = toDelete)
            }
        }
        deleteFiles(toDelete)
    }

    /** Removes specific tile keys from disk and index, returning the number of tiles deleted. */
    fun remove(keys: Collection<String>): Int {
        if (keys.isEmpty()) return 0
        val toDelete = ArrayList<File>()
        synchronized(this) {
            ensureLoaded()
            for (key in keys) {
                val meta = metaByKey.remove(key) ?: continue
                lru.remove(key)
                total = (total - meta.size).coerceAtLeast(0L)
                toDelete += File(dir, key)
            }
        }
        deleteFiles(toDelete)
        return toDelete.size
    }

    /** Removes every cached tile whose top-level prefix is in [prefixes]. */
    fun clearPrefixes(prefixes: Set<String>): Int {
        if (prefixes.isEmpty()) return 0
        val toDelete = ArrayList<File>()
        synchronized(this) {
            ensureLoaded()
            val it = metaByKey.entries.iterator()
            while (it.hasNext()) {
                val (key, meta) = it.next()
                if (key.substringBefore('/') in prefixes) {
                    lru.remove(key)
                    total = (total - meta.size).coerceAtLeast(0L)
                    toDelete += File(dir, key)
                    it.remove()
                }
            }
        }
        deleteFiles(toDelete)
        return toDelete.size
    }

    @Synchronized
    fun clear() {
        generation++
        dir.deleteRecursively()
        metaByKey.clear()
        lru.clear()
        total = 0
        loaded = true
    }

    private fun evictToLimit(keepKey: String?, out: MutableList<File>) {
        val oldest = lru.entries.iterator()
        while (total > limitBytes && oldest.hasNext()) {
            val staleKey = oldest.next().key
            if (staleKey == keepKey) continue
            val meta = metaByKey.remove(staleKey)
            oldest.remove()
            if (meta != null) {
                out += File(dir, staleKey)
                total = (total - meta.size).coerceAtLeast(0L)
            }
        }
    }

    private fun deleteFiles(files: List<File>) {
        for (stale in files) {
            stale.delete()
            pruneEmptyParents(stale.parentFile)
        }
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
            metaByKey[rel] = Meta(len, mod)
            lru[rel] = true
            total += len
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 100L * 1024 * 1024
    }
}
