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

/**
 * Finds tiles in memory, then on disk, then on the network. All state lives on the main thread;
 * only the blocking work leaves it.
 */
class TileLoader(private val disk: DiskTileCache) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val diskWork = Dispatchers.IO.limitedParallelism(4)
    private val netWork = Dispatchers.IO.limitedParallelism(6)

    private val memory = object : LruCache<TileKey, Tile>(memoryBudgetKb()) {
        override fun sizeOf(key: TileKey, value: Tile) = value.bitmap.allocationByteCount / 1024 + 1
    }
    private val paintWork = Dispatchers.Default.limitedParallelism(3)
    private val jobs = HashMap<TileKey, Job>()

    /** Decoded shapes, by path because the light and the dark map are painted from the same ones. */
    private val shapes = object : LruCache<String, VectorTile>(24 * 1024) {
        override fun sizeOf(key: String, value: VectorTile) = value.weightKb
    }
    private val flights = HashMap<String, Deferred<ShapeResult>>()
    private val refreshes = HashMap<String, Job>()
    private val missing = HashSet<TileKey>()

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
    fun onDiskUpdated() {
        missing.clear()
        offline = false
        arrivals++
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
        val wanted = keys.toHashSet()
        val data = keys.mapTo(HashSet()) { it.data.path }
        val toCancel = ArrayList<Job>()
        jobs.entries.removeAll { (key, job) -> (key !in wanted).also { if (it) toCancel += job } }
        flights.entries.removeAll { (path, flight) -> (path !in data).also { if (it) toCancel += flight } }
        refreshes.entries.removeAll { (path, job) -> (path !in data).also { if (it) toCancel += job } }
        // Cancel only after map iteration completes so synchronous finally blocks cannot trigger CME.
        toCancel.forEach { it.cancel() }
        for (key in keys) {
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

    private suspend fun load(key: TileKey) {
        val palette = key.source.palette ?: return loadPicture(key)
        when (val result = shapesOf(key.data)) {
            is ShapeResult.Found -> deliver(key, withContext(paintWork) { MapPainter(palette, result.tile, key).paint() })
            ShapeResult.NotFound -> missing += key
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
        val saved = withContext(diskWork) { disk.get(data.path)?.let { e -> decodeShapes(e.bytes)?.let { it to e.ageMs } } }
        if (saved != null) {
            // An old tile is good enough to look at while a newer one is stored for next time.
            if (saved.second >= FRESH_MS && data.path !in refreshes) {
                var job: Job? = null
                job = scope.launch {
                    try {
                        withContext(netWork) {
                            val bytes = Http.getCancellable(data.source.url(data.z, data.x, data.y), timeoutMs = 12_000)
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
        while (true) {
            try {
                val found = withContext(netWork) {
                    val bytes = Http.getCancellable(data.source.url(data.z, data.x, data.y), timeoutMs = 12_000)
                    decodeShapes(bytes)?.also { disk.put(data.path, bytes) }
                }
                offline = false
                return if (found != null) ShapeResult.Found(found) else ShapeResult.Failed
            } catch (e: HttpStatusException) {
                if (e.code == 404) return ShapeResult.NotFound
            } catch (_: IOException) {
                offline = true
            }
            delay(RETRY_MS[attempt.coerceAtMost(RETRY_MS.lastIndex)])
            attempt++
        }
    }

    private fun decodeShapes(bytes: ByteArray): VectorTile? = try {
        VectorTile.decode(bytes, Locale.getDefault().language)
    } catch (_: IllegalArgumentException) {
        null
    }

    private suspend fun loadPicture(key: TileKey) {
        val saved = withContext(diskWork) { disk.get(key.path)?.let { e -> decode(e.bytes)?.let { it to e.ageMs } } }
        if (saved != null) {
            deliver(key, saved.first)
            if (saved.second < FRESH_MS) return
        }
        var attempt = 0
        while (true) {
            try {
                val bitmap = withContext(netWork) {
                    val bytes = Http.getCancellable(key.source.url(key.z, key.x, key.y), timeoutMs = 12_000)
                    decode(bytes)?.also { disk.put(key.path, bytes) }
                }
                offline = false
                if (bitmap != null) deliver(key, bitmap)
                break
            } catch (e: HttpStatusException) {
                if (e.code == 404) {
                    missing += key
                    break
                }
            } catch (_: IOException) {
                offline = true
            }
            // A stale tile on screen beats hammering a server that is not answering.
            if (saved != null) break
            delay(RETRY_MS[attempt.coerceAtMost(RETRY_MS.lastIndex)])
            attempt++
        }
    }

    private fun deliver(key: TileKey, bitmap: Bitmap) {
        bitmap.prepareToDraw()
        memory.put(key, Tile(bitmap, System.nanoTime()))
        arrivals++
    }

    private fun decode(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    private companion object {
        const val FRESH_MS = 14L * 24 * 60 * 60 * 1000
        val RETRY_MS = longArrayOf(2_000, 5_000, 12_000, 30_000)

        fun memoryBudgetKb() = (Runtime.getRuntime().maxMemory() / 1024 / 5).coerceAtMost(64 * 1024).toInt()
    }
}
