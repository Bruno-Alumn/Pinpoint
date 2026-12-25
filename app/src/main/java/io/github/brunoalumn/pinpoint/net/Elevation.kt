package io.github.brunoalumn.pinpoint.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.util.LruCache
import androidx.core.graphics.get
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Mercator
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProfileBuilder
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** Ground height from the open Terrarium elevation tiles, for the automatic altitude setting. */
class Elevation(private val context: Context, private val disk: DiskTileCache) {
    private val decoded = LruCache<String, Bitmap>(4)
    private val converter by lazy {
        if (Build.VERSION.SDK_INT >= 34) AltitudeConverter() else null
    }

    /**
     * How far sea level lies above the WGS84 ellipsoid here. GPS altitudes are measured from the
     * ellipsoid while maps and GPX files use sea level; the two differ by up to 100 m.
     */
    suspend fun geoidOffset(p: LatLng): Double = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 34) return@withContext 0.0
        val activeConverter = converter ?: return@withContext 0.0
        val probe = Location("").apply {
            latitude = p.lat
            longitude = p.lng
            altitude = 0.0
            verticalAccuracyMeters = 1f
        }
        try {
            activeConverter.addMslAltitudeToLocation(context, probe)
            if (probe.hasMslAltitude()) -probe.mslAltitudeMeters else 0.0
        } catch (_: IOException) {
            0.0
        } catch (_: IllegalArgumentException) {
            0.0
        }
    }

    /** Metres above sea level, or null when the tile cannot be fetched. */
    suspend fun at(p: LatLng): Double? = withContext(Dispatchers.IO) {
        val n = 1 shl ZOOM
        val fx = (Mercator.x(p.lng) * n).coerceIn(0.0, n - 1e-6)
        val fy = (Mercator.y(p.lat) * n).coerceIn(0.0, n - 1e-6)
        val key = "elevation/$ZOOM/${fx.toInt()}/${fy.toInt()}"
        val tile = decoded.get(key) ?: load(key, fx.toInt(), fy.toInt())?.also { decoded.put(key, it) }
            ?: return@withContext null

        // Bilinear between pixel centers, so a walk uphill climbs instead of stepping.
        val px = ((fx - fx.toInt()) * tile.width - 0.5).coerceIn(0.0, tile.width - 1.0)
        val py = ((fy - fy.toInt()) * tile.height - 0.5).coerceIn(0.0, tile.height - 1.0)
        val x0 = px.toInt()
        val y0 = py.toInt()
        val x1 = (x0 + 1).coerceAtMost(tile.width - 1)
        val y1 = (y0 + 1).coerceAtMost(tile.height - 1)
        val tx = px - x0
        val ty = py - y0
        val top = height(tile, x0, y0) * (1 - tx) + height(tile, x1, y0) * tx
        val bottom = height(tile, x0, y1) * (1 - tx) + height(tile, x1, y1) * tx
        val meters = top * (1 - ty) + bottom * ty
        // The data includes the sea floor; anyone out at sea is on the surface.
        if (meters < -12) 0.0 else meters
    }

    /**
     * Populates ground elevation along [path] using cached Terrarium tiles when the path
     * does not already carry elevation data. Returns null if fewer than two samples succeed.
     */
    suspend fun enrichPath(
        path: List<RoutePoint>,
        maxSamples: Int = RouteProfileBuilder.DEFAULT_ELEVATION_SAMPLES,
    ): List<RoutePoint>? = withContext(Dispatchers.IO) {
        if (path.size < 2) return@withContext null
        if (RouteProfileBuilder.hasElevation(path)) return@withContext path
        val indices = RouteProfileBuilder.sampleIndices(path.size, maxSamples)
        val sampled = LinkedHashMap<Int, Double>(indices.size)
        for (idx in indices) {
            coroutineContext.ensureActive()
            val ele = at(path[idx].latLng)
            if (ele != null && ele.isFinite()) sampled[idx] = ele
        }
        if (sampled.size < 2) null else RouteProfileBuilder.interpolateElevations(path, sampled)
    }

    private suspend fun load(key: String, x: Int, y: Int): Bitmap? {
        disk.get(key)?.bytes?.let { cached ->
            BitmapFactory.decodeByteArray(cached, 0, cached.size)?.let { return it }
        }
        val fresh = try {
            Http.get("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$ZOOM/$x/$y.png")
        } catch (_: IOException) {
            return null
        }
        val bitmap = BitmapFactory.decodeByteArray(fresh, 0, fresh.size) ?: return null
        disk.put(key, fresh)
        return bitmap
    }

    private fun height(tile: Bitmap, x: Int, y: Int): Double {
        val c = tile[x, y]
        return ((c shr 16 and 0xFF) * 256 + (c shr 8 and 0xFF) + (c and 0xFF) / 256.0) - 32768
    }

    private companion object {
        const val ZOOM = 12
    }
}
