package io.github.brunoalumn.pinpoint.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.altitude.AltitudeConverter
import android.os.Build
import androidx.core.graphics.get
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProfileBuilder
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.math.min

/** Decoded Terrarium elevation grid (abstracted for fast JVM unit testing). */
internal interface ElevationTile {
    val width: Int
    val height: Int
    fun heightAt(x: Int, y: Int): Double
}

private class BitmapElevationTile(private val bitmap: Bitmap) : ElevationTile {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height
    override fun heightAt(x: Int, y: Int): Double {
        val c = bitmap[x, y]
        return ((c shr 16 and 0xFF) * 256 + (c shr 8 and 0xFF) + (c and 0xFF) / 256.0) - 32768
    }
}

/** Ground height from the open Terrarium elevation tiles, for the automatic altitude setting. */
class Elevation internal constructor(
    private val context: Context?,
    private val disk: DiskTileCache,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val fetchTile: suspend (String) -> ByteArray = { Http.getCancellable(it) },
    private val decodeTile: (ByteArray) -> ElevationTile? = ::decodeBitmapTile,
) {
    constructor(context: Context, disk: DiskTileCache) : this(
        context = context,
        disk = disk,
        dispatcher = Dispatchers.IO,
    )

    private val decodedLock = Any()
    private val decoded = object : LinkedHashMap<String, ElevationTile>(MAX_DECODED_TILES + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ElevationTile>?): Boolean =
            size > MAX_DECODED_TILES
    }
    private val tileLocks = ConcurrentHashMap<String, Mutex>()
    private val converter by lazy {
        if (Build.VERSION.SDK_INT >= 34) AltitudeConverter() else null
    }

    /** Clears in-memory decoded elevation tiles (e.g. after clearing the Elevation disk cache). */
    fun clearMemory() {
        synchronized(decodedLock) { decoded.clear() }
    }

    /**
     * How far sea level lies above the WGS84 ellipsoid here. GPS altitudes are measured from the
     * ellipsoid while maps and GPX files use sea level; the two differ by up to 100 m.
     */
    suspend fun geoidOffset(p: LatLng): Double = withContext(dispatcher) {
        val ctx = context ?: return@withContext 0.0
        if (Build.VERSION.SDK_INT < 34) return@withContext 0.0
        val activeConverter = converter ?: return@withContext 0.0
        val probe = Location("").apply {
            latitude = p.lat
            longitude = p.lng
            altitude = 0.0
            verticalAccuracyMeters = 1f
        }
        try {
            activeConverter.addMslAltitudeToLocation(ctx, probe)
            if (probe.hasMslAltitude()) -probe.mslAltitudeMeters else 0.0
        } catch (_: IOException) {
            0.0
        } catch (_: IllegalArgumentException) {
            0.0
        }
    }

    /** Metres above sea level, or null when the tile cannot be fetched. */
    suspend fun at(p: LatLng): Double? = withContext(dispatcher) {
        val coord = tileCoord(p)
        val tile = getOrLoadTile(coord.key, coord.tx, coord.ty) ?: return@withContext null
        sample(tile, coord.fx, coord.fy)
    }

    /**
     * Populates ground elevation along [path] using cached Terrarium tiles when the path
     * does not already carry elevation data. Deduplicates unique tiles so offline or multi-point
     * routes fetch each tile at most once. Returns null if fewer than two samples succeed.
     */
    suspend fun enrichPath(
        path: List<RoutePoint>,
        maxSamples: Int = RouteProfileBuilder.DEFAULT_ELEVATION_SAMPLES,
    ): List<RoutePoint>? = withContext(dispatcher) {
        if (path.size < 2) return@withContext null
        if (RouteProfileBuilder.hasElevation(path)) return@withContext path
        val indices = RouteProfileBuilder.sampleIndices(path.size, maxSamples)
        val coordsByIndex = HashMap<Int, SampleCoord>(indices.size)
        val uniqueTiles = LinkedHashMap<String, Pair<Int, Int>>()
        for (idx in indices) {
            val coord = tileCoord(path[idx].latLng)
            coordsByIndex[idx] = coord
            uniqueTiles.putIfAbsent(coord.key, coord.tx to coord.ty)
        }

        // Fetch each unique Terrarium tile at most once, with bounded parallelism.
        val tileEntries = uniqueTiles.entries.toList()
        val fetched = ConcurrentHashMap<String, ElevationTile>(tileEntries.size)
        val cursor = AtomicInteger(0)
        val workers = min(ENRICH_CONCURRENCY, tileEntries.size.coerceAtLeast(1))
        coroutineScope {
            repeat(workers) {
                launch {
                    while (true) {
                        coroutineContext.ensureActive()
                        val i = cursor.getAndIncrement()
                        if (i >= tileEntries.size) break
                        val (key, xy) = tileEntries[i]
                        getOrLoadTile(key, xy.first, xy.second)?.let { fetched[key] = it }
                    }
                }
            }
        }

        val sampled = LinkedHashMap<Int, Double>(indices.size)
        for (idx in indices) {
            val coord = coordsByIndex[idx] ?: continue
            val tile = fetched[coord.key] ?: continue
            val ele = sample(tile, coord.fx, coord.fy)
            if (ele.isFinite()) sampled[idx] = ele
        }
        if (sampled.size < 2) null else RouteProfileBuilder.interpolateElevations(path, sampled)
    }

    private suspend fun getOrLoadTile(key: String, x: Int, y: Int): ElevationTile? {
        synchronized(decodedLock) { decoded[key] }?.let { return it }
        val lock = tileLocks.computeIfAbsent(key) { Mutex() }
        return try {
            lock.withLock {
                synchronized(decodedLock) { decoded[key] }?.let { return@withLock it }
                val loaded = load(key, x, y) ?: return@withLock null
                synchronized(decodedLock) { decoded[key] = loaded }
                loaded
            }
        } finally {
            if (!lock.isLocked) tileLocks.remove(key, lock)
        }
    }

    private suspend fun load(key: String, x: Int, y: Int): ElevationTile? {
        disk.get(key)?.bytes?.let { cached ->
            decodeTile(cached)?.let { return it }
        }
        val fresh = try {
            fetchTile("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$ZOOM/$x/$y.png")
        } catch (_: IOException) {
            return null
        }
        val tile = decodeTile(fresh) ?: return null
        disk.put(key, fresh)
        return tile
    }

    private data class SampleCoord(val key: String, val tx: Int, val ty: Int, val fx: Double, val fy: Double)

    private fun tileCoord(p: LatLng): SampleCoord {
        val n = 1 shl ZOOM
        val fx = (Mercator.x(p.lng) * n).coerceIn(0.0, n - 1e-6)
        val fy = (Mercator.y(p.lat) * n).coerceIn(0.0, n - 1e-6)
        val tx = fx.toInt()
        val ty = fy.toInt()
        return SampleCoord("elevation/$ZOOM/$tx/$ty", tx, ty, fx, fy)
    }

    private fun sample(tile: ElevationTile, fx: Double, fy: Double): Double {
        // Bilinear between pixel centers, so a walk uphill climbs instead of stepping.
        val px = ((fx - fx.toInt()) * tile.width - 0.5).coerceIn(0.0, (tile.width - 1).coerceAtLeast(0).toDouble())
        val py = ((fy - fy.toInt()) * tile.height - 0.5).coerceIn(0.0, (tile.height - 1).coerceAtLeast(0).toDouble())
        val x0 = px.toInt()
        val y0 = py.toInt()
        val x1 = (x0 + 1).coerceAtMost(tile.width - 1)
        val y1 = (y0 + 1).coerceAtMost(tile.height - 1)
        val tx = px - x0
        val ty = py - y0
        val top = tile.heightAt(x0, y0) * (1 - tx) + tile.heightAt(x1, y0) * tx
        val bottom = tile.heightAt(x0, y1) * (1 - tx) + tile.heightAt(x1, y1) * tx
        val meters = top * (1 - ty) + bottom * ty
        // The data includes the sea floor; anyone out at sea is on the surface.
        return if (meters < -12) 0.0 else meters
    }

    private companion object {
        const val ZOOM = 12
        const val MAX_DECODED_TILES = 8
        const val ENRICH_CONCURRENCY = 3

        fun decodeBitmapTile(bytes: ByteArray): ElevationTile? =
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let(::BitmapElevationTile)
    }
}
