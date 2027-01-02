package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import java.io.File
import java.io.IOException

/** Disk usage summary for one tile prefix (e.g. "clean", "imagery", "topo", "elevation"). */
@Immutable
data class PrefixStats(
    val bytes: Long = 0L,
    val count: Int = 0,
    /** How much of [bytes] belongs to areas saved for offline use. */
    val savedBytes: Long = 0L,
)

/** Snapshot of on-disk tile cache usage across all layers. */
@Immutable
data class CacheStats(
    val totalBytes: Long = 0L,
    val tileCount: Int = 0,
    val byPrefix: Map<String, PrefixStats> = emptyMap(),
) {
    val savedBytes: Long get() = byPrefix.values.sumOf { it.savedBytes }

    fun savedBytesFor(prefixes: Set<String>): Long = prefixes.sumOf { byPrefix[it]?.savedBytes ?: 0L }
    fun bytesFor(prefixes: Set<String>): Long = prefixes.sumOf { byPrefix[it]?.bytes ?: 0L }
    fun countFor(prefixes: Set<String>): Int = prefixes.sumOf { byPrefix[it]?.count ?: 0 }

    companion object {
        val EMPTY = CacheStats()
    }
}

/**
 * Map tiles on disk, bounded by size. The least recently used tiles go first. Those of areas saved
 * for offline use stay until the area is deleted: once they fill the cache, nothing new is kept.
 * [initiallySaved] is asked on first use.
 */
class DiskTileCache(
    private val dir: File,
    maxBytes: Long = DEFAULT_MAX_BYTES,
    private val initiallySaved: () -> Set<String> = { emptySet() },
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
    private var saved: Set<String>? = null
    /** Areas on their way in, which are not among the saved ones yet. */
    private val arriving = ArrayList<Set<String>>()
    /** Clear counters per top-level prefix and for full clears, so clearing one bucket never aborts another. */
    private val prefixClearGen = HashMap<String, Long>()
    private var fullClearGen = 0L
    /** When single keys were removed, which matters only to those being written at that time. */
    private val removedAt = HashMap<String, Long>()
    private var removals = 0L
    private var writers = 0

    val maxBytes: Long
        @Synchronized get() = limitBytes

    val sizeBytes: Long
        get() {
            val parentsToPrune = ArrayList<File>()
            val size = synchronized(this) {
                ensureLoaded(parentsToPrune)
                total
            }
            if (parentsToPrune.isNotEmpty()) pruneParents(parentsToPrune)
            return size
        }

    /** The keys of all areas saved for offline use, which are never cleared to make room. */
    @Synchronized
    fun keepSaved(keys: Set<String>) {
        saved = keys
    }

    /** Like [keepSaved], for an area while [download] fetches it. */
    suspend fun <T> keepingArriving(keys: Set<String>, download: suspend () -> T): T {
        synchronized(this) { arriving += keys }
        try {
            return download()
        } finally {
            synchronized(this) { arriving -= keys }
        }
    }

    /** Updates the disk budget and immediately evicts least-recently-used tiles if over limit. */
    fun setMaxBytes(newMaxBytes: Long) {
        val bounded = newMaxBytes.coerceAtLeast(1L)
        val parentsToPrune = ArrayList<File>()
        synchronized(this) {
            val shrinking = bounded < limitBytes
            limitBytes = bounded
            if (!shrinking && (!loaded || total <= limitBytes)) return
            ensureLoaded(parentsToPrune)
            evictToLimit(keepKey = null, parentsToPrune = parentsToPrune)
        }
        pruneParents(parentsToPrune)
    }

    /** Age in milliseconds of a cached key without reading its file or changing LRU order, or null if absent. */
    fun ageMs(key: String): Long? = ageMs(key, use = false)

    /** Like [ageMs], but the key counts as just used, so that it is among the last to go. */
    fun touch(key: String): Long? = ageMs(key, use = true)

    private fun ageMs(key: String, use: Boolean): Long? {
        if (!isSafeKey(key)) return null
        val parentsToPrune = ArrayList<File>()
        val age = synchronized(this) {
            ensureLoaded(parentsToPrune)
            val meta = metaByKey[key] ?: return@synchronized null
            if (use) lru[key] = true
            (clock() - meta.storedAt).coerceAtLeast(0L)
        }
        if (parentsToPrune.isNotEmpty()) pruneParents(parentsToPrune)
        return age
    }

    fun contains(key: String): Boolean {
        if (!isSafeKey(key)) return false
        val parentsToPrune = ArrayList<File>()
        val found = synchronized(this) {
            ensureLoaded(parentsToPrune)
            key in metaByKey
        }
        if (parentsToPrune.isNotEmpty()) pruneParents(parentsToPrune)
        return found
    }

    /** Total cached bytes on disk across [keys] without changing LRU order. */
    fun bytesOf(keys: Collection<String>): Long {
        val parentsToPrune = ArrayList<File>()
        val sum = synchronized(this) {
            ensureLoaded(parentsToPrune)
            var s = 0L
            for (key in keys) {
                if (isSafeKey(key)) s += metaByKey[key]?.size ?: 0L
            }
            s
        }
        if (parentsToPrune.isNotEmpty()) pruneParents(parentsToPrune)
        return sum
    }

    /** Snapshot of total and per-prefix cache size and tile count. */
    fun stats(): CacheStats {
        val parentsToPrune = ArrayList<File>()
        val snapshot = synchronized(this) {
            ensureLoaded(parentsToPrune)
            if (metaByKey.isEmpty()) return@synchronized CacheStats.EMPTY
            val bytesByPrefix = HashMap<String, Long>()
            val countByPrefix = HashMap<String, Int>()
            val savedByPrefix = HashMap<String, Long>()
            val savedKeys = savedKeys()
            for ((key, meta) in metaByKey) {
                val prefix = key.substringBefore('/')
                bytesByPrefix[prefix] = (bytesByPrefix[prefix] ?: 0L) + meta.size
                countByPrefix[prefix] = (countByPrefix[prefix] ?: 0) + 1
                if (key in savedKeys) savedByPrefix[prefix] = (savedByPrefix[prefix] ?: 0L) + meta.size
            }
            val map = LinkedHashMap<String, PrefixStats>(bytesByPrefix.size)
            for ((prefix, bytes) in bytesByPrefix) {
                map[prefix] = PrefixStats(bytes, countByPrefix[prefix] ?: 0, savedByPrefix[prefix] ?: 0L)
            }
            CacheStats(totalBytes = total, tileCount = metaByKey.size, byPrefix = map)
        }
        if (parentsToPrune.isNotEmpty()) pruneParents(parentsToPrune)
        return snapshot
    }

    fun get(key: String): Entry? {
        if (!isSafeKey(key)) return null
        val parentsToPrune = ArrayList<File>()
        val capturedMeta = synchronized(this) {
            ensureLoaded(parentsToPrune)
            val meta = metaByKey[key] ?: return@synchronized null
            if (lru[key] == null) lru[key] = true // Touch access order so this key becomes most recently used.
            meta
        }
        if (parentsToPrune.isNotEmpty()) pruneParents(parentsToPrune)
        if (capturedMeta == null) return null
        val file = File(dir, key)
        return try {
            val bytes = file.readBytes()
            if (bytes.isEmpty()) {
                val parent = synchronized(this) {
                    if (metaByKey[key] === capturedMeta && file.length() == 0L) {
                        lru.remove(key)
                        metaByKey.remove(key)?.let { total = (total - it.size).coerceAtLeast(0L) }
                        file.delete()
                        file.parentFile
                    } else {
                        null
                    }
                }
                if (parent != null) pruneEmptyParents(parent)
                null
            } else {
                Entry(bytes, (clock() - capturedMeta.storedAt).coerceAtLeast(0L))
            }
        } catch (_: IOException) {
            synchronized(this) {
                if (metaByKey[key] === capturedMeta) {
                    lru.remove(key)
                    metaByKey.remove(key)?.let { total = (total - it.size).coerceAtLeast(0L) }
                }
            }
            null
        }
    }

    /** Writes [bytes] for [key] if accepted by the cache budget and not invalidated; returns true when stored. */
    fun put(key: String, bytes: ByteArray): Boolean {
        if (!isSafeKey(key) || bytes.isEmpty()) return false
        val prefix = key.substringBefore('/')
        val prefixGen: Long
        val fullGen: Long
        val removalsBefore: Long
        val parentsToPrune = ArrayList<File>()
        synchronized(this) {
            if (bytes.size > limitBytes) return false
            // Loading clears away unfinished files, so it has to come before this one is begun.
            ensureLoaded(parentsToPrune, keepKey = key)
            prefixGen = prefixClearGen[prefix] ?: 0L
            fullGen = fullClearGen
            removalsBefore = removals
            writers++
        }
        return try {
            pruneParents(parentsToPrune)
            write(key, bytes) {
                if ((removedAt[key] ?: 0L) > removalsBefore) return@write false
                if (key in savedKeys() || arriving.any { key in it }) return@write true
                (prefixClearGen[prefix] ?: 0L) == prefixGen && fullClearGen == fullGen
            }
        } finally {
            synchronized(this) { if (--writers == 0) removedAt.clear() }
        }
    }

    /** [wanted] is asked with the lock held, before renaming the temporary file into place. */
    private fun write(key: String, bytes: ByteArray, wanted: () -> Boolean): Boolean {
        val file = File(dir, key)
        var temp: File? = null
        val parentsToPrune = ArrayList<File>()
        var stored = false
        try {
            temp = tempFileIn(file.parentFile)
            temp.writeBytes(bytes)
            synchronized(this) {
                val actualLen = temp.length()
                if (!wanted()) {
                    // Unwanted write never overwrites the live file; temp is removed in finally.
                } else if (actualLen <= 0L) {
                    // File vanished or was truncated externally before index update; drop stale metadata.
                    ensureLoaded(parentsToPrune)
                    metaByKey.remove(key)?.let {
                        total = (total - it.size).coerceAtLeast(0L)
                        unlinkUnderLock(file, parentsToPrune)
                    }
                    lru.remove(key)
                } else if (actualLen > limitBytes) {
                    // Budget shrank while temp was written: drop oversized tile and any prior entry so total <= limitBytes.
                    ensureLoaded(parentsToPrune)
                    metaByKey.remove(key)?.let {
                        total = (total - it.size).coerceAtLeast(0L)
                        unlinkUnderLock(file, parentsToPrune)
                    }
                    lru.remove(key)
                } else {
                    ensureLoaded(parentsToPrune, keepKey = key)
                    val existed = key in metaByKey
                    file.parentFile?.mkdirs()
                    if (temp.renameTo(file)) {
                        temp = null
                        metaByKey.remove(key)?.let { total = (total - it.size).coerceAtLeast(0L) }
                        lru.remove(key)
                        metaByKey[key] = Meta(actualLen, clock())
                        lru[key] = true
                        total += actualLen
                        val allowOverLimit = existed && key in savedKeys()
                        evictToLimit(keepKey = key, allowOverLimit = allowOverLimit, parentsToPrune = parentsToPrune)
                        stored = key in metaByKey
                    }
                }
            }
        } catch (_: IOException) {
            // Storage-full or transient write failure leaves cache state intact.
        } finally {
            val leftover = temp
            if (leftover != null) {
                leftover.delete()
                pruneEmptyParents(file.parentFile)
            }
        }
        pruneParents(parentsToPrune)
        return stored
    }

    /** Another tile being removed can take the still empty folder with it. */
    private fun tempFileIn(folder: File?): File {
        repeat(TEMP_FILE_TRIES - 1) {
            folder?.mkdirs()
            try {
                return File.createTempFile("tile", ".tmp", folder)
            } catch (_: IOException) {
                // Once more, with the folder made again.
            }
        }
        folder?.mkdirs()
        return File.createTempFile("tile", ".tmp", folder)
    }

    /** Removes specific tile keys from disk and index, returning the number of tiles deleted. */
    fun remove(keys: Collection<String>): Int = removeKeys(keys, spareProtected = false)

    /** Removes specific tile keys unless they belong to a saved or currently arriving area. */
    fun removeUnsaved(keys: Collection<String>): Int = removeKeys(keys, spareProtected = true)

    private fun removeKeys(keys: Collection<String>, spareProtected: Boolean): Int {
        if (keys.isEmpty()) return 0
        val parentsToPrune = ArrayList<File>()
        var removed = 0
        synchronized(this) {
            removals++
            ensureLoaded(parentsToPrune)
            val savedKeys = if (spareProtected) savedKeys() else emptySet()
            for (key in keys) {
                if (!isSafeKey(key)) continue
                if (spareProtected && (key in savedKeys || arriving.any { area -> key in area })) continue
                if (writers > 0) removedAt[key] = removals
                val meta = metaByKey.remove(key) ?: continue
                lru.remove(key)
                total = (total - meta.size).coerceAtLeast(0L)
                unlinkUnderLock(File(dir, key), parentsToPrune)
                removed++
            }
        }
        pruneParents(parentsToPrune)
        return removed
    }

    /** Removes the cached tiles whose top-level prefix is in [prefixes], except those of saved or arriving areas. */
    fun clearPrefixes(prefixes: Set<String>): Int =
        if (prefixes.isEmpty()) 0 else clearUnsaved(prefixes)

    private fun clearUnsaved(prefixes: Set<String>?): Int {
        val parentsToPrune = ArrayList<File>()
        var removed = 0
        synchronized(this) {
            if (prefixes != null) {
                for (p in prefixes) prefixClearGen[p] = (prefixClearGen[p] ?: 0L) + 1L
            } else {
                fullClearGen++
            }
            ensureLoaded(parentsToPrune)
            val savedKeys = savedKeys()
            val it = metaByKey.entries.iterator()
            while (it.hasNext()) {
                val (key, meta) = it.next()
                val protected = key in savedKeys || arriving.any { area -> key in area }
                if (!protected && (prefixes == null || key.substringBefore('/') in prefixes)) {
                    lru.remove(key)
                    total = (total - meta.size).coerceAtLeast(0L)
                    unlinkUnderLock(File(dir, key), parentsToPrune)
                    it.remove()
                    removed++
                }
            }
        }
        pruneParents(parentsToPrune)
        return removed
    }

    /** Removes everything except the tiles of saved or arriving areas. */
    fun clear() {
        val everything = synchronized(this) {
            (savedKeys().isEmpty() && arriving.isEmpty()).also {
                if (it) {
                    fullClearGen++
                    dir.deleteRecursively()
                    metaByKey.clear()
                    lru.clear()
                    total = 0
                    loaded = true
                }
            }
        }
        if (!everything) clearUnsaved(null)
    }

    private fun savedKeys(): Set<String> = saved ?: initiallySaved().also { saved = it }

    private fun evictToLimit(
        keepKey: String?,
        allowOverLimit: Boolean = false,
        parentsToPrune: MutableList<File>,
    ) {
        if (total <= limitBytes) return
        val savedKeys = savedKeys()
        evictToLimit(parentsToPrune) { it == keepKey || it in savedKeys || arriving.any { area -> it in area } }
        // Only saved/arriving tiles are left; reject a new tile that cannot fit while sparing in-place refreshes of cached saved tiles.
        if (!allowOverLimit) evictToLimit(parentsToPrune) { it != keepKey }
    }

    private inline fun evictToLimit(parentsToPrune: MutableList<File>, spare: (String) -> Boolean) {
        val oldest = lru.entries.iterator()
        while (total > limitBytes && oldest.hasNext()) {
            val staleKey = oldest.next().key
            if (spare(staleKey)) continue
            val meta = metaByKey.remove(staleKey)
            oldest.remove()
            if (meta != null) {
                unlinkUnderLock(File(dir, staleKey), parentsToPrune)
                total = (total - meta.size).coerceAtLeast(0L)
            }
        }
    }

    private fun unlinkUnderLock(file: File, parentsToPrune: MutableList<File>) {
        file.delete()
        file.parentFile?.let { parentsToPrune += it }
    }

    private fun pruneParents(parents: List<File>) {
        for (parent in parents) {
            pruneEmptyParents(parent)
        }
    }

    private fun pruneEmptyParents(start: File?) {
        var cur = start
        while (cur != null && cur != dir) {
            if (!cur.delete()) break
            cur = cur.parentFile
        }
    }

    private fun ensureLoaded(parentsToPrune: MutableList<File>, keepKey: String? = null) {
        if (loaded) return
        loaded = true
        if (!dir.exists()) return
        val entries = ArrayList<Triple<String, Long, Long>>()
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val len = f.length()
            if (f.name.endsWith(".tmp") || len <= 0L) {
                unlinkUnderLock(f, parentsToPrune)
            } else {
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
        if (total > limitBytes) {
            evictToLimit(
                keepKey = keepKey,
                allowOverLimit = keepKey != null && keepKey in savedKeys(),
                parentsToPrune = parentsToPrune,
            )
        }
    }

    private fun isSafeKey(key: String): Boolean {
        if (key.isEmpty() || key.startsWith('/') || key.startsWith('\\') || '\u0000' in key) return false
        return key.split('/', '\\').none { it == ".." || it == "." || it.isEmpty() }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 100L * 1024 * 1024
        private const val TEMP_FILE_TRIES = 5
    }
}
