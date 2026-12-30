package io.github.brunoalumn.pinpoint.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
@Serializable
data class LatLng(val lat: Double, val lng: Double)

/** A point on a route. Elevation and name survive a GPX round trip. */
@Immutable
@Serializable
data class RoutePoint(
    val lat: Double,
    val lng: Double,
    val ele: Double? = null,
    val name: String? = null,
) {
    val latLng: LatLng get() = LatLng(lat, lng)
}

fun LatLng.toRoutePoint(name: String? = null) = RoutePoint(lat, lng, name = name)

object Geo {
    /** Mean Earth radius in metres (IUGG). */
    const val EARTH_RADIUS_M = 6_371_008.8
    internal const val MAX_BETWEEN_STEPS = 2_000

    fun isValid(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && abs(lat) <= 90.0 && abs(lng) <= 180.0

    /** Wraps a longitude into [-180, 180). */
    fun normalizeLng(lng: Double): Double {
        if (!lng.isFinite() || (lng >= -180.0 && lng < 180.0)) return lng
        return lng - 360.0 * floor((lng + 180.0) / 360.0)
    }

    fun normalizeBearing(deg: Double): Double = if (deg.isFinite()) ((deg % 360.0) + 360.0) % 360.0 else 0.0

    /** Haversine distance in metres. */
    fun distance(a: LatLng, b: LatLng): Double = distance(a.lat, a.lng, b.lat, b.lng)

    fun distance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val sinLat = sin(Math.toRadians(lat2 - lat1) / 2)
        val sinLng = sin(Math.toRadians(lng2 - lng1) / 2)
        val h = sinLat * sinLat +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sinLng * sinLng
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Initial great-circle bearing from [a] to [b], degrees clockwise from north. */
    fun bearing(a: LatLng, b: LatLng): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dl = Math.toRadians(b.lng - a.lng)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return normalizeBearing(Math.toDegrees(atan2(y, x)))
    }

    /** The point [meters] away from [from] along [bearing]. */
    fun destination(from: LatLng, bearing: Double, meters: Double): LatLng {
        if (!isValid(from.lat, from.lng) || !meters.isFinite() || !bearing.isFinite() || meters == 0.0) return from
        val d = meters / EARTH_RADIUS_M
        val t = Math.toRadians(bearing)
        val p1 = Math.toRadians(from.lat)
        val sinP2 = (sin(p1) * cos(d) + cos(p1) * sin(d) * cos(t)).coerceIn(-1.0, 1.0)
        val dl = atan2(sin(t) * sin(d) * cos(p1), cos(d) - sin(p1) * sinP2)
        return LatLng(Math.toDegrees(asin(sinP2)), normalizeLng(from.lng + Math.toDegrees(dl)))
    }

    /** Linear interpolation that takes the short way across the antimeridian. */
    fun interpolate(a: LatLng, b: LatLng, t: Double): LatLng {
        val f = if (t.isFinite()) t.coerceIn(0.0, 1.0) else 0.0
        var dl = normalizeLng(b.lng - a.lng)
        if (dl < -180.0) dl += 360.0
        val lat = (a.lat + (b.lat - a.lat) * f).coerceIn(-90.0, 90.0)
        return LatLng(lat, normalizeLng(a.lng + dl * f))
    }

    /**
     * Points strictly between [a] and [b] on the great circle, at most [maxStepM] apart. Long
     * straight legs need these so the simulated path and the drawn line agree.
     */
    fun between(a: LatLng, b: LatLng, maxStepM: Double = 25_000.0): List<LatLng> {
        if (!isValid(a.lat, a.lng) || !isValid(b.lat, b.lng) || !maxStepM.isFinite() || maxStepM <= 0.0) return emptyList()
        val d = distance(a, b) / EARTH_RADIUS_M
        if (!d.isFinite()) return emptyList()
        val steps = ceil(d * EARTH_RADIUS_M / maxStepM).coerceAtMost(MAX_BETWEEN_STEPS.toDouble()).toInt()
        if (steps <= 1) return emptyList()
        val p1 = Math.toRadians(a.lat); val l1 = Math.toRadians(a.lng)
        val p2 = Math.toRadians(b.lat); val l2 = Math.toRadians(b.lng)
        val sinD = sin(d)
        if (sinD < 1e-12) return emptyList()
        return (1 until steps).map { i ->
            val f = i.toDouble() / steps
            val k1 = sin((1 - f) * d) / sinD
            val k2 = sin(f * d) / sinD
            val x = k1 * cos(p1) * cos(l1) + k2 * cos(p2) * cos(l2)
            val y = k1 * cos(p1) * sin(l1) + k2 * cos(p2) * sin(l2)
            val z = k1 * sin(p1) + k2 * sin(p2)
            LatLng(Math.toDegrees(atan2(z, sqrt(x * x + y * y))), Math.toDegrees(atan2(y, x)))
        }
    }

    /** Total length of a path in metres. */
    fun length(points: List<RoutePoint>): Double {
        var sum = 0.0
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            if (!isValid(a.lat, a.lng) || !isValid(b.lat, b.lng)) continue
            val d = distance(a.lat, a.lng, b.lat, b.lng)
            if (d.isFinite()) sum += d
        }
        return sum
    }
}
