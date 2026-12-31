package io.github.brunoalumn.pinpoint.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.altitude.AltitudeConverter
import android.os.Build
import androidx.core.graphics.get
import io.github.brunoalumn.pinpoint.core.Geo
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
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
    private val fetchTile: suspend (String) -> ByteArray = {
        Http.get(it, timeoutMs = 10_000, maxBytes = MAX_TILE_BYTES, maxAttempts = 2)
    },
    private val decodeTile: (ByteArray) -> ElevationTile? = ::decodeBitmapTile,
) {
    constructor(context: Context, disk: DiskTileCache) : this(
        context = context,
        disk = disk,
        dispatcher = Dispatchers.IO,
    )

    private val decodedLock = Any()
    private val clearGen = AtomicLong(0L)
    private val decoded = object : LinkedHashMap<String, ElevationTile>(MAX_DECODED_TILES + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ElevationTile>?): Boolean =
            size > MAX_DECODED_TILES
    }
    /** Fixed-size lock stripes eliminate check-then-act eviction races while keeping memory strictly bounded. */
    private val lockStripes = Array(LOCK_STRIPES) { Mutex() }
    private val converterMutex = Mutex()
    private val converter by lazy {
        if (Build.VERSION.SDK_INT >= 34) AltitudeConverter() else null
    }

    /** Clears in-memory decoded elevation tiles (e.g. after clearing the Elevation disk cache). */
    fun clearMemory() {
        synchronized(decodedLock) {
            clearGen.incrementAndGet()
            decoded.clear()
        }
    }

    /**
     * How far sea level lies above the WGS84 ellipsoid here. GPS altitudes are measured from the
     * ellipsoid while maps and GPX files use sea level; the two differ by up to 100 m.
     */
    suspend fun geoidOffset(p: LatLng): Double = withContext(dispatcher) {
        if (!Geo.isValid(p.lat, p.lng)) return@withContext 0.0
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
            converterMutex.withLock {
                activeConverter.addMslAltitudeToLocation(ctx, probe)
            }
            if (probe.hasMslAltitude()) -probe.mslAltitudeMeters else 0.0
        } catch (_: IOException) {
            0.0
        } catch (_: IllegalArgumentException) {
            0.0
        }
    }

    /** Metres above sea level, or null when the tile cannot be fetched. */
    suspend fun at(p: LatLng): Double? = withContext(dispatcher) {
        if (!Geo.isValid(p.lat, p.lng)) return@withContext null
        val coord = tileCoord(p)
        val tile = getOrLoadTile(coord.key, coord.tx, coord.ty) ?: return@withContext null
        sample(tile, coord.fx, coord.fy).takeIf { it.isFinite() }?.let { surface(it, p) }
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
        val tileSamples = LinkedHashMap<String, Pair<Pair<Int, Int>, MutableList<Pair<Int, SampleCoord>>>>()
        var validCount = 0
        for (idx in indices) {
            val pt = path[idx].latLng
            if (!Geo.isValid(pt.lat, pt.lng)) continue
            validCount++
            val coord = tileCoord(pt)
            val bucket = tileSamples.getOrPut(coord.key) { (coord.tx to coord.ty) to ArrayList(4) }
            bucket.second += idx to coord
        }
        if (validCount < 2) return@withContext null

        // Sample heights as each tile loads instead of holding every decoded tile bitmap alive concurrently.
        val tileEntries = tileSamples.entries.toList()
        val sampledMap = ConcurrentHashMap<Int, Double>(validCount)
        val offline = AtomicBoolean(false)
        val cursor = AtomicInteger(0)
        val workers = min(ENRICH_CONCURRENCY, tileEntries.size.coerceAtLeast(1))
        coroutineScope {
            repeat(workers) {
                launch {
                    while (true) {
                        coroutineContext.ensureActive()
                        val i = cursor.getAndIncrement()
                        if (i >= tileEntries.size) break
                        val (key, pair) = tileEntries[i]
                        val (xy, points) = pair
                        val tile = getOrLoadTile(key, xy.first, xy.second, offline) ?: continue
                        for ((idx, coord) in points) {
                            val ele = sample(tile, coord.fx, coord.fy)
                            if (ele.isFinite()) sampledMap[idx] = surface(ele, path[idx].latLng)
                        }
                    }
                }
            }
        }

        val sampled = LinkedHashMap<Int, Double>(sampledMap.size)
        for (idx in indices) {
            sampledMap[idx]?.let { sampled[idx] = it }
        }
        if (sampled.size < 2) null else RouteProfileBuilder.interpolateElevations(path, sampled)
    }

    private suspend fun getOrLoadTile(key: String, x: Int, y: Int, offline: AtomicBoolean? = null): ElevationTile? {
        synchronized(decodedLock) { decoded[key] }?.let { return it }
        val lock = lockStripes[(key.hashCode() and Int.MAX_VALUE) % LOCK_STRIPES]
        return lock.withLock {
            synchronized(decodedLock) { decoded[key] }?.let { return@withLock it }
            val gen = clearGen.get()
            val loaded = load(key, x, y, gen, offline) ?: return@withLock null
            synchronized(decodedLock) {
                if (clearGen.get() == gen) decoded[key] = loaded
            }
            loaded
        }
    }

    private suspend fun load(
        key: String,
        x: Int,
        y: Int,
        gen: Long,
        offline: AtomicBoolean? = null,
    ): ElevationTile? {
        disk.get(key)?.bytes?.let { cached ->
            decodeTile(cached)?.let { return it }
            // Evict corrupt cached PNGs so offline lookups do not repeatedly fail decoding the same file.
            disk.remove(listOf(key))
        }
        if (offline?.get() == true) return null
        val fresh = try {
            fetchTile("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$ZOOM/$x/$y.png")
        } catch (_: UnknownHostException) {
            offline?.set(true)
            return null
        } catch (_: NoRouteToHostException) {
            offline?.set(true)
            return null
        } catch (_: IOException) {
            coroutineContext.ensureActive()
            return null
        }
        val tile = decodeTile(fresh) ?: return null
        if (clearGen.get() == gen) disk.put(key, fresh)
        return tile
    }

    internal data class SampleCoord(val key: String, val tx: Int, val ty: Int, val fx: Double, val fy: Double)

    internal fun tileCoord(p: LatLng): SampleCoord {
        val n = 1 shl ZOOM
        val fx = (Mercator.x(p.lng) * n).coerceIn(0.0, n - 1e-6)
        val fy = (Mercator.y(p.lat) * n).coerceIn(0.0, n - 1e-6)
        val tx = fx.toInt()
        val ty = fy.toInt()
        return SampleCoord("elevation/$ZOOM/$tx/$ty", tx, ty, fx, fy)
    }

    private fun sample(tile: ElevationTile, fx: Double, fy: Double): Double {
        if (tile.width <= 0 || tile.height <= 0) return Double.NaN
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
        return top * (1 - ty) + bottom * ty
    }

    internal companion object {
        /** Land far below sea level, and the level of the lake in it, if there is one. */
        private class Basin(val south: Double, val north: Double, val west: Double, val east: Double, val lowest: Double) {
            operator fun contains(p: LatLng) = p.lat in south..north && p.lng in west..east
        }

        private val BASINS = listOf(
            Basin(30.4, 33.1, 35.3, 35.75, -440.0), // Dead Sea, Jordan valley and Sea of Galilee
            Basin(35.0, 37.0, -117.6, -116.0, -90.0), // Death Valley
            Basin(32.4, 34.0, -116.5, -115.0, -90.0), // Salton Sea and Imperial Valley
            Basin(43.2, 43.8, 51.5, 52.3, -135.0), // Karagiye, beside the Caspian Sea
            Basin(36.3, 49.0, 46.0, 55.5, -29.0), // Caspian Sea and its shores
            Basin(28.4, 30.6, 26.0, 29.4, -135.0), // Qattara and Siwa
            Basin(42.2, 43.4, 87.8, 90.6, -156.0), // Turpan
            Basin(11.59, 11.8, 42.2, 42.5, -157.0), // Lake Assal
            Basin(13.1, 14.7, 39.9, 40.7, -130.0), // Danakil
            Basin(13.1, 13.5, 40.7, 41.05, -115.0), // Lake Afrera
            Basin(-29.6, -27.7, 136.5, 138.2, -16.0), // Lake Eyre
            Basin(33.4, 34.8, 5.7, 7.9, -42.0), // Chott Melrhir
            Basin(-49.8, -49.2, -68.8, -68.0, -107.0), // Laguna del Carbón
        )

        /** The data includes the sea floor; anyone out at sea is on the surface. */
        internal fun surface(meters: Double, p: LatLng): Double {
            if (meters >= -12) return meters
            val basin = BASINS.firstOrNull { p in it } ?: return 0.0
            return meters.coerceAtLeast(basin.lowest)
        }

        const val ZOOM = 12
        const val MAX_DECODED_TILES = 8
        const val LOCK_STRIPES = 64
        const val ENRICH_CONCURRENCY = 3
        const val MAX_TILE_BYTES = 2 * 1024 * 1024
        const val MAX_TILE_DIM = 1024

        internal fun isValidTileDimensions(width: Int, height: Int): Boolean =
            width in 1..MAX_TILE_DIM && height in 1..MAX_TILE_DIM

        fun decodeBitmapTile(bytes: ByteArray): ElevationTile? {
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (!isValidTileDimensions(bounds.outWidth, bounds.outHeight)) return null
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let(::BitmapElevationTile)
        }
    }
}
