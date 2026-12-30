package io.github.brunoalumn.pinpoint.core

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A path together with the way it is travelled. */
data class PlannedTrip(val path: List<RoutePoint>, val trip: Trip) {
    val timeline by lazy { Timeline(path, trip) }
}

/** A stop a vehicle calls at. Times are seconds since the start of the trip. */
data class Call(val at: LatLng, val arrives: Double, val departs: Double)

/** Puts a trip together leg by leg, keeping to a timetable where there is one. */
class TripBuilder {
    private val path = ArrayList<RoutePoint>()
    private val limits = ArrayList<Double>()
    private val halts = ArrayList<Halt>()
    private val legs = ArrayList<TripLeg>()

    /** Seconds since the start of the trip. */
    var clock = 0.0
        private set

    /**
     * A leg along streets at the speeds the router expects on them. The routers know nothing of
     * traffic lights, so some of the [junctions] get a wait. Which ones, and how long, follows
     * from their position, so the same way always takes the same time.
     */
    fun road(mode: TravelMode, points: List<RoutePoint>, speeds: List<Double>, junctions: Set<RoutePoint>) = leg(TripLeg(mode, 0, 0)) {
        val waits = when (mode) {
            TravelMode.WALK -> Waits(150.0, 35, 4..25)
            TravelMode.CYCLE -> Waits(250.0, 35, 5..30)
            else -> Waits(250.0, 45, 8..40)
        }
        val start = path.size
        var sinceWait = 0.0
        points.forEachIndexed { i, p ->
            val before = path.lastOrNull()
            val segSpeed = speeds.getOrElse(i - 1) { mode.cruise }.let { if (it.isFinite() && it > 0.0) it else mode.cruise }
            if (!append(p, segSpeed) || before == null) return@forEachIndexed
            sinceWait += Geo.distance(before.latLng, p.latLng)
            // Nobody waits at a light on a motorway, or on the doorstep of the destination.
            if (i == points.lastIndex || sinceWait < waits.apart || p !in junctions || segSpeed > 17) return@forEachIndexed
            val dice = dice(p)
            if (dice % 100 < waits.percent) {
                halts += Halt(path.lastIndex, (waits.seconds.first + dice / 100 % (waits.seconds.last - waits.seconds.first + 1)).toDouble())
                sinceWait = 0.0
            }
        }
        // Both ends in the same spot leave a single point, which is no way to travel.
        if (path.size > start && path.size > 1) clock = Timeline(path.toList(), Trip(listOf(TripLeg(mode, 0, path.lastIndex)), limits, halts)).seconds
    }

    private class Waits(val apart: Double, val percent: Int, val seconds: IntRange)

    private fun dice(p: RoutePoint): Int {
        val h = ((p.lat * 1e5).roundToInt() * 73_856_093) xor ((p.lng * 1e5).roundToInt() * 19_349_663)
        return (h xor (h ushr 15)) and 0x7fffffff
    }

    /** On foot to a stop, or between two. Whatever time is left over is spent waiting there. */
    fun walk(points: List<RoutePoint>, departs: Double, arrives: Double) = leg(TripLeg(TravelMode.WALK, 0, 0)) {
        if (departs.isFinite()) waitUntil(departs)
        val line = distinct(listOfNotNull(path.lastOrNull()) + points)
        val span = if (arrives.isFinite()) max(arrives - clock, 1.0) else 1.0
        val pace = (Geo.length(line) / span * 1.05).coerceIn(1.15, 1.7)
        run(line, TravelMode.WALK, pace, null)
    }

    /**
     * A ride that calls at [calls] on its way. It aims for the timetable: with time to spare it
     * goes slower, sits in traffic or waits at the stop, and when late it does its best.
     */
    fun ride(template: TripLeg, points: List<RoutePoint>, departs: Double, arrives: Double, calls: List<Call>) = leg(template) {
        val mode = template.mode
        if (departs.isFinite()) waitUntil(departs)
        val seed = distinct(listOfNotNull(path.lastOrNull()) + points)
        if (seed.isEmpty()) return@leg
        val (line, marks) = withStops(seed, calls.map { it.at })
        val cuts = listOf(0) + marks + line.lastIndex
        val span = if (arrives.isFinite()) max(arrives - clock, 60.0) else 60.0
        val cruise = max(mode.cruise, 1.35 * Geo.length(line) / span)
        for (k in 0 until cuts.lastIndex) {
            val call = calls.getOrNull(k)
            val hop = line.subList(cuts[k], cuts[k + 1] + 1)
            if (hop.size > 1) {
                val due = if (call == null) arrives else min(call.arrives, call.departs - mode.dwell)
                val available = due - clock
                val limit = paceFor(hop, mode, cruise, available)
                val spare = available - time(hop, mode, limit, null)
                val streets = mode == TravelMode.BUS || mode == TravelMode.TRAM
                // Before a further stop, part of the spare time is better spent there with the doors open.
                val share = if (call == null) spare else spare / 2
                val jam = if (streets && spare > 20 && hop.size > 2) Halt(hop.size / 2, min(share, 45.0)) else null
                run(hop, mode, limit, jam)
            }
            if (call != null) hold(max(mode.dwell, call.departs - clock))
        }
    }

    fun build(): PlannedTrip? = if (path.size < 2) null else PlannedTrip(
        path,
        Trip(
            legs,
            limits.map { raw -> if (raw.isFinite() && raw > 0.0) ((raw * 100).roundToInt() / 100.0).coerceAtLeast(0.3) else 1.35 },
            halts,
        ),
    )

    /** Runs [add], then records what it added as one leg. */
    private fun leg(template: TripLeg, add: () -> Unit) {
        val from = max(path.lastIndex, 0)
        val started = clock
        add()
        if (path.lastIndex > from) legs += template.copy(from = from, to = path.lastIndex, seconds = clock - started)
    }

    private fun append(p: RoutePoint, limit: Double): Boolean {
        if (!Geo.isValid(p.lat, p.lng)) return false
        val last = path.lastOrNull()
        if (last != null) {
            if (Geo.distance(last.latLng, p.latLng) <= 0.0) return false
            limits += limit
        }
        return path.add(p)
    }

    private fun run(line: List<RoutePoint>, mode: TravelMode, limit: Double, halt: Halt?) {
        if (line.size < 2) {
            line.forEach { append(it, limit) }
            return
        }
        clock += time(line, mode, limit, halt)
        if (path.isEmpty()) append(line.first(), limit)
        val base = path.lastIndex
        for (p in line.drop(1)) append(p, limit)
        if (halt != null) halts += halt.copy(at = base + halt.at)
    }

    private fun waitUntil(t: Double) {
        if (path.isNotEmpty() && t > clock) hold(t - clock)
    }

    private fun hold(seconds: Double) {
        if (path.isEmpty() || !seconds.isFinite() || seconds <= 0.0) return
        halts += Halt(path.lastIndex, seconds)
        clock += seconds
    }

    private fun time(line: List<RoutePoint>, mode: TravelMode, limit: Double, halt: Halt?): Double =
        Timeline(line, Trip(listOf(TripLeg(mode, 0, line.lastIndex)), List(line.size - 1) { limit }, listOfNotNull(halt))).seconds

    /** The speed that covers [hop] in [available] seconds, without dawdling or speeding. */
    private fun paceFor(hop: List<RoutePoint>, mode: TravelMode, cruise: Double, available: Double): Double {
        var fast = cruise
        var slow = cruise * 0.6
        if (time(hop, mode, fast, null) >= available) return fast
        if (time(hop, mode, slow, null) <= available) return slow
        repeat(12) {
            val mid = (fast + slow) / 2
            if (time(hop, mode, mid, null) > available) slow = mid else fast = mid
        }
        return fast
    }

    companion object {
        private fun distinct(points: List<RoutePoint>): List<RoutePoint> = buildList {
            for (p in points) if (Geo.isValid(p.lat, p.lng) && (isEmpty() || Geo.distance(last().latLng, p.latLng) > 0.0)) add(p)
        }

        /** Adds a point to [line] beside each stop, in order, and says where they ended up. */
        internal fun withStops(line: List<RoutePoint>, stops: List<LatLng>): Pair<List<RoutePoint>, List<Int>> {
            if (line.isEmpty()) return emptyList<RoutePoint>() to emptyList()
            val out = line.toMutableList()
            val marks = ArrayList<Int>()
            var from = 0
            for (stop in stops) {
                val scale = cos(Math.toRadians(stop.lat.coerceIn(-89.0, 89.0))) * METERS_PER_DEGREE
                var best = Double.MAX_VALUE
                var segment = -1
                var along = 0.0
                for (i in from until out.lastIndex) {
                    val ax = Geo.normalizeLng(out[i].lng - stop.lng) * scale
                    val ay = (out[i].lat - stop.lat) * METERS_PER_DEGREE
                    val dx = Geo.normalizeLng(out[i + 1].lng - out[i].lng) * scale
                    val dy = (out[i + 1].lat - out[i].lat) * METERS_PER_DEGREE
                    val lenSq = dx * dx + dy * dy
                    val t = if (lenSq <= 0.0) 0.0 else (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0)
                    val d = hypot(ax + dx * t, ay + dy * t)
                    if (d < best) {
                        best = d
                        segment = i
                        along = t
                    }
                    // Lines that double back pass a stop twice. The first time counts.
                    if (best < 40 && d > best + 80) break
                }
                if (segment < 0) {
                    marks += from
                    continue
                }
                val a = out[segment]
                val b = out[segment + 1]
                val length = Geo.distance(a.latLng, b.latLng)
                from = when {
                    length * along < 1 -> segment
                    length * (1 - along) < 1 -> segment + 1
                    else -> {
                        val p = Geo.interpolate(a.latLng, b.latLng, along)
                        out.add(segment + 1, RoutePoint(p.lat, p.lng))
                        segment + 1
                    }
                }
                marks += from
            }
            return out to marks
        }

        private const val METERS_PER_DEGREE = 111_320.0
    }
}
