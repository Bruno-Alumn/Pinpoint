package io.github.brunoalumn.pinpoint.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** A building's footprint. [lively] is for places people wander through instead of sitting in. */
@Immutable
@Serializable
data class Building(val outline: List<LatLng>, val name: String? = null, val lively: Boolean = false)

/**
 * Someone spending time in a building: they stand or sit somewhere for a while, walk to another
 * spot, and stay there. They come in from [from] and never walk through an outer wall after that.
 * Without a [building] they potter around where they are.
 */
class Linger(building: Building?, from: LatLng, private val random: Random = Random()) {
    private class Spot(val x: Double, val y: Double)

    // Metres east and north of the starting point.
    private val scale = cos(Math.toRadians(from.lat.coerceIn(-MAX_LAT, MAX_LAT))) * METERS_PER_DEGREE
    private val origin = from
    private val walls: List<Spot> = building?.outline?.map { local(it) }?.takeIf { it.size >= 3 }
        ?: List(12) { Spot(OPEN_RADIUS_M * cos(it * PI / 6), OPEN_RADIUS_M * sin(it * PI / 6)) }
    private val minX = walls.minOf { it.x }
    private val maxX = walls.maxOf { it.x }
    private val minY = walls.minOf { it.y }
    private val maxY = walls.maxOf { it.y }
    private val patience = if (building?.lively == true) 0.35 else 1.0
    private val hasWalls = building != null && building.outline.size >= 3

    private var x = 0.0
    private var y = 0.0
    private var goal: Spot? = null
    private var pace = 0.0
    private var rest = 0.0

    var bearing = 0.0
        private set
    var speedMps = 0.0
        private set

    /** Under a roof, where satellites are hard to hear. */
    val indoors: Boolean get() = hasWalls && inside(x, y)
    val position: LatLng
        get() = LatLng(
            (origin.lat + y / METERS_PER_DEGREE).coerceIn(-90.0, 90.0),
            Geo.normalizeLng(origin.lng + x / scale),
        )

    init {
        if (inside(0.0, 0.0)) rest = stay() / 3 else walkTo(anywhere(8))
    }

    fun step(dtSeconds: Double) {
        if (!dtSeconds.isFinite() || dtSeconds <= 0.0) return
        // After a long sleep only the last stretch matters.
        var left = dtSeconds.coerceIn(0.0, 3_600.0)
        while (left > 1e-9) {
            val to = goal
            if (to == null) {
                speedMps = 0.0
                val used = min(rest, left)
                rest -= used
                left -= used
                if (rest <= 0) walkTo(next())
                continue
            }
            speedMps = pace
            val d = hypot(to.x - x, to.y - y)
            val reach = pace * left
            if (reach < d) {
                x += (to.x - x) * reach / d
                y += (to.y - y) * reach / d
                return
            }
            x = to.x
            y = to.y
            left -= d / pace
            goal = null
            speedMps = 0.0
            rest = stay()
        }
    }

    private fun walkTo(spot: Spot?) {
        if (spot == null || hypot(spot.x - x, spot.y - y) < 0.5) {
            rest = stay()
            return
        }
        goal = spot
        pace = 0.6 + 0.6 * random.nextDouble()
        bearing = Geo.normalizeBearing(Math.toDegrees(atan2(spot.x - x, spot.y - y)))
    }

    /** Mostly a minute or a few, sometimes a glance, now and then a proper sit-down. */
    private fun stay(): Double {
        val dice = random.nextDouble()
        val r = random.nextDouble()
        return patience * when {
            dice < 0.35 -> 15 + 45 * r
            dice < 0.85 -> 60 + 300 * r
            else -> 360 + 540 * r
        }
    }

    /** Somewhere that can be walked to in a straight line, more often close by than far. */
    private fun next(): Spot? {
        val near = random.nextDouble() < 0.6
        var fallback: Spot? = null
        repeat(60) {
            val spot = anywhere(1) ?: return@repeat
            if (!clear(spot)) return@repeat
            val d = hypot(spot.x - x, spot.y - y)
            if (d >= 1.5 && (!near || d < 12)) return spot
            if (fallback == null) fallback = spot
        }
        return fallback
    }

    /** A random spot inside, away from the walls if there is room for that. */
    private fun anywhere(rounds: Int): Spot? {
        if (maxX <= minX || maxY <= minY) return null
        var tight: Spot? = null
        repeat(rounds * 40) {
            val spot = Spot(minX + (maxX - minX) * random.nextDouble(), minY + (maxY - minY) * random.nextDouble())
            if (!inside(spot.x, spot.y)) return@repeat
            if (toWall(spot.x, spot.y) >= WALL_M) return spot
            tight = spot
        }
        return tight
    }

    private fun clear(to: Spot): Boolean {
        val steps = ceil(hypot(to.x - x, to.y - y) * 2).toInt().coerceIn(1, 1_000)
        return (1..steps).all { inside(x + (to.x - x) * it / steps, y + (to.y - y) * it / steps) }
    }

    private fun local(p: LatLng) = Spot(Geo.normalizeLng(p.lng - origin.lng) * scale, (p.lat - origin.lat) * METERS_PER_DEGREE)

    private fun inside(px: Double, py: Double): Boolean {
        var odd = false
        var j = walls.lastIndex
        for (i in walls.indices) {
            val a = walls[i]
            val b = walls[j]
            if ((a.y > py) != (b.y > py) && px < (b.x - a.x) * (py - a.y) / (b.y - a.y) + a.x) odd = !odd
            j = i
        }
        return odd
    }

    private fun toWall(px: Double, py: Double): Double {
        var best = Double.POSITIVE_INFINITY
        val n = walls.size
        for (i in 0 until n) {
            val a = walls[i]
            val b = walls[if (i + 1 == n) 0 else i + 1]
            val d = segmentDistance(a.x, a.y, b.x, b.y, px, py)
            if (d < best) best = d
        }
        return best
    }

    companion object {
        private const val METERS_PER_DEGREE = 111_320.0
        private const val MAX_LAT = 89.0
        private const val OPEN_RADIUS_M = 10.0
        private const val WALL_M = 1.5

        private fun segmentDistance(ax: Double, ay: Double, bx: Double, by: Double, px: Double, py: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / length).coerceIn(0.0, 1.0)
            return hypot(ax + dx * t - px, ay + dy * t - py)
        }

        /** Metres from [p] to the outline, or 0 inside it. */
        fun distanceTo(outline: List<LatLng>, p: LatLng): Double {
            val n = outline.size
            if (n < 3) return Double.POSITIVE_INFINITY
            val scale = cos(Math.toRadians(p.lat.coerceIn(-MAX_LAT, MAX_LAT))) * METERS_PER_DEGREE
            var odd = false
            var best = Double.POSITIVE_INFINITY
            val last = outline[n - 1]
            var bx = Geo.normalizeLng(last.lng - p.lng) * scale
            var by = (last.lat - p.lat) * METERS_PER_DEGREE
            for (i in 0 until n) {
                val ax = Geo.normalizeLng(outline[i].lng - p.lng) * scale
                val ay = (outline[i].lat - p.lat) * METERS_PER_DEGREE
                if ((ay > 0.0) != (by > 0.0) && 0.0 < (bx - ax) * (0.0 - ay) / (by - ay) + ax) odd = !odd
                val d = segmentDistance(bx, by, ax, ay, 0.0, 0.0)
                if (d < best) best = d
                bx = ax
                by = ay
            }
            return if (odd) 0.0 else best
        }

        /** Square metres. */
        fun area(outline: List<LatLng>): Double {
            val n = outline.size
            if (n < 3) return 0.0
            val lat0 = outline[0].lat
            val lng0 = outline[0].lng
            val scale = cos(Math.toRadians(lat0.coerceIn(-MAX_LAT, MAX_LAT))) * METERS_PER_DEGREE
            var sum = 0.0
            var ax = 0.0
            var ay = 0.0
            for (i in 0 until n) {
                val next = outline[if (i + 1 == n) 0 else i + 1]
                val bx = Geo.normalizeLng(next.lng - lng0) * scale
                val by = (next.lat - lat0) * METERS_PER_DEGREE
                sum += ax * by - bx * ay
                ax = bx
                ay = by
            }
            return abs(sum) / 2
        }
    }
}
