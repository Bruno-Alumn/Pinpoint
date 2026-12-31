package io.github.brunoalumn.pinpoint.core

import kotlinx.serialization.Serializable
import kotlin.math.floor

@Serializable
enum class LoopMode { ONCE, LOOP, PING_PONG }

/** How much of a lap is behind. [time] tells a wait that has just begun from one that is nearly over, if there is a timeline. */
@Serializable
data class RouteProgress(val distance: Double, val time: Double? = null) {
    val isValid: Boolean get() = distance in 0.0..1.0 && (time == null || time in 0.0..1.0)
}

data class RouteFix(
    val position: LatLng,
    val bearing: Double,
    val speedMps: Double,
    val elevation: Double?,
    /** Metres covered in the current lap, and metres left in it. */
    val travelled: Double,
    val remaining: Double,
    val lap: Int,
    val finished: Boolean,
    val remainingSeconds: Double = 0.0,
    /** What is happening on a trip with a timeline, such as "On bus 25". */
    val activity: String? = null,
)

/**
 * Moves a point along a path at a caller-supplied speed. Time comes in through [step], so the
 * simulator holds no clock and a late tick simply covers more ground. With a [timeline] it can
 * also follow that instead of a fixed speed.
 */
class RouteSimulator(points: List<RoutePoint>, loop: LoopMode = LoopMode.ONCE, private val timeline: Timeline? = null) {
    private val path: List<RoutePoint> = buildList {
        for (p in points) {
            if (!Geo.isValid(p.lat, p.lng)) continue
            if (isEmpty() || Geo.distance(last().latLng, p.latLng) > 0.0) add(p)
        }
    }
    private val cumulative = DoubleArray(path.size)
    private val elevations = DoubleArray(path.size) { Double.NaN }
    private val closing: Double

    /** Metres from the first point to the last. */
    val totalMeters: Double

    /** Metres in one lap. Looping over an open path includes the leg back to the start. */
    val lapMeters: Double
        get() = when (loop) {
            LoopMode.ONCE -> totalMeters
            LoopMode.LOOP -> totalMeters + closing
            LoopMode.PING_PONG -> totalMeters * 2
        }

    var paused = false
        private set
    var finished = false
        private set
    private var lap = 1

    // Metres into the current lap. On the way back in ping-pong this exceeds totalMeters.
    private var phase = 0.0

    // Seconds into the current lap while following the timeline.
    private var clock: Double? = null

    var loop: LoopMode = loop
        set(value) {
            if (value == field) return
            val here = if (field == LoopMode.PING_PONG && phase > totalMeters) 2 * totalMeters - phase else phase
            field = value
            phase = here.coerceIn(0.0, totalMeters)
            clock = null
            if (value != LoopMode.ONCE) finished = false
        }

    init {
        require(path.isNotEmpty()) { "A route needs at least one point" }
        for (i in 1 until path.size) {
            cumulative[i] = cumulative[i - 1] + Geo.distance(path[i - 1].latLng, path[i].latLng)
        }
        totalMeters = cumulative.last()
        closing = Geo.distance(path.last().latLng, path.first().latLng)
        // Copy finite elevations and linearly bridge interior null gaps along cumulative distance.
        for (i in path.indices) {
            val e = path[i].ele
            if (e != null && e.isFinite()) elevations[i] = e
        }
        var lastKnown = -1
        for (i in path.indices) {
            if (!elevations[i].isNaN()) {
                if (lastKnown >= 0 && i - lastKnown > 1) {
                    val span = cumulative[i] - cumulative[lastKnown]
                    val startEle = elevations[lastKnown]
                    val endEle = elevations[i]
                    for (k in lastKnown + 1 until i) {
                        val frac = if (span > 0.0) ((cumulative[k] - cumulative[lastKnown]) / span).coerceIn(0.0, 1.0)
                        else (k - lastKnown).toDouble() / (i - lastKnown)
                        elevations[k] = startEle + (endEle - startEle) * frac
                    }
                }
                lastKnown = i
            }
        }
    }

    fun pause() {
        paused = true
    }

    fun resume() {
        paused = false
    }

    fun restart() {
        phase = 0.0
        clock = null
        lap = 1
        finished = false
        paused = false
    }

    /** Non-mutating snapshot at [fraction] (0..1) of the current lap. */
    fun preview(fraction: Double, speedMps: Double?): RouteFix {
        val clamped = if (fraction.isFinite()) fraction.coerceIn(0.0, 1.0)
        else if (lapMeters > 0.0) (phase / lapMeters).coerceIn(0.0, 1.0) else 0.0
        val targetPhase = lapMeters * clamped
        val atEnd = loop == LoopMode.ONCE && clamped >= 1.0
        return evaluate(targetPhase, atEnd, speedMps).first
    }

    /** Jumps to [fraction] (0..1) of the current lap and returns the resulting fix. */
    fun seek(fraction: Double, speedMps: Double?): RouteFix {
        if (!fraction.isFinite()) return step(0.0, speedMps)
        val clamped = fraction.coerceIn(0.0, 1.0)
        val targetPhase = lapMeters * clamped
        val atEnd = loop == LoopMode.ONCE && clamped >= 1.0
        val (result, targetClock) = evaluate(targetPhase, atEnd, speedMps)
        phase = targetPhase
        finished = atEnd
        clock = targetClock
        return result
    }

    /** Null where there is no distance to cover. */
    fun progress(): RouteProgress? {
        if (lapMeters <= 0.0) return null
        val seconds = timeline?.let(::lapSeconds)?.takeIf { it.isFinite() && it > 0.0 }
        return RouteProgress(
            (phase / lapMeters).coerceIn(0.0, 1.0),
            clock?.let { t -> seconds?.let { (t / it).coerceIn(0.0, 1.0) } },
        )
    }

    /** Goes on from [progress]. Just short of the end, so that a route still arrives by itself. */
    fun goOn(progress: RouteProgress, speedMps: Double?): RouteFix {
        val seconds = timeline?.let(::lapSeconds)?.takeIf { it.isFinite() && it > 0.0 }
        if (speedMps != null || progress.time == null || seconds == null || totalMeters <= 0.0) {
            return seek(progress.distance.coerceIn(0.0, ALMOST_THERE), speedMps)
        }
        finished = false
        clock = progress.time.coerceIn(0.0, ALMOST_THERE) * seconds
        return step(0.0, null)
    }

    private fun lapSeconds(line: Timeline): Double = when (loop) {
        LoopMode.ONCE -> line.seconds
        LoopMode.LOOP -> if (closing > 0.0) line.seconds + closing / (totalMeters / line.seconds) else line.seconds
        LoopMode.PING_PONG -> line.seconds * 2
    }

    private fun evaluate(targetPhase: Double, atEnd: Boolean, speedMps: Double?): Pair<RouteFix, Double?> {
        if (speedMps == null) {
            val line = checkNotNull(timeline) { "No timeline to follow" }
            val end = line.seconds
            if (!end.isFinite() || end <= 0.0 || totalMeters <= 0.0) {
                return fixAt(0.0, 0.0, atEnd).copy(remainingSeconds = 0.0, activity = line.activityAt(0.0)) to 0.0
            }
            val average = totalMeters / end
            val lapSeconds = lapSeconds(line)
            val t = when {
                targetPhase <= totalMeters -> line.secondsAt(targetPhase)
                loop == LoopMode.PING_PONG -> 2 * end - line.secondsAt(2 * totalMeters - targetPhase)
                else -> end + (targetPhase - totalMeters) / average
            }.coerceIn(0.0, lapSeconds)
            val mirrored = if (t > end && loop == LoopMode.PING_PONG) 2 * end - t else t
            val closingIn = mirrored > end
            val speed = if (paused || atEnd) 0.0 else if (closingIn) average else line.speedAt(mirrored)
            val result = fixAt(targetPhase, speed, atEnd).copy(
                remainingSeconds = (lapSeconds - t).coerceAtLeast(0.0),
                activity = if (closingIn) null else line.activityAt(mirrored),
            )
            return result to t
        }
        val speed = if (speedMps.isFinite() && speedMps > 0.0) speedMps else 0.0
        val moving = !paused && !atEnd && totalMeters > 0.0 && speed > 0.0
        val left = if (speed > 0.0) (lapMeters - targetPhase).coerceAtLeast(0.0) / speed else 0.0
        return fixAt(targetPhase, if (moving) speed else 0.0, atEnd).copy(remainingSeconds = left) to null
    }

    /** Advances by [dtSeconds] at [speedMps], or along the timeline if null, and reports where that leaves us. */
    fun step(dtSeconds: Double, speedMps: Double?): RouteFix {
        val dt = if (dtSeconds.isFinite() && dtSeconds > 0.0) dtSeconds else 0.0
        if (speedMps == null) return follow(checkNotNull(timeline) { "No timeline to follow" }, dt)
        clock = null
        if (totalMeters <= 0.0) {
            if (!paused && !finished && loop == LoopMode.ONCE) finished = true
            return fix(0.0).copy(remainingSeconds = 0.0)
        }
        val speed = if (speedMps.isFinite() && speedMps > 0.0) speedMps else 0.0
        val moving = !paused && !finished && totalMeters > 0.0 && speed > 0.0
        if (moving && dt > 0.0) {
            phase += speed * dt
            val length = lapMeters
            if (length <= 0.0) {
                phase = 0.0
                if (loop == LoopMode.ONCE) finished = true
            } else if (loop == LoopMode.ONCE) {
                if (phase >= length) {
                    phase = length
                    finished = true
                }
            } else if (phase >= length) {
                val ratio = phase / length
                val added = if (ratio.isFinite()) floor(ratio).toLong().coerceIn(0L, Int.MAX_VALUE.toLong()) else Int.MAX_VALUE.toLong()
                lap = (lap.toLong() + added).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                phase %= length
                if (!phase.isFinite() || phase < 0.0) phase = 0.0
            }
        }
        val left = if (speed > 0.0) (lapMeters - phase).coerceAtLeast(0.0) / speed else 0.0
        return fix(if (moving && !finished) speed else 0.0).copy(remainingSeconds = left)
    }

    private fun follow(line: Timeline, dt: Double): RouteFix {
        val end = line.seconds
        if (!end.isFinite() || end <= 0.0 || totalMeters <= 0.0) {
            if (!paused && !finished && loop == LoopMode.ONCE) finished = true
            return fix(0.0).copy(remainingSeconds = 0.0, activity = line.activityAt(0.0))
        }
        val average = totalMeters / end
        val lapSeconds = lapSeconds(line)
        var t = clock ?: when {
            phase <= totalMeters -> line.secondsAt(phase)
            loop == LoopMode.PING_PONG -> 2 * end - line.secondsAt(2 * totalMeters - phase)
            else -> end + (phase - totalMeters) / average
        }
        if (!paused && !finished && dt > 0.0) {
            t += dt
            if (t >= lapSeconds) {
                if (loop == LoopMode.ONCE) {
                    t = end
                    finished = true
                } else {
                    val ratio = t / lapSeconds
                    val added = if (ratio.isFinite()) floor(ratio).toLong().coerceIn(0L, Int.MAX_VALUE.toLong()) else Int.MAX_VALUE.toLong()
                    lap = (lap.toLong() + added).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    t %= lapSeconds
                    if (!t.isFinite() || t < 0.0) t = 0.0
                }
            }
        }
        clock = t
        val mirrored = if (t > end && loop == LoopMode.PING_PONG) 2 * end - t else t
        val closingIn = mirrored > end
        phase = when {
            closingIn -> totalMeters + (t - end) * average
            t > end -> (2 * totalMeters - line.metersAt(mirrored).coerceIn(0.0, totalMeters)).coerceIn(totalMeters, 2 * totalMeters)
            else -> line.metersAt(t).coerceIn(0.0, totalMeters)
        }
        val speed = if (paused || finished) 0.0 else if (closingIn) average else line.speedAt(mirrored)
        return fix(speed).copy(
            remainingSeconds = (lapSeconds - t).coerceAtLeast(0.0),
            activity = if (closingIn) null else line.activityAt(mirrored),
        )
    }

    private fun fix(speed: Double): RouteFix = fixAt(phase, speed, finished)

    private fun fixAt(phaseValue: Double, speed: Double, isFinished: Boolean): RouteFix {
        val returning = loop == LoopMode.PING_PONG && phaseValue > totalMeters
        val along = if (returning) 2 * totalMeters - phaseValue else phaseValue
        val position: LatLng
        val bearing: Double
        val elevation: Double?
        if (path.size == 1) {
            position = path[0].latLng
            bearing = 0.0
            elevation = eleAt(0)
        } else if (along > totalMeters && closing > 0.0) {
            val a = path.last()
            val b = path.first()
            val t = ((along - totalMeters) / closing).coerceIn(0.0, 1.0)
            position = Geo.interpolate(a.latLng, b.latLng, t)
            bearing = Geo.bearing(a.latLng, b.latLng)
            elevation = mix(eleAt(path.lastIndex), eleAt(0), t)
        } else {
            val clamped = along.coerceIn(0.0, totalMeters)
            val i = segmentAt(clamped, returning)
            val a = path[i]
            val b = path[i + 1]
            val segLen = cumulative[i + 1] - cumulative[i]
            val t = if (segLen > 0.0) ((clamped - cumulative[i]) / segLen).coerceIn(0.0, 1.0) else 0.0
            position = Geo.interpolate(a.latLng, b.latLng, t)
            bearing = if (returning) Geo.bearing(b.latLng, a.latLng) else Geo.bearing(a.latLng, b.latLng)
            elevation = mix(eleAt(i), eleAt(i + 1), t)
        }
        return RouteFix(position, bearing, speed, elevation, phaseValue, (lapMeters - phaseValue).coerceAtLeast(0.0), lap, isFinished)
    }

    private fun eleAt(index: Int): Double? = elevations[index].takeIf { it.isFinite() }

    /** Index of the segment containing [along]. On a vertex, picks the segment being entered. */
    private fun segmentAt(along: Double, returning: Boolean): Int {
        val found = cumulative.binarySearch(along)
        val i = when {
            found >= 0 -> if (returning) found - 1 else found
            else -> -found - 2
        }
        return i.coerceIn(0, path.size - 2)
    }

    private fun mix(a: Double?, b: Double?, t: Double): Double? {
        val fa = a?.takeIf { it.isFinite() }
        val fb = b?.takeIf { it.isFinite() }
        return if (fa != null && fb != null) fa + (fb - fa) * t else fa ?: fb
    }
}

private const val ALMOST_THERE = 0.9999
