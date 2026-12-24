package io.github.brunoalumn.pinpoint.core

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.tan

/** Web Mercator, with the whole world mapped onto the unit square (0,0 is the north-west corner). */
object Mercator {
    const val MAX_LAT = 85.05112877980659
    private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686

    fun x(lng: Double): Double = lng / 360.0 + 0.5

    fun y(lat: Double): Double {
        val rad = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        return 0.5 - ln(tan(PI / 4 + rad / 2)) / (2 * PI)
    }

    fun lng(x: Double): Double = Geo.normalizeLng((x - 0.5) * 360.0)

    fun lat(y: Double): Double = Math.toDegrees(2 * atan(exp((0.5 - y) * 2 * PI)) - PI / 2)

    fun toLatLng(x: Double, y: Double) = LatLng(lat(y), lng(x))

    /** Ground metres covered by one pixel when the world is [worldPx] pixels wide. */
    fun metersPerPixel(lat: Double, worldPx: Double): Double {
        if (!lat.isFinite() || !worldPx.isFinite() || worldPx <= 0.0) return 0.0
        return EARTH_CIRCUMFERENCE_M * cos(Math.toRadians(lat.coerceIn(-90.0, 90.0))) / worldPx
    }
}
