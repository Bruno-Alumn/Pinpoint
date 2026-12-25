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
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A building's footprint. [lively] is for places people wander through instead of sitting in. */
@Immutable
@Serializable
data class Building(val outline: List<LatLng>, val name: String? = null, val lively: Boolean = false)

/** Whether lingering stays inside a detected building or wanders outdoors within a custom radius. */
@Serializable
enum class LingerMode(val label: String) {
    BUILDING("Building"),
    AREA("Area"),
}

/** Walking speed and rest rhythm while lingering. */
@Serializable
enum class LingerPace(
    val label: String,
    val minSpeedMps: Double,
    val maxSpeedMps: Double,
    val patienceFactor: Double,
) {
    CALM("Calm", 0.5, 0.9, 1.6),
    NATURAL("Natural", 0.6, 1.2, 1.0),
    ACTIVE("Active", 1.1, 1.7, 0.4),
}

/** User-configurable lingering preferences for building or open-area wandering. */
@Immutable
@Serializable
data class LingerConfig(
    val mode: LingerMode = LingerMode.BUILDING,
    val radiusM: Double = DEFAULT_RADIUS_M,
    val pace: LingerPace = LingerPace.NATURAL,
) {
    fun sanitized(): LingerConfig = copy(radiusM = clampRadius(radiusM))

    companion object {
        const val MIN_RADIUS_M = 15.0
        const val MAX_RADIUS_M = 1_000.0
        const val DEFAULT_RADIUS_M = 100.0
        val RADIUS_PRESETS_M = listOf(25.0, 50.0, 100.0, 250.0, 500.0, 1_000.0)

        fun clampRadius(meters: Double): Double =
            if (meters.isFinite()) meters.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M) else DEFAULT_RADIUS_M

        /** Logarithmic slider mapping so smaller radii (15–150 m) have generous adjustment room. */
        fun radiusToSlider(meters: Double): Float {
            val clamped = clampRadius(meters)
            val frac = ln(clamped / MIN_RADIUS_M) / ln(MAX_RADIUS_M / MIN_RADIUS_M)
            return frac.toFloat().coerceIn(0f, 1f)
        }

        /** Maps a 0..1 slider fraction back to a clean rounded radius in metres. */
        fun sliderToRadius(fraction: Float): Double {
            val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f).toDouble() else 0.5
            val raw = MIN_RADIUS_M * exp(f * ln(MAX_RADIUS_M / MIN_RADIUS_M))
            val step = when {
                raw < 50.0 -> 5.0
                raw < 200.0 -> 10.0
                raw < 500.0 -> 25.0
                else -> 50.0
            }
            return clampRadius((raw / step).roundToInt() * step)
        }

        /** Four padded cardinal points around [center] for framing the wander zone with MapState.fit. */
        fun boundingBox(center: LatLng, radiusM: Double, padFactor: Double = 1.25): List<LatLng> {
            val r = clampRadius(radiusM) * padFactor.coerceAtLeast(1.0)
            return listOf(
                Geo.destination(center, 0.0, r),
                Geo.destination(center, 90.0, r),
                Geo.destination(center, 180.0, r),
                Geo.destination(center, 270.0, r),
            )
        }
    }
}

/**
 * Someone spending time in a building or wandering outdoors within a custom circular area: they
 * stand or sit somewhere for a while, walk to another spot, and stay there. They come in from
 * [from] and stay within the building walls or circular zone after that. Without a [building] or
 * [areaRadiusM], they potter around where they are.
 */
class Linger(
    building: Building?,
    from: LatLng,
    private val random: Random = Random(),
    areaRadiusM: Double? = null,
    private val paceProfile: LingerPace = LingerPace.NATURAL,
    center: LatLng = from,
) {
    private class Spot(val x: Double, val y: Double)

    private val customRadius: Double? = areaRadiusM?.let(LingerConfig::clampRadius)
    private val activeBuilding: Building? = if (customRadius != null) null else building

    // Metres east and north of the anchor center.
    private val anchor = center
    private val scale = cos(Math.toRadians(anchor.lat.coerceIn(-MAX_LAT, MAX_LAT))) * METERS_PER_DEGREE
    private val walls: List<Spot> = if (customRadius != null) {
        emptyList()
    } else {
        activeBuilding?.outline?.map { local(it) }?.takeIf { it.size >= 3 }
            ?: List(12) { Spot(OPEN_RADIUS_M * cos(it * PI / 6), OPEN_RADIUS_M * sin(it * PI / 6)) }
    }
    private val minX = if (customRadius != null) -customRadius else walls.minOf { it.x }
    private val maxX = if (customRadius != null) customRadius else walls.maxOf { it.x }
    private val minY = if (customRadius != null) -customRadius else walls.minOf { it.y }
    private val maxY = if (customRadius != null) customRadius else walls.maxOf { it.y }
    private val patience = (if (activeBuilding?.lively == true) 0.35 else 1.0) * paceProfile.patienceFactor
    private val hasWalls = activeBuilding != null && activeBuilding.outline.size >= 3

    private var x: Double
    private var y: Double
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
            (anchor.lat + y / METERS_PER_DEGREE).coerceIn(-90.0, 90.0),
            Geo.normalizeLng(anchor.lng + x / scale),
        )

    init {
        val start = local(from)
        x = start.x
        y = start.y
        if (inside(x, y)) rest = stay() / 3 else walkTo(anywhere(8))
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
        val span = (paceProfile.maxSpeedMps - paceProfile.minSpeedMps).coerceAtLeast(0.0)
        pace = paceProfile.minSpeedMps + span * random.nextDouble()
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
        val minLeg = customRadius?.let { (it * 0.08).coerceIn(1.5, 10.0) } ?: 1.5
        val nearLimit = customRadius?.let { (it * 0.45).coerceIn(12.0, 140.0) } ?: 12.0
        var fallback: Spot? = null
        repeat(60) {
            val spot = anywhere(1) ?: return@repeat
            if (!clear(spot)) return@repeat
            val d = hypot(spot.x - x, spot.y - y)
            if (d >= minLeg && (!near || d < nearLimit)) return spot
            if (fallback == null) fallback = spot
        }
        return fallback
    }

    /** A random spot inside, away from the walls or outer edge if there is room for that. */
    private fun anywhere(rounds: Int): Spot? {
        val radius = customRadius
        if (radius != null) {
            val margin = min(WALL_M, radius * 0.12)
            val usable = (radius - margin).coerceAtLeast(radius * 0.5)
            val angle = 2.0 * PI * random.nextDouble()
            val dist = usable * sqrt(random.nextDouble())
            return Spot(dist * cos(angle), dist * sin(angle))
        }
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
        // Any convex circular area contains the straight segment between two interior points.
        if (customRadius != null) return inside(x, y) && inside(to.x, to.y)
        val steps = ceil(hypot(to.x - x, to.y - y) * 2).toInt().coerceIn(1, 1_000)
        return (1..steps).all { inside(x + (to.x - x) * it / steps, y + (to.y - y) * it / steps) }
    }

    private fun local(p: LatLng) = Spot(Geo.normalizeLng(p.lng - anchor.lng) * scale, (p.lat - anchor.lat) * METERS_PER_DEGREE)

    private fun inside(px: Double, py: Double): Boolean {
        val radius = customRadius
        if (radius != null) return hypot(px, py) <= radius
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
