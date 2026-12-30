package io.github.brunoalumn.pinpoint.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Works out where a [trip] along [path] is at every second. Between points it speeds up, cruises
 * and brakes at the rates of the vehicle; it slows for bends and comes to rest at every halt.
 */
class Timeline(path: List<RoutePoint>, private val trip: Trip) {
    private val n = path.size - 1
    private val at = DoubleArray(n + 1)
    private val legOf = IntArray(n)

    // Speed at each point, and the top speed reached on each segment.
    private val v = DoubleArray(n + 1)
    private val peak = DoubleArray(n)

    // A halt is the gap between arriving at a point and leaving it.
    private val arrive = DoubleArray(n + 1)
    private val leave = DoubleArray(n + 1)

    val meters: Double get() = at[n]
    val seconds: Double get() = leave[n]

    init {
        require(trip.fits(path)) { "The trip does not belong to this path" }
        trip.legs.forEachIndexed { l, leg -> for (i in leg.from until leg.to) legOf[i] = l }
        for (i in 0 until n) at[i + 1] = at[i] + Geo.distance(path[i].latLng, path[i + 1].latLng)

        var prev = 0
        var next = 1
        for (i in 1 until n) {
            v[i] = min(limit(i - 1), limit(i))
            val l1 = mode(i - 1).lateral
            val l2 = mode(i).lateral
            val lateral = when {
                l1 != null && l2 != null -> min(l1, l2)
                l1 != null -> l1
                l2 != null -> l2
                else -> continue
            }
            // Two-pointer O(N) sliding window skips sub-metre micro-segments / duplicate nodes without O(N^2) backtracking.
            while (prev + 1 < i && at[i] - at[prev + 1] >= MIN_CORNER_SEG_M) prev++
            if (next <= i) next = i + 1
            while (next < n && at[next] - at[i] < MIN_CORNER_SEG_M) next++
            val inLen = at[i] - at[prev]
            val outLen = at[next] - at[i]
            if (inLen < MIN_BEARING_LEN_M || outLen < MIN_BEARING_LEN_M) continue
            var turn = abs(Geo.bearing(path[i].latLng, path[next].latLng) - Geo.bearing(path[prev].latLng, path[i].latLng)) % 360
            if (turn > 180) turn = 360 - turn
            if (turn < 3) continue
            // The radius of the arc that rounds this corner off over at most 12 m either side.
            val reach = (min(inLen, CORNER_M) + min(outLen, CORNER_M)) / 4
            val radius = reach / tan(Math.toRadians(min(turn, 170.0) / 2))
            v[i] = min(v[i], max(sqrt(lateral * radius), min(CRAWL, v[i])))
        }
        for (halt in trip.halts) v[halt.at] = 0.0
        for (leg in trip.legs) {
            v[leg.from] = 0.0
            v[leg.to] = 0.0
        }
        for (i in 0 until n) v[i + 1] = min(v[i + 1], sqrt(v[i] * v[i] + 2 * mode(i).accel * length(i)))
        for (i in n - 1 downTo 0) v[i] = min(v[i], sqrt(v[i + 1] * v[i + 1] + 2 * mode(i).brake * length(i)))

        val halts = trip.halts.groupBy { it.at }.mapValues { (_, h) -> h.sumOf { it.seconds } }
        leave[0] = halts[0] ?: 0.0
        for (i in 0 until n) {
            val a = mode(i).accel
            val b = mode(i).brake
            val reachable = sqrt((2 * a * b * length(i) + b * v[i] * v[i] + a * v[i + 1] * v[i + 1]) / (a + b))
            peak[i] = max(min(limit(i), reachable), max(v[i], v[i + 1]))
            arrive[i + 1] = leave[i] + speedUp(i) + cruise(i) + slowDown(i)
            leave[i + 1] = arrive[i + 1] + (halts[i + 1] ?: 0.0)
        }
    }

    private fun mode(i: Int) = trip.legs[legOf[i]].mode
    private fun limit(i: Int): Double {
        val raw = trip.limits[i]
        return if (raw.isFinite()) max(raw, SLOWEST) else SLOWEST
    }
    private fun length(i: Int) = at[i + 1] - at[i]

    private fun speedUp(i: Int) = (peak[i] - v[i]) / mode(i).accel
    private fun slowDown(i: Int) = (peak[i] - v[i + 1]) / mode(i).brake
    private fun speedUpMeters(i: Int) = (peak[i] * peak[i] - v[i] * v[i]) / (2 * mode(i).accel)
    private fun slowDownMeters(i: Int) = (peak[i] * peak[i] - v[i + 1] * v[i + 1]) / (2 * mode(i).brake)
    private fun cruise(i: Int): Double =
        if (peak[i] <= 0.0 || length(i) <= 0.0) 0.0 else max(0.0, length(i) - speedUpMeters(i) - slowDownMeters(i)) / peak[i]

    /** The last point reached at [t]. */
    private fun pointAt(t: Double): Int {
        if (!t.isFinite() || t <= 0.0) return 0
        val found = arrive.binarySearch(t)
        var i = (if (found >= 0) found else -found - 2).coerceIn(0, n)
        while (i < n && arrive[i + 1] <= t) i++
        return i
    }

    fun metersAt(t: Double): Double {
        if (t.isNaN() || t <= 0.0) return 0.0
        if (!t.isFinite()) return meters
        val i = pointAt(t)
        if (i == n || t <= leave[i] || length(i) <= 0.0) return at[i]
        val dt = t - leave[i]
        val up = speedUp(i)
        val flat = up + cruise(i)
        val a = mode(i).accel
        val b = mode(i).brake
        val covered = when {
            dt < up -> v[i] * dt + a * dt * dt / 2
            dt < flat -> speedUpMeters(i) + peak[i] * (dt - up)
            else -> {
                val left = max(0.0, arrive[i + 1] - t)
                length(i) - (v[i + 1] * left + b * left * left / 2)
            }
        }
        return at[i] + covered.coerceIn(0.0, length(i))
    }

    fun speedAt(t: Double): Double {
        if (!t.isFinite() || t <= 0.0) return 0.0
        val i = pointAt(t)
        if (i == n || t < leave[i] || length(i) <= 0.0) return 0.0
        val dt = t - leave[i]
        val up = speedUp(i)
        return when {
            dt < up -> v[i] + mode(i).accel * dt
            dt < up + cruise(i) -> peak[i]
            else -> v[i + 1] + mode(i).brake * max(0.0, arrive[i + 1] - t)
        }
    }

    /** When [m] metres are reached. */
    fun secondsAt(m: Double): Double {
        if (m.isNaN() || m <= 0.0) return 0.0
        if (!m.isFinite()) return seconds
        val found = at.binarySearch(m)
        var i = if (found >= 0) found else -found - 2
        if (i < 0) return 0.0
        while (i < n && at[i + 1] <= m) i++
        if (i >= n) return seconds
        if (length(i) <= 0.0 || peak[i] <= 0.0) return leave[i]
        val d = m - at[i]
        val up = speedUpMeters(i)
        val down = slowDownMeters(i)
        val a = mode(i).accel
        val b = mode(i).brake
        return when {
            d < up -> leave[i] + (sqrt(v[i] * v[i] + 2 * a * d) - v[i]) / a
            d < length(i) - down -> leave[i] + speedUp(i) + (d - up) / peak[i]
            else -> arrive[i + 1] - (sqrt(v[i + 1] * v[i + 1] + 2 * b * max(0.0, length(i) - d)) - v[i + 1]) / b
        }
    }

    /** What someone on this trip would say they are doing, such as "On bus 25". */
    fun activityAt(t: Double): String {
        val i = pointAt(t)
        val leg = trip.legs[legOf[min(i, n - 1)]]
        if (i < n && t < leave[i]) return when {
            leg.mode.isRide && leg.from == i -> "Waiting for ${leg.vehicle}"
            leg.mode.isRide -> "On ${leg.vehicle}, stopped"
            leg.mode == TravelMode.WALK -> "Waiting to cross"
            else -> "Waiting at a junction"
        }
        return when (leg.mode) {
            TravelMode.WALK -> "Walking"
            TravelMode.CYCLE -> "Cycling"
            TravelMode.DRIVE -> "Driving"
            else -> "On ${leg.vehicle}"
        }
    }

    private companion object {
        const val CORNER_M = 12.0
        const val MIN_CORNER_SEG_M = 1.0
        const val MIN_BEARING_LEN_M = 0.5
        const val CRAWL = 2.0
        const val SLOWEST = 0.3
    }
}
