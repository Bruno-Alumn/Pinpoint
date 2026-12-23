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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class TileKey(val source: TileSource, val z: Int, val x: Int, val y: Int) {
    val path: String get() = "${source.id}/$z/$x/$y"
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
    private val jobs = HashMap<TileKey, Job>()
    private val missing = HashSet<TileKey>()

    /** Goes up whenever a tile arrives, so a draw that reads it runs again. */
    var arrivals by mutableIntStateOf(0)
        private set

    /** True while tiles are needed and the network is not delivering them. */
    var offline by mutableStateOf(false)
        private set

    fun peek(key: TileKey): Tile? = memory.get(key)

    /** Declares the tiles on screen, most wanted first. Work on anything else is dropped. */
    fun want(keys: List<TileKey>) {
        val wanted = keys.toHashSet()
        jobs.entries.removeAll { (key, job) -> (key !in wanted).also { if (it) job.cancel() } }
        for (key in keys) {
            if (key in jobs || key in missing || memory.get(key) != null) continue
            jobs[key] = scope.launch { load(key) }
        }
        if (jobs.isEmpty()) offline = false
    }

    private suspend fun load(key: TileKey) {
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
