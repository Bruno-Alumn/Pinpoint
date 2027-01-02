package io.github.brunoalumn.pinpoint.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.net.Http
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

data class TileKey(val source: TileSource, val z: Int, val x: Int, val y: Int) {
    val path: String get() = "${source.id}/$z/$x/$y"

    /** The tile to ask the server for, which is a wider one when zoomed in beyond what it has. */
    val data: TileKey
        get() {
            val up = z - source.deepest
            return if (up <= 0) this else TileKey(source, source.deepest, x shr up, y shr up)
        }
}

class Tile(val bitmap: Bitmap, val arrivedAt: Long)

private sealed interface ShapeResult {
    data class Found(val tile: VectorTile) : ShapeResult
    data object NotFound : ShapeResult
    data object Failed : ShapeResult
}

internal sealed interface TileRetryAction {
    data object MarkMissing : TileRetryAction
    data object GiveUp : TileRetryAction
    data class Retry(val delayMs: Long) : TileRetryAction
}

/**
 * Finds tiles in memory, then on disk, then on the network. All state lives on the main thread;
 * only the blocking work leaves it.
 */
class TileLoader(
    private val disk: DiskTileCache,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val diskWork: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(4),
    private val netWork: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(6),
    private val paintWork: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(3),
    private val fetchBytes: suspend (TileKey) -> ByteArray = { key ->
        Http.getCancellable(key.source.url(key.z, key.x, key.y), timeoutMs = 12_000)
    },
    private val paintTile: (Palette, VectorTile, TileKey) -> Bitmap? = { palette, tile, key ->
        MapPainter(palette, tile, key).paint()
    },
    private val decodeBitmap: (ByteArray) -> Bitmap? = { bytes ->
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    },
) {
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)

    private val memory = object : LruCache<TileKey, Tile>(memoryBudgetKb()) {
        override fun sizeOf(key: TileKey, value: Tile) = value.bitmap.allocationByteCount / 1024 + 1
    }
    private val jobs = HashMap<TileKey, Job>()

    /** Decoded shapes, by path because the light and the dark map are painted from the same ones. */
    private val shapes = object : LruCache<String, VectorTile>(24 * 1024) {
        override fun sizeOf(key: String, value: VectorTile) = value.weightKb
    }
    private val flights = HashMap<String, Deferred<ShapeResult>>()
    private val refreshes = HashMap<String, Job>()
    private val missing = MissingTileCache()
    private var lastWanted: List<TileKey> = emptyList()
    /** [lastWanted], and the wider tiles to show in place of those that do not exist. */
    private var needed: List<TileKey> = emptyList()
    private val largestKb = HashMap<TileSource, Int>()

    /** Goes up whenever a tile arrives, so a draw that reads it runs again. */
    var arrivals by mutableIntStateOf(0)
        private set

    /** True while tiles are needed and the network is not delivering them. */
    var offline by mutableStateOf(false)
        private set

    fun peek(key: TileKey): Tile? = memory.get(key)

    /** The shapes behind a tile, or behind the nearest wider one that is in, for its names. */
    fun shapesNear(key: TileKey): Pair<TileKey, VectorTile>? {
        var at = key.data
        for (up in 0..4) {
            shapes.get(at.path)?.let { return at to it }
            if (at.z == 0) break
            at = TileKey(at.source, at.z - 1, at.x shr 1, at.y shr 1)
        }
        return null
    }

    /** Refreshes map state after offline tiles are written directly to disk. */
    fun onDiskUpdated(evictMemory: Boolean = false) {
        val toCancel = ArrayList<Job>(jobs.size + flights.size).apply {
            addAll(jobs.values)
            addAll(flights.values)
        }
        jobs.clear()
        flights.clear()
        // Cancel only after clearing maps so synchronous Main.immediate finally blocks cannot race.
        toCancel.forEach { it.cancel() }
        if (evictMemory) {
            memory.evictAll()
            shapes.evictAll()
        }
        missing.clear()
        offline = false
        arrivals++
        if (lastWanted.isNotEmpty()) want(lastWanted)
    }

    /** Cancels sleeping retry timers, clears cached 404s, and immediately retries the currently visible tiles. */
    fun retryNow() {
        val toCancel = ArrayList<Job>(jobs.size + flights.size).apply {
            addAll(jobs.values)
            addAll(flights.values)
        }
        jobs.clear()
        flights.clear()
        // Cancel only after clearing maps so synchronous Main.immediate finally blocks cannot race.
        toCancel.forEach { it.cancel() }
        missing.clear()
        offline = false
        arrivals++
        if (lastWanted.isNotEmpty()) want(lastWanted)
    }

    /** For when the map comes back into view. It asks for tiles only when it moves, and some may have been let go. */
    fun refill() {
        if (offline) retryNow() else if (lastWanted.isNotEmpty()) want(lastWanted)
    }

    /** Clears in-memory tiles, decoded shapes, missing markers and in-flight work. */
    fun clearCache() {
        val toCancel = ArrayList<Job>(jobs.size + flights.size + refreshes.size).apply {
            addAll(jobs.values)
            addAll(flights.values)
            addAll(refreshes.values)
        }
        jobs.clear()
        flights.clear()
        refreshes.clear()
        // Cancel only after clearing maps: on Main.immediate, cancel() can synchronously run finally blocks.
        toCancel.forEach { it.cancel() }
        memory.evictAll()
        shapes.evictAll()
        missing.clear()
        offline = false
        arrivals++
    }

    /** Declares the tiles on screen, most wanted first. Work on anything else is dropped. */
    fun want(keys: List<TileKey>) {
        lastWanted = keys
        needed = withStandIns(keys)
        makeRoom()
        val wanted = needed.toHashSet()
        val data = needed.mapTo(HashSet()) { it.data.path }
        val toCancel = ArrayList<Job>()
        jobs.entries.removeAll { (key, job) -> (key !in wanted).also { if (it) toCancel += job } }
        flights.entries.removeAll { (path, flight) -> (path !in data).also { if (it) toCancel += flight } }
        refreshes.entries.removeAll { (path, job) -> (path !in data).also { if (it) toCancel += job } }
        // Cancel only after map iteration completes so synchronous finally blocks cannot trigger CME.
        toCancel.forEach { it.cancel() }
        for (key in needed) {
            if (key in jobs || key in missing || memory.get(key) != null) continue
            var job: Job? = null
            job = scope.launch {
                try {
                    load(key)
                } finally {
                    if (jobs[key] === job) jobs.remove(key)
                }
            }
            if (job.isActive) jobs[key] = job
        }
        if (jobs.isEmpty()) offline = false
    }

    /** Remote places have no close-up pictures, so the closest there are get enlarged instead. */
    private fun withStandIns(keys: List<TileKey>): List<TileKey> {
        val all = LinkedHashSet(keys)
        for (key in keys) {
            if (key.source.palette != null) continue
            var at = key
            var up = 0
            while (at in missing && at.z > 0 && up++ < STAND_IN_LEVELS) at = TileKey(at.source, at.z - 1, at.x shr 1, at.y shr 1)
            all += at
        }
        return all.toList()
    }

    private suspend fun load(key: TileKey) {
        val palette = key.source.palette ?: return loadPicture(key)
        when (val result = shapesOf(key.data)) {
            is ShapeResult.Found -> withContext(paintWork) { paintTile(palette, result.tile, key) }?.let { deliver(key, it) }
            ShapeResult.NotFound -> missing.mark(key)
            ShapeResult.Failed -> Unit
        }
    }

    /** Several squares are painted from one tile when zoomed in, so they share its download. */
    private suspend fun shapesOf(data: TileKey): ShapeResult {
        shapes.get(data.path)?.let { return ShapeResult.Found(it) }
        val flight = flights.getOrPut(data.path) { scope.async { fetchShapes(data) } }
        return try {
            val result = flight.await()
            if (result is ShapeResult.Found) shapes.put(data.path, result.tile)
            result
        } finally {
            if (!flight.isActive && flights[data.path] === flight) flights.remove(data.path)
        }
    }

    private suspend fun fetchShapes(data: TileKey): ShapeResult {
        val saved = withContext(diskWork) {
            disk.get(data.path)?.let { e ->
                val decoded = decodeShapes(e.bytes)
                if (decoded != null) {
                    decoded to e.ageMs
                } else {
                    disk.remove(listOf(data.path))
                    null
                }
            }
        }
        if (saved != null) {
            // An old tile is good enough to look at while a newer one is stored for next time.
            if (saved.second >= FRESH_MS && data.path !in refreshes) {
                var job: Job? = null
                job = scope.launch {
                    try {
                        withContext(netWork) {
                            val bytes = fetchBytes(data)
                            if (decodeShapes(bytes) != null) disk.put(data.path, bytes)
                        }
                    } catch (_: IOException) {
                        // Next time, then.
                    } finally {
                        if (refreshes[data.path] === job) refreshes.remove(data.path)
                    }
                }
                if (job.isActive) refreshes[data.path] = job
            }
            return ShapeResult.Found(saved.first)
        }
        var attempt = 0
        var corruptAttempts = 0
        while (true) {
            try {
                val found = withContext(netWork) {
                    val bytes = fetchBytes(data)
                    decodeShapes(bytes)?.also { disk.put(data.path, bytes) }
                }
                if (found != null) {
                    offline = false
                    return ShapeResult.Found(found)
                }
                if (++corruptAttempts >= MAX_CORRUPT_RETRIES) return ShapeResult.Failed
                delay(RETRY_MS[attempt.coerceAtMost(RETRY_MS.lastIndex)])
            } catch (e: HttpStatusException) {
                when (val action = tileRetryAction(e.code, attempt, e.retryAfterMs)) {
                    TileRetryAction.MarkMissing -> return ShapeResult.NotFound
                    TileRetryAction.GiveUp -> return ShapeResult.Failed
                    is TileRetryAction.Retry -> {
                        if (e.code >= 500 || e.code == 408) offline = true
                        delay(action.delayMs)
                    }
                }
            } catch (_: IOException) {
                offline = true
                delay(RETRY_MS[attempt.coerceAtMost(RETRY_MS.lastIndex)])
            }
            attempt++
        }
    }

    private fun decodeShapes(bytes: ByteArray): VectorTile? = try {
        VectorTile.decode(bytes, nameLanguage(Locale.getDefault().language))
    } catch (_: IllegalArgumentException) {
        null
    }

    private suspend fun loadPicture(key: TileKey) {
        val saved = withContext(diskWork) {
            disk.get(key.path)?.let { e ->
                val decoded = decode(e.bytes)
                if (decoded != null) {
                    decoded to e.ageMs
                } else {
                    disk.remove(listOf(key.path))
                    null
                }
            }
        }
        if (saved != null) {
            deliver(key, saved.first)
            if (saved.second < FRESH_MS) return
        }
        var attempt = 0
        var corruptAttempts = 0
        while (true) {
            try {
                val bitmap = withContext(netWork) {
                    val bytes = fetchBytes(key)
                    decode(bytes)?.also { disk.put(key.path, bytes) }
                }
                if (bitmap != null) {
                    offline = false
                    deliver(key, bitmap)
                    break
                }
                if (saved != null || ++corruptAttempts >= MAX_CORRUPT_RETRIES) break
                delay(RETRY_MS[attempt.coerceAtMost(RETRY_MS.lastIndex)])
            } catch (e: HttpStatusException) {
                when (val action = tileRetryAction(e.code, attempt, e.retryAfterMs)) {
                    TileRetryAction.MarkMissing -> {
                        missing.mark(key)
                        want(lastWanted)
                        break
                    }
                    TileRetryAction.GiveUp -> break
                    is TileRetryAction.Retry -> {
                        // A stale tile on screen beats hammering a server that is not answering.
                        if (saved != null) break
                        if (e.code >= 500 || e.code == 408) offline = true
                        delay(action.delayMs)
                    }
                }
            } catch (_: IOException) {
                // A stale tile on screen beats hammering a server that is not answering.
                if (saved != null) break
                offline = true
                delay(RETRY_MS[attempt.coerceAtMost(RETRY_MS.lastIndex)])
            }
            attempt++
        }
    }

    private fun deliver(key: TileKey, bitmap: Bitmap) {
        bitmap.prepareToDraw()
        largestKb[key.source] = maxOf(largestKb[key.source] ?: 0, bitmap.allocationByteCount / 1024 + 1)
        makeRoom()
        memory.put(key, Tile(bitmap, System.nanoTime()))
        arrivals++
    }

    /** Tiles on screen that push each other out would leave holes, as nothing asks for them again. */
    private fun makeRoom() {
        val kb = memoryKb(memoryBudgetKb(), needed.sumOf { largestKb[it.source]?.toLong() ?: 0L })
        // Whatever stood in for them while they were loading goes first.
        for (key in needed) memory.get(key)
        if (kb != memory.maxSize()) memory.resize(kb)
    }

    private fun decode(bytes: ByteArray): Bitmap? = decodeBitmap(bytes)

    internal companion object {
        /** How much wider a tile may be that stands in for a missing one. */
        const val STAND_IN_LEVELS = 6
        const val FRESH_MS = 14L * 24 * 60 * 60 * 1000
        const val MAX_CORRUPT_RETRIES = 3
        const val MAX_RATE_LIMIT_MS = 60_000L
        val RETRY_MS = longArrayOf(2_000, 5_000, 12_000, 30_000)
        val RATE_LIMIT_RETRY_MS = longArrayOf(5_000, 12_000, 25_000, 60_000)

        /** Classifies an HTTP status (or null for IOException) into missing, permanent give-up, or bounded retry. */
        fun tileRetryAction(httpCode: Int?, attempt: Int, retryAfterMs: Long? = null): TileRetryAction {
            val safeAttempt = attempt.coerceAtLeast(0)
            if (httpCode == null) {
                return TileRetryAction.Retry(RETRY_MS[safeAttempt.coerceAtMost(RETRY_MS.lastIndex)])
            }
            return when {
                httpCode == 404 || httpCode == 410 -> TileRetryAction.MarkMissing
                httpCode == 429 -> {
                    val base = RATE_LIMIT_RETRY_MS[safeAttempt.coerceAtMost(RATE_LIMIT_RETRY_MS.lastIndex)]
                    val requested = retryAfterMs?.coerceAtLeast(0L) ?: 0L
                    TileRetryAction.Retry(maxOf(base, requested).coerceAtMost(MAX_RATE_LIMIT_MS))
                }
                httpCode in 400..499 && httpCode != 408 -> TileRetryAction.GiveUp
                else -> TileRetryAction.Retry(RETRY_MS[safeAttempt.coerceAtMost(RETRY_MS.lastIndex)])
            }
        }

        /** Room for the tiles on screen, which take up [wantedKb], whatever the usual [budgetKb] is. */
        fun memoryKb(budgetKb: Int, wantedKb: Long): Int =
            maxOf(budgetKb.toLong(), wantedKb).coerceAtMost(MAX_MEMORY_KB).toInt()

        private const val MAX_MEMORY_KB = 160L * 1024

        fun memoryBudgetKb() = (Runtime.getRuntime().maxMemory() / 1024 / 5).coerceAtMost(64 * 1024).toInt()
    }
}

/**
 * Bounded LRU + TTL cache for 404 tiles so multi-hour sessions never accumulate entries
 * indefinitely and transient server 404 responses recover automatically.
 */
internal class MissingTileCache(
    maxEntries: Int = MAX_MISSING,
    private val ttlMs: Long = MISSING_TTL_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val capacity = maxEntries.coerceAtLeast(1)
    private val entries = object : LinkedHashMap<TileKey, Long>(minOf(capacity, 64), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileKey, Long>): Boolean = size > capacity
    }

    fun mark(key: TileKey) {
        entries[key] = clockMs()
    }

    operator fun contains(key: TileKey): Boolean {
        val markedAt = entries[key] ?: return false
        if (clockMs() - markedAt >= ttlMs) {
            entries.remove(key)
            return false
        }
        return true
    }

    fun clear() {
        entries.clear()
    }

    val size: Int get() = entries.size

    companion object {
        const val MAX_MISSING = 512
        const val MISSING_TTL_MS = 10L * 60L * 1000L
    }
}
