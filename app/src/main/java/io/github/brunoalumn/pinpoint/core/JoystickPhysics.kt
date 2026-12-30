package io.github.brunoalumn.pinpoint.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Turns thumbstick deflection into movement over the ground. */
class JoystickPhysics(deadzone: Double = 0.12) {
    private val deadzone: Double = if (deadzone.isFinite()) deadzone.coerceIn(0.0, 0.95) else 0.12
    /** Degrees clockwise from north. Keeps its last value when the stick is let go. */
    var heading = 0.0
        private set

    /** 0 at rest, 1 at full deflection. */
    var throttle = 0.0
        private set

    var cruise = false
        private set

    val moving: Boolean get() = throttle > 0.0

    /** [x] is right and [y] is up, both -1..1. Anything beyond the unit circle counts as full. */
    fun stick(x: Double, y: Double) {
        if (!x.isFinite() || !y.isFinite()) return
        val magnitude = hypot(x, y)
        if (magnitude <= deadzone) {
            // With cruise locked, letting go of the stick keeps the last heading and pace.
            if (!cruise) throttle = 0.0
            return
        }
        heading = Geo.normalizeBearing(Math.toDegrees(atan2(x, y)))
        // Rescaled so motion starts from zero at the edge of the deadzone instead of jumping.
        throttle = ((magnitude.coerceAtMost(1.0) - deadzone) / (1 - deadzone))
    }

    /** Locks the current heading. From rest, sets off at full pace in the last heading. */
    fun lockCruise(on: Boolean, stickHeld: Boolean = false) {
        cruise = on
        if (on && throttle == 0.0) throttle = 1.0
        if (!on && !stickHeld) throttle = 0.0
    }

    fun halt() {
        cruise = false
        throttle = 0.0
    }

    fun speed(maxMps: Double): Double = if (maxMps.isFinite() && maxMps > 0.0) maxMps * throttle else 0.0

    fun advance(from: LatLng, maxMps: Double, dtSeconds: Double): LatLng {
        if (!dtSeconds.isFinite() || dtSeconds <= 0.0) return from
        val dt = dtSeconds.coerceAtMost(MAX_DT_SECONDS)
        return offset(from, heading, speed(maxMps) * dt)
    }

    companion object {
        /** Beyond this latitude a metre spans too many degrees of longitude to steer by. */
        const val MAX_LAT = 89.0
        private const val MAX_DT_SECONDS = 3_600.0

        fun offset(from: LatLng, heading: Double, meters: Double): LatLng {
            if (!Geo.isValid(from.lat, from.lng) || !meters.isFinite() || !heading.isFinite() || meters == 0.0) return from
            val rad = Math.toRadians(heading)
            val north = meters * cos(rad)
            val east = meters * sin(rad)
            val lat = from.lat + Math.toDegrees(north / Geo.EARTH_RADIUS_M)
            val scale = cos(Math.toRadians(from.lat.coerceIn(-MAX_LAT, MAX_LAT)))
            val lng = from.lng + Math.toDegrees(east / (Geo.EARTH_RADIUS_M * scale))
            val limit = maxOf(MAX_LAT, abs(from.lat))
            return LatLng(lat.coerceIn(-limit, limit), Geo.normalizeLng(lng))
        }
    }
}
