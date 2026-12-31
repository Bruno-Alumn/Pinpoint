package io.github.brunoalumn.pinpoint.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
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
    paceProfile: LingerPace = LingerPace.NATURAL,
    center: LatLng = from,
) {
    private class Spot(val x: Double, val y: Double)

    private var customRadius: Double? = areaRadiusM?.let(LingerConfig::clampRadius)
    private var activeBuilding: Building? = if (customRadius != null) null else building
    private var paceProfile: LingerPace = paceProfile

    // Metres east and north of the anchor center.
    private val initialFrom: LatLng = when {
        Geo.isValid(from.lat, from.lng) -> from
        Geo.isValid(center.lat, center.lng) -> center
        else -> LatLng(0.0, 0.0)
    }
    private var anchor: LatLng = if (Geo.isValid(center.lat, center.lng)) center else initialFrom
    private var scale: Double = cos(Math.toRadians(anchor.lat.coerceIn(-MAX_LAT, MAX_LAT))) * METERS_PER_DEGREE
    private var walls: List<Spot> = buildWalls(customRadius, activeBuilding)
    private var minX: Double = customRadius?.let { -it } ?: walls.minOf { it.x }
    private var maxX: Double = customRadius ?: walls.maxOf { it.x }
    private var minY: Double = customRadius?.let { -it } ?: walls.minOf { it.y }
    private var maxY: Double = customRadius ?: walls.maxOf { it.y }
    private var patience: Double = computePatience(activeBuilding, paceProfile)
    private var hasWalls: Boolean = validBuildingOutline(activeBuilding) != null

    private var x: Double
    private var y: Double
    private var startX = 0.0
    private var startY = 0.0
    private var ctrlX = 0.0
    private var ctrlY = 0.0
    private var goal: Spot? = null
    private var legLength = 0.0
    private var legU = 0.0
    private var legAlreadyMoving = false
    private var targetPace = 0.0
    private var stridePhase = random.nextDouble() * 2.0 * PI
    private var rest = 0.0
    private var hasBearing = false

    var bearing = 0.0
        private set
    var speedMps = 0.0
        private set

    /** Under a roof, where satellites are hard to hear. */
    val indoors: Boolean get() = hasWalls && inside(x, y)

    /** True whenever the walker is currently outside the active building or area circle and heading back inside. */
    val returning: Boolean get() = !inside(x, y)

    val position: LatLng get() = toLatLng(x, y)

    init {
        val start = local(initialFrom)
        x = start.x
        y = start.y
        if (inside(x, y)) rest = stay() / 3 else walkTo(returnSpot(), preserveHeading = false)
    }

    /**
     * Updates the linger zone, radius, or pace in place without resetting the walker's current
     * geographic position, heading, or momentum. Smoothly steers back inside if a shrunk radius or
     * changed building leaves the walker outside.
     */
    fun reconfigure(
        building: Building?,
        areaRadiusM: Double?,
        paceProfile: LingerPace,
        center: LatLng = anchor,
    ) {
        val currentPos = position
        val prevPatience = patience
        val wasMoving = goal != null
        val oldGoalPos = goal?.let { toLatLng(it.x, it.y) }

        val nextRadius = areaRadiusM?.let(LingerConfig::clampRadius)
        val nextBuilding = if (nextRadius != null) null else building
        customRadius = nextRadius
        activeBuilding = nextBuilding
        this.paceProfile = paceProfile
        if (Geo.isValid(center.lat, center.lng)) anchor = center
        scale = cos(Math.toRadians(anchor.lat.coerceIn(-MAX_LAT, MAX_LAT))) * METERS_PER_DEGREE
        walls = buildWalls(nextRadius, nextBuilding)
        if (nextRadius != null) {
            minX = -nextRadius
            maxX = nextRadius
            minY = -nextRadius
            maxY = nextRadius
        } else {
            minX = walls.minOf { it.x }
            maxX = walls.maxOf { it.x }
            minY = walls.minOf { it.y }
            maxY = walls.maxOf { it.y }
        }
        patience = computePatience(nextBuilding, paceProfile)
        hasWalls = validBuildingOutline(nextBuilding) != null

        val projected = local(currentPos)
        x = projected.x
        y = projected.y

        if (!inside(x, y)) {
            walkTo(returnSpot(), preserveHeading = true, alreadyMoving = wasMoving)
            return
        }

        if (wasMoving && oldGoalPos != null) {
            val nextGoal = local(oldGoalPos)
            val dist = hypot(nextGoal.x - x, nextGoal.y - y)
            if (dist >= 0.5 && inside(nextGoal.x, nextGoal.y) && clear(nextGoal)) {
                val clampedPace = targetPace.coerceIn(paceProfile.minSpeedMps, paceProfile.maxSpeedMps)
                beginLeg(nextGoal, paceOverride = clampedPace, preserveHeading = true, alreadyMoving = true)
                return
            }
            walkTo(next(), preserveHeading = true, alreadyMoving = true)
            return
        }

        goal = null
        speedMps = 0.0
        if (prevPatience > 0.0 && rest > 0.0) {
            rest = (rest * (patience / prevPatience)).coerceAtMost(patience * LONGEST_STAY_S)
        }
        if (rest <= 0.0) walkTo(next(), preserveHeading = true)
    }

    /**
     * Like [step], for steps as long as the phone slept in between: the whole time counts towards a rest,
     * but no walk is longer than [MAX_WALK_S], which would look like a jump.
     */
    fun advance(elapsedSeconds: Double) {
        if (!elapsedSeconds.isFinite() || elapsedSeconds <= 0.0) return
        val rested = if (goal == null && inside(x, y)) min(rest, elapsedSeconds) else 0.0
        step(rested)
        step(min(elapsedSeconds - rested, MAX_WALK_S))
    }

    fun step(dtSeconds: Double) {
        if (!dtSeconds.isFinite() || dtSeconds <= 0.0) return
        // After a long sleep only the last stretch matters.
        var left = dtSeconds.coerceIn(0.0, 3_600.0)
        while (left > 1e-9) {
            val to = goal
            if (to == null) {
                speedMps = 0.0
                if (!inside(x, y)) {
                    walkTo(returnSpot(), preserveHeading = true)
                    if (goal == null) return
                    continue
                }
                val used = min(rest, left)
                rest -= used
                left -= used
                if (rest <= 0.0) {
                    walkTo(next(), preserveHeading = true)
                    if (goal == null && rest <= 0.0) return
                }
                continue
            }

            val slice = min(left, if (left > 10.0) 2.0 else 0.5)
            stridePhase = (stridePhase + slice * STRIDE_FREQ_RAD_S) % (2.0 * PI)
            val currentSpeed = modulatedSpeed()
            speedMps = currentSpeed

            val tx = 2.0 * (1.0 - legU) * (ctrlX - startX) + 2.0 * legU * (to.x - ctrlX)
            val ty = 2.0 * (1.0 - legU) * (ctrlY - startY) + 2.0 * legU * (to.y - ctrlY)
            val derivLen = hypot(tx, ty)
            val desiredHeading = if (derivLen > 1e-6) {
                Geo.normalizeBearing(Math.toDegrees(atan2(tx, ty)))
            } else {
                bearing
            }
            steerBearing(desiredHeading, slice)

            val stepMeters = currentSpeed * slice
            val du = if (derivLen > 1e-6) stepMeters / derivLen else 1.0
            if (legU + du >= 1.0) {
                val usedTime = if (derivLen > 1e-6 && currentSpeed > 0.0) {
                    (((1.0 - legU) * derivLen) / currentSpeed).coerceIn(0.0, slice)
                } else {
                    0.0
                }
                x = to.x
                y = to.y
                legU = 1.0
                left -= max(usedTime, 1e-9)
                goal = null
                speedMps = 0.0
                rest = if (inside(x, y)) stay() else 0.0
                continue
            }

            legU += du
            val oneMinusU = 1.0 - legU
            x = oneMinusU * oneMinusU * startX + 2.0 * oneMinusU * legU * ctrlX + legU * legU * to.x
            y = oneMinusU * oneMinusU * startY + 2.0 * oneMinusU * legU * ctrlY + legU * legU * to.y
            left -= slice
        }
    }

    private fun modulatedSpeed(): Double {
        val minV = paceProfile.minSpeedMps
        val maxV = paceProfile.maxSpeedMps
        val base = targetPace.coerceIn(minV, maxV)
        val covered = legU * legLength
        val remaining = (1.0 - legU) * legLength
        val rampIn = if (legAlreadyMoving) 1.0 else (covered / ACCEL_RAMP_M).coerceIn(0.0, 1.0)
        val rampOut = (remaining / DECEL_RAMP_M).coerceIn(0.0, 1.0)
        val envelope = min(rampIn, rampOut)
        val eased = minV + (base - minV) * envelope
        val stride = 1.0 + STRIDE_VARIATION * sin(stridePhase)
        return (eased * stride).coerceIn(minV, maxV)
    }

    private fun steerBearing(targetDeg: Double, dt: Double) {
        if (!hasBearing) {
            bearing = targetDeg
            hasBearing = true
            return
        }
        var delta = (targetDeg - bearing + 540.0) % 360.0 - 180.0
        val maxTurn = TURN_RATE_DEG_PER_S * dt
        if (abs(delta) > maxTurn) delta = if (delta > 0.0) maxTurn else -maxTurn
        bearing = Geo.normalizeBearing(bearing + delta)
    }

    private fun walkTo(spot: Spot?, preserveHeading: Boolean, alreadyMoving: Boolean = false) {
        val outside = !inside(x, y)
        if (spot == null) {
            goal = null
            speedMps = 0.0
            rest = stay()
            return
        }
        val d = hypot(spot.x - x, spot.y - y)
        if (d < 1e-6 || (!outside && d < 0.5)) {
            goal = null
            speedMps = 0.0
            rest = stay()
            return
        }
        val span = (paceProfile.maxSpeedMps - paceProfile.minSpeedMps).coerceAtLeast(0.0)
        val chosenPace = paceProfile.minSpeedMps + span * random.nextDouble()
        beginLeg(spot, chosenPace, preserveHeading, alreadyMoving)
    }

    private fun beginLeg(spot: Spot, paceOverride: Double, preserveHeading: Boolean, alreadyMoving: Boolean = false) {
        startX = x
        startY = y
        goal = spot
        legU = 0.0
        legAlreadyMoving = alreadyMoving
        targetPace = paceOverride.coerceIn(paceProfile.minSpeedMps, paceProfile.maxSpeedMps)

        val dx = spot.x - startX
        val dy = spot.y - startY
        val chord = hypot(dx, dy)
        val midX = (startX + spot.x) * 0.5
        val midY = (startY + spot.y) * 0.5

        // Add subtle organic curvature on interior open-area legs while staying guaranteed inside the zone.
        val radius = customRadius
        if (radius != null && inside(startX, startY) && chord >= 10.0) {
            val perpX = -dy / chord
            val perpY = dx / chord
            val sign = if (random.nextBoolean()) 1.0 else -1.0
            val bow = chord * (0.08 + 0.10 * random.nextDouble()) * sign
            val candidateX = midX + perpX * bow
            val candidateY = midY + perpY * bow
            val margin = min(WALL_M, radius * 0.12)
            val usable = (radius - margin).coerceAtLeast(radius * 0.5)
            val cDist = hypot(candidateX, candidateY)
            if (cDist <= usable) {
                ctrlX = candidateX
                ctrlY = candidateY
            } else if (cDist > 1e-6) {
                ctrlX = candidateX * (usable / cDist)
                ctrlY = candidateY * (usable / cDist)
            } else {
                ctrlX = midX
                ctrlY = midY
            }
        } else {
            ctrlX = midX
            ctrlY = midY
        }

        // Approximate quadratic Bezier arc length (average of chord and control polygon).
        val poly = hypot(ctrlX - startX, ctrlY - startY) + hypot(spot.x - ctrlX, spot.y - ctrlY)
        legLength = ((chord + poly) * 0.5).coerceAtLeast(1e-3)
        speedMps = modulatedSpeed()

        val initialHeading = Geo.normalizeBearing(Math.toDegrees(atan2(ctrlX - startX, ctrlY - startY)))
        if (!preserveHeading || !hasBearing) {
            bearing = initialHeading
            hasBearing = true
        }
    }

    /** Mostly a minute or a few, sometimes a glance, now and then a proper sit-down. */
    private fun stay(): Double {
        val dice = random.nextDouble()
        val r = random.nextDouble()
        return patience * when {
            dice < 0.35 -> 15 + 45 * r
            dice < 0.85 -> 60 + 300 * r
            else -> 360 + (LONGEST_STAY_S - 360) * r
        }
    }

    /** Somewhere that can be walked to in a straight line, more often close by than far. */
    private fun next(): Spot? {
        if (!inside(x, y)) return returnSpot()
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

    /**
     * Picks a reliable interior spot when the walker is outside the zone (e.g. after shrinking
     * the Area Wander radius or starting on the street outside a building).
     */
    private fun returnSpot(): Spot? {
        val radius = customRadius
        if (radius != null) {
            val margin = min(WALL_M, radius * 0.12)
            val usable = (radius - margin).coerceAtLeast(radius * 0.5)
            val dist = hypot(x, y)
            val baseAngle = if (dist > 1e-6) atan2(y, x) else 2.0 * PI * random.nextDouble()
            // Aim naturally into the near side of the circle rather than crossing all the way across.
            val jitter = (random.nextDouble() - 0.5) * (PI / 3.0)
            val targetAngle = baseAngle + jitter
            val targetDist = usable * (0.50 + 0.32 * random.nextDouble())
            return Spot(targetDist * cos(targetAngle), targetDist * sin(targetAngle))
        }
        // For buildings (including concave U/L shapes), pick the nearest interior sample to avoid crossing courtyards.
        var closest: Spot? = null
        var closestDist = Double.POSITIVE_INFINITY
        repeat(8) {
            val candidate = anywhere(2) ?: return@repeat
            val d = hypot(candidate.x - x, candidate.y - y)
            if (d < closestDist) {
                closest = candidate
                closestDist = d
            }
        }
        if (closest != null) return closest
        // Deterministic fallback for razor-thin or diagonal polygons where random bbox sampling missed.
        return deterministicInteriorSpot()
    }

    private fun deterministicInteriorSpot(): Spot? {
        val n = walls.size
        if (n < 3) return null
        var cx = 0.0
        var cy = 0.0
        for (w in walls) {
            cx += w.x
            cy += w.y
        }
        cx /= n
        cy /= n
        if (inside(cx, cy)) return Spot(cx, cy)
        // Try centroids of consecutive vertex triples (ears of any simple polygon).
        var best: Spot? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (i in 0 until n) {
            val a = walls[i]
            val b = walls[(i + 1) % n]
            val c = walls[(i + 2) % n]
            val tx = (a.x + b.x + c.x) / 3.0
            val ty = (a.y + b.y + c.y) / 3.0
            if (inside(tx, ty)) {
                val d = hypot(tx - x, ty - y)
                if (d < bestDist) {
                    best = Spot(tx, ty)
                    bestDist = d
                }
            }
        }
        return best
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

    private fun toLatLng(lx: Double, ly: Double): LatLng = LatLng(
        (anchor.lat + ly / METERS_PER_DEGREE).coerceIn(-90.0, 90.0),
        Geo.normalizeLng(anchor.lng + lx / scale),
    )

    private fun validBuildingOutline(building: Building?): List<LatLng>? {
        val valid = building?.outline?.filter { Geo.isValid(it.lat, it.lng) } ?: return null
        return valid.takeIf { it.size >= 3 && area(it) >= MIN_BUILDING_AREA_M2 }
    }

    private fun buildWalls(radius: Double?, building: Building?): List<Spot> = if (radius != null) {
        emptyList()
    } else {
        validBuildingOutline(building)?.map { local(it) }
            ?: List(12) { Spot(OPEN_RADIUS_M * cos(it * PI / 6), OPEN_RADIUS_M * sin(it * PI / 6)) }
    }

    private fun computePatience(building: Building?, profile: LingerPace): Double =
        (if (building?.lively == true) 0.35 else 1.0) * profile.patienceFactor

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
        private const val MAX_WALK_S = 2.0
        private const val OPEN_RADIUS_M = 10.0
        private const val MIN_BUILDING_AREA_M2 = 1.0
        private const val WALL_M = 1.5
        private const val LONGEST_STAY_S = 900.0
        private const val ACCEL_RAMP_M = 2.0
        private const val DECEL_RAMP_M = 2.5
        private const val STRIDE_VARIATION = 0.05
        private const val STRIDE_FREQ_RAD_S = 1.4
        private const val TURN_RATE_DEG_PER_S = 120.0

        private fun segmentDistance(ax: Double, ay: Double, bx: Double, by: Double, px: Double, py: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / length).coerceIn(0.0, 1.0)
            return hypot(ax + dx * t - px, ay + dy * t - py)
        }

        /** Metres from [p] to the outline, or 0 inside it. */
        fun distanceTo(outline: List<LatLng>, p: LatLng): Double {
            if (!Geo.isValid(p.lat, p.lng)) return Double.POSITIVE_INFINITY
            val n = outline.size
            if (n < 3) return Double.POSITIVE_INFINITY
            for (v in outline) if (!Geo.isValid(v.lat, v.lng)) return Double.POSITIVE_INFINITY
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
            for (v in outline) if (!Geo.isValid(v.lat, v.lng)) return 0.0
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
