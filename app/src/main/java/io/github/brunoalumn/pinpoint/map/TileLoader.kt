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
    private val flights = HashMap<String, Deferred<VectorTile?>>()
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

    /** Declares the tiles on screen, most wanted first. Work on anything else is dropped. */
    fun want(keys: List<TileKey>) {
        val wanted = keys.toHashSet()
        jobs.entries.removeAll { (key, job) -> (key !in wanted).also { if (it) job.cancel() } }
        val data = keys.mapTo(HashSet()) { it.data.path }
        flights.entries.removeAll { (path, flight) -> (path !in data).also { if (it) flight.cancel() } }
        for (key in keys) {
            if (key in jobs || key in missing || memory.get(key) != null) continue
            jobs[key] = scope.launch { load(key) }
        }
        if (jobs.isEmpty()) offline = false
    }

    private suspend fun load(key: TileKey) {
        val palette = key.source.palette ?: return loadPicture(key)
        val shapes = shapesOf(key.data)
        if (shapes == null) missing += key else deliver(key, withContext(paintWork) { MapPainter(palette, shapes, key).paint() })
        jobs.remove(key)
    }

    /** Several squares are painted from one tile when zoomed in, so they share its download. */
    private suspend fun shapesOf(data: TileKey): VectorTile? {
        shapes.get(data.path)?.let { return it }
        val flight = flights.getOrPut(data.path) { scope.async { fetchShapes(data) } }
        val found = flight.await()
        if (flights[data.path] === flight) flights.remove(data.path)
        if (found != null) shapes.put(data.path, found)
        return found
    }

    private suspend fun fetchShapes(data: TileKey): VectorTile? {
        val saved = withContext(diskWork) { disk.get(data.path)?.let { e -> decodeShapes(e.bytes)?.let { it to e.ageMs } } }
        if (saved != null) {
            // An old tile is good enough to look at while a newer one is stored for next time.
            if (saved.second >= FRESH_MS) scope.launch(netWork) {
                try {
                    val bytes = Http.getBlocking(data.source.url(data.z, data.x, data.y), timeoutMs = 12_000)
                    if (decodeShapes(bytes) != null) disk.put(data.path, bytes)
                } catch (_: IOException) {
                    // Next time, then.
                }
            }
            return saved.first
        }
        var attempt = 0
        while (true) {
            try {
                val found = withContext(netWork) {
                    val bytes = Http.getBlocking(data.source.url(data.z, data.x, data.y), timeoutMs = 12_000)
                    decodeShapes(bytes)?.also { disk.put(data.path, bytes) }
                }
                offline = false
                return found
            } catch (e: HttpStatusException) {
                if (e.code == 404) return null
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
            if (saved.second < FRESH_MS) {
                jobs.remove(key)
                return
            }
        }
        var attempt = 0
        while (true) {
            try {
                val bitmap = withContext(netWork) {
                    val bytes = Http.getBlocking(key.source.url(key.z, key.x, key.y), timeoutMs = 12_000)
                    decode(bytes)?.also { disk.put(key.path, bytes) }
                }
                offline = false
                if (bitmap != null) deliver(key, bitmap) else missing += key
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
        jobs.remove(key)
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

        fun memoryBudgetKb() = (Runtime.getRuntime().maxMemory() / 1024 / 5).coerceAtMost(80 * 1024).toInt()
    }
}
