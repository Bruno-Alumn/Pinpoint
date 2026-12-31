package io.github.brunoalumn.pinpoint.core

import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt

/** Which profile curve is currently plotted in the route profile chart. */
enum class ProfileMetric { ELEVATION, SPEED }

/** One sampled point along a route's distance axis. */
@Immutable
data class RouteProfilePoint(
    val fraction: Float,
    val distanceMeters: Double,
    val position: LatLng,
    val elevationM: Double?,
    val speedKmh: Double,
    val activity: String? = null,
    val halted: Boolean = false,
)

/** Summary statistics for a route's elevation profile. */
@Immutable
data class ElevationSummary(
    val minM: Double,
    val maxM: Double,
    val gainM: Double,
    val lossM: Double,
)

/** Summary statistics for a route's speed profile. */
@Immutable
data class SpeedSummary(
    val avgKmh: Double,
    val maxKmh: Double,
    val minKmh: Double,
    val halts: Int,
    val realistic: Boolean,
)

/** Pre-sampled elevation and speed profile for rendering and interactive inspection. */
@Immutable
data class RouteProfile(
    val totalMeters: Double,
    val points: List<RouteProfilePoint>,
    val elevation: ElevationSummary?,
    val speed: SpeedSummary,
) {
    val hasElevation: Boolean get() = elevation != null

    /** Uses [preferred] when available, otherwise falls back to speed. */
    fun preferredMetric(preferred: ProfileMetric): ProfileMetric =
        if (preferred == ProfileMetric.ELEVATION && !hasElevation) ProfileMetric.SPEED else preferred

    /** Interpolated readout at [fraction] (0..1) along the route. */
    fun sampleAt(fraction: Float): RouteProfilePoint? {
        if (points.isEmpty()) return null
        val clamped = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        if (points.size == 1) return points[0]
        val scaled = clamped * (points.size - 1)
        val i = scaled.toInt().coerceIn(0, points.lastIndex - 1)
        val t = (scaled - i).toDouble().coerceIn(0.0, 1.0)
        val a = points[i]
        val b = points[i + 1]
        val nearer = if (t < 0.5) a else b
        val ele = when {
            a.elevationM != null && b.elevationM != null -> a.elevationM + (b.elevationM - a.elevationM) * t
            else -> nearer.elevationM
        }
        return RouteProfilePoint(
            fraction = clamped,
            distanceMeters = a.distanceMeters + (b.distanceMeters - a.distanceMeters) * t,
            position = Geo.interpolate(a.position, b.position, t),
            elevationM = ele,
            speedKmh = a.speedKmh + (b.speedKmh - a.speedKmh) * t,
            activity = nearer.activity,
            halted = nearer.halted,
        )
    }
}

/** Pure calculator for route elevation and speed profiles. */
object RouteProfileBuilder {
    const val DEFAULT_SAMPLES = 96
    const val DEFAULT_ELEVATION_SAMPLES = 48

    fun hasElevation(path: List<RoutePoint>): Boolean =
        path.count { it.ele != null && it.ele.isFinite() } >= 2

    /** Evenly spaced path indices including both endpoints for efficient terrain elevation lookup. */
    fun sampleIndices(size: Int, maxSamples: Int = DEFAULT_ELEVATION_SAMPLES): List<Int> {
        if (size <= 0 || maxSamples <= 0) return emptyList()
        if (size == 1 || maxSamples == 1) return listOf(0)
        if (size <= maxSamples) return (0 until size).toList()
        val result = ArrayList<Int>(maxSamples)
        var prev = -1
        for (i in 0 until maxSamples) {
            val idx = ((i.toDouble() / (maxSamples - 1)) * (size - 1)).roundToInt().coerceIn(0, size - 1)
            if (idx > prev) {
                result += idx
                prev = idx
            }
        }
        if (result.last() != size - 1) result += size - 1
        return result
    }

    /** Fills elevation values across [path] by interpolating between [sampled] vertex heights along distance. */
    fun interpolateElevations(path: List<RoutePoint>, sampled: Map<Int, Double>): List<RoutePoint> {
        if (path.size < 2) return path
        val valid = sampled.entries
            .filter { (i, v) -> i in path.indices && v.isFinite() }
            .sortedBy { it.key }
        if (valid.size < 2) return path

        val cumulative = cumulativeMeters(path)
        var cursor = 0
        return path.mapIndexed { idx, pt ->
            val direct = sampled[idx]?.takeIf { it.isFinite() }
            val ele = when {
                direct != null -> direct
                idx <= valid.first().key -> valid.first().value
                idx >= valid.last().key -> valid.last().value
                else -> {
                    while (cursor + 1 < valid.lastIndex && valid[cursor + 1].key < idx) cursor++
                    val a = valid[cursor]
                    val b = valid[cursor + 1]
                    val spanDist = cumulative[b.key] - cumulative[a.key]
                    val t = if (spanDist > 0.0) {
                        ((cumulative[idx] - cumulative[a.key]) / spanDist).coerceIn(0.0, 1.0)
                    } else {
                        ((idx - a.key).toDouble() / (b.key - a.key).coerceAtLeast(1)).coerceIn(0.0, 1.0)
                    }
                    a.value + (b.value - a.value) * t
                }
            }
            pt.copy(ele = ele)
        }
    }

    /** Builds a resampled [RouteProfile] for [path], incorporating realistic [trip] speeds when active. */
    fun build(
        path: List<RoutePoint>,
        trip: Trip? = null,
        realistic: Boolean = true,
        speedKmh: Double = 5.0,
        sampleCount: Int = DEFAULT_SAMPLES,
    ): RouteProfile? {
        val allValid = path.all { Geo.isValid(it.lat, it.lng) }
        val activeTrip = if (allValid) trip?.takeIf { realistic && it.fits(path) } else null
        val safePath = if (allValid) path else path.filter { Geo.isValid(it.lat, it.lng) }
        if (safePath.size < 2) return null
        val cumulative = cumulativeMeters(safePath)
        val total = cumulative.last()
        if (!total.isFinite() || total <= 0.0) return null

        val count = sampleCount.coerceIn(2, 240)
        val knownEle = ArrayList<Pair<Double, Double>>()
        for (i in safePath.indices) {
            val ele = safePath[i].ele
            if (ele != null && ele.isFinite()) knownEle += cumulative[i] to ele
        }
        val hasEle = knownEle.size >= 2

        val timeline = activeTrip?.let { Timeline(safePath, it) }
        val steadyKmh = if (speedKmh.isFinite() && speedKmh > 0.0) speedKmh else 0.0

        val interiorHalts = if (activeTrip != null) {
            activeTrip.halts
                .filter { it.seconds > 0.0 && it.at in 1 until safePath.lastIndex }
                .distinctBy { it.at }
                .map { cumulative[it.at] }
                .sorted()
        } else {
            emptyList()
        }
        val halfStep = total / (2.0 * (count - 1))

        val points = ArrayList<RouteProfilePoint>(count)
        var segIdx = 0
        var eleCursor = 0
        var haltCursor = 0
        for (s in 0 until count) {
            val fraction = s.toFloat() / (count - 1)
            val d = if (s == count - 1) total else total * fraction
            while (segIdx + 1 < safePath.lastIndex && cumulative[segIdx + 1] < d) segIdx++
            val segLen = cumulative[segIdx + 1] - cumulative[segIdx]
            val segT = if (segLen > 0.0) ((d - cumulative[segIdx]) / segLen).coerceIn(0.0, 1.0) else 0.0
            val pos = Geo.interpolate(safePath[segIdx].latLng, safePath[segIdx + 1].latLng, segT)

            val ele = if (hasEle) {
                while (eleCursor + 1 < knownEle.lastIndex && knownEle[eleCursor + 1].first < d) eleCursor++
                interpolatePair(knownEle, eleCursor, d)
            } else {
                null
            }

            val speedValue: Double
            val activity: String?
            val halted: Boolean
            if (timeline != null) {
                val t = timeline.secondsAt(d)
                while (haltCursor < interiorHalts.size && interiorHalts[haltCursor] < d - halfStep) haltCursor++
                val nearHalt = s in 1 until count - 1 &&
                    haltCursor < interiorHalts.size &&
                    interiorHalts[haltCursor] <= d + halfStep
                if (nearHalt) {
                    speedValue = 0.0
                    halted = true
                    activity = timeline.activityAt(t)
                } else {
                    speedValue = (timeline.speedAt(t) * 3.6).coerceAtLeast(0.0)
                    halted = false
                    activity = timeline.activityAt(t)
                }
            } else {
                speedValue = steadyKmh
                activity = null
                halted = false
            }

            points += RouteProfilePoint(
                fraction = fraction,
                distanceMeters = d,
                position = pos,
                elevationM = ele,
                speedKmh = speedValue,
                activity = activity,
                halted = halted,
            )
        }

        val elevationSummary = if (hasEle) {
            var minM = Double.POSITIVE_INFINITY
            var maxM = Double.NEGATIVE_INFINITY
            for ((_, e) in knownEle) {
                if (e < minM) minM = e
                if (e > maxM) maxM = e
            }
            val (gainM, lossM) = climb(knownEle.map { it.second })
            ElevationSummary(minM = minM, maxM = maxM, gainM = gainM, lossM = lossM)
        } else {
            null
        }

        val avgKmh = if (timeline != null && timeline.seconds.isFinite() && timeline.seconds > 0.0) {
            (total / timeline.seconds) * 3.6
        } else {
            steadyKmh
        }
        val maxKmh = points.maxOf { it.speedKmh }
        val minKmh = points.minOf { it.speedKmh }
        val speedSummary = SpeedSummary(
            avgKmh = avgKmh,
            maxKmh = maxKmh,
            minKmh = minKmh,
            halts = interiorHalts.size,
            realistic = timeline != null,
        )

        return RouteProfile(
            totalMeters = total,
            points = points,
            elevation = elevationSummary,
            speed = speedSummary,
        )
    }

    private fun cumulativeMeters(path: List<RoutePoint>): DoubleArray {
        val cumulative = DoubleArray(path.size)
        for (i in 1 until path.size) {
            val a = path[i - 1]
            val b = path[i]
            val d = if (Geo.isValid(a.lat, a.lng) && Geo.isValid(b.lat, b.lng)) Geo.distance(a.latLng, b.latLng) else 0.0
            cumulative[i] = cumulative[i - 1] + if (d.isFinite()) d else 0.0
        }
        return cumulative
    }

    private fun interpolatePair(known: List<Pair<Double, Double>>, cursor: Int, d: Double): Double {
        if (d <= known.first().first) return known.first().second
        if (d >= known.last().first) return known.last().second
        val a = known[cursor]
        val b = known[(cursor + 1).coerceAtMost(known.lastIndex)]
        val span = b.first - a.first
        if (span <= 0.0) return a.second
        val t = ((d - a.first) / span).coerceIn(0.0, 1.0)
        return a.second + (b.second - a.second) * t
    }

    /** Maps a lap fraction (0..1) from [RouteSimulator] to a chart path fraction (0..1). */
    fun chartFractionForLap(lapFraction: Float, loop: LoopMode, pathMeters: Double, lapMeters: Double): Float {
        val f = if (lapFraction.isFinite()) lapFraction.coerceIn(0f, 1f) else 0f
        return when (loop) {
            LoopMode.ONCE -> f
            LoopMode.PING_PONG -> (if (f <= 0.5f) f * 2f else (1f - f) * 2f).coerceIn(0f, 1f)
            LoopMode.LOOP -> {
                if (pathMeters <= 0.0 || lapMeters <= 0.0) return f
                ((f * lapMeters) / pathMeters).toFloat().coerceIn(0f, 1f)
            }
        }
    }

    /** Maps a chart path fraction (0..1) back to a lap fraction (0..1), preserving ping-pong leg direction. */
    fun lapFractionFromChart(
        chartFraction: Float,
        currentLapFraction: Float,
        loop: LoopMode,
        pathMeters: Double,
        lapMeters: Double,
    ): Float {
        val f = if (chartFraction.isFinite()) chartFraction.coerceIn(0f, 1f) else 0f
        return when (loop) {
            LoopMode.ONCE -> f
            LoopMode.PING_PONG -> {
                val returning = currentLapFraction.isFinite() && currentLapFraction > 0.5f
                (if (returning) 1f - f * 0.5f else f * 0.5f).coerceIn(0f, 1f)
            }
            LoopMode.LOOP -> {
                if (pathMeters <= 0.0 || lapMeters <= 0.0) return f
                ((f * pathMeters) / lapMeters).toFloat().coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Total climb and descent in metres. Only turns of [CLIMB_STEP_M] or more count, as the small
     * errors of a recorded track would otherwise add up to hundreds of metres on flat ground.
     */
    internal fun climb(elevations: List<Double>): Pair<Double, Double> {
        var gain = 0.0
        var loss = 0.0
        var from = elevations.firstOrNull() ?: return 0.0 to 0.0
        var furthest = from
        var direction = 0
        fun close() {
            if (direction > 0) gain += furthest - from else loss += from - furthest
        }
        var low = from
        var high = from
        for (e in elevations) {
            if (direction == 0) {
                low = minOf(low, e)
                high = maxOf(high, e)
                if (high - low < CLIMB_STEP_M) continue
                direction = if (e == high) 1 else -1
                from = if (direction > 0) low else high
                furthest = e
            } else if ((e - furthest) * direction >= 0) {
                furthest = e
            } else if ((furthest - e) * direction >= CLIMB_STEP_M) {
                close()
                from = furthest
                furthest = e
                direction = -direction
            }
        }
        if (direction != 0) close()
        return gain to loss
    }

    private const val CLIMB_STEP_M = 3.0
}
