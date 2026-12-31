package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.Call
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.PlannedTrip
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripBuilder
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.TravelProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class DirectionsMode(val label: String, val kmh: Double) {
    DRIVE("Drive", 60.0), TRANSIT("Transit", 20.0), WALK("Walk", 5.0), CYCLE("Cycle", 20.0)
}

/** One suggested way to get there. */
class Suggestion(
    val mode: DirectionsMode,
    val planned: PlannedTrip,
    /** The streets that set this way apart. Empty for public transport. */
    val via: String = "",
    /** Local times at both ends, for journeys tied to a timetable. */
    val departs: String? = null,
    val arrives: String? = null,
    /** When a timetabled journey sets off, in epoch milliseconds. */
    val startsAt: Long? = null,
) {
    fun toRoute(name: String, destination: String?, linger: Boolean = false): SavedRoute {
        val path = planned.path.let { it.dropLast(1) + it.last().copy(name = destination) }
        return SavedRoute("", name, track = path, path = path, speedKmh = mode.kmh, trip = planned.trip, linger = linger)
    }

    val meters: Double get() = planned.timeline.meters
    val seconds: Double get() = planned.timeline.seconds
}

/**
 * Suggested routes between two or more places. Streets come from the same OSRM servers as road snapping,
 * public transport from Transitous, which gathers the open timetables of agencies worldwide.
 */
class Directions(
    private val fetch: suspend (String) -> String = {
        Http.get(it, timeoutMs = 20_000, maxBytes = MAX_RESPONSE_BYTES).decodeToString()
    },
) {

    /** Best first, or empty when there is no way. Throws [IOException] when offline. */
    suspend fun suggest(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long? = null): List<Suggestion> =
        suggest(listOf(from, to), mode, departAt)

    /** Best first across an ordered list of stops (origin, optional intermediate stops, destination). */
    suspend fun suggest(waypoints: List<LatLng>, mode: DirectionsMode, departAt: Long? = null): List<Suggestion> {
        val valid = waypoints.filter { Geo.isValid(it.lat, it.lng) }
        if (valid.size < 2) return emptyList()
        val stops = if (valid.size == 2) {
            valid
        } else {
            val deduped = buildList {
                for (p in valid) if (isEmpty() || Geo.distance(last(), p) >= 1.0) add(p)
            }
            if (deduped.size >= 2) deduped else listOf(valid.first(), valid.last())
        }
        if (mode == DirectionsMode.TRANSIT) {
            return if (stops.size == 2) {
                suggestTransitPair(stops[0], stops[1], departAt)
            } else {
                suggestMultiStopTransit(stops, departAt)
            }
        }
        val coords = stops.joinToString(";") { "${it.lng},${it.lat}" }
        val alts = if (stops.size == 2) "&alternatives=2" else ""
        val url = "${RoutePlanner.server(profile(mode))}/$coords" +
            "?overview=full&geometries=geojson$alts&annotations=speed&steps=true"
        val body = try {
            fetch(url)
        } catch (e: HttpStatusException) {
            // OSRM answers 400 when no road connects the stops.
            if (e.code == 400) return emptyList() else throw e
        }
        return withContext(Dispatchers.Default) {
            try {
                roads(body, mode)
            } catch (e: SerializationException) {
                throw IOException("Unexpected answer", e)
            } catch (e: DateTimeException) {
                throw IOException("Unexpected answer", e)
            } catch (e: IllegalArgumentException) {
                throw IOException("Unexpected answer", e)
            }
        }
    }

    private suspend fun suggestTransitPair(from: LatLng, to: LatLng, departAt: Long?): List<Suggestion> {
        val url = transitUrl(from, to, departAt)
        val body = try {
            fetch(url)
        } catch (e: HttpStatusException) {
            if (e.code == 400 || e.code == 422) return emptyList() else throw e
        }
        return withContext(Dispatchers.Default) {
            try {
                transit(body)
            } catch (e: SerializationException) {
                throw IOException("Unexpected answer", e)
            } catch (e: DateTimeException) {
                throw IOException("Unexpected answer", e)
            } catch (e: IllegalArgumentException) {
                throw IOException("Unexpected answer", e)
            }
        }
    }

    /**
     * Chains point-to-point Transitous queries across intermediate stops so each leg departs
     * at or after the previous leg's arrival, then stitches them into one continuous timetable trip.
     */
    private suspend fun suggestMultiStopTransit(stops: List<LatLng>, departAt: Long?): List<Suggestion> {
        val pairs = stops.zipWithNext().filter { (a, b) -> Geo.distance(a, b) >= 15.0 }
        if (pairs.isEmpty()) return emptyList()
        if (pairs.size == 1) return suggestTransitPair(pairs[0].first, pairs[0].second, departAt)

        val chosen = ArrayList<Itinerary>(pairs.size)
        var nextDepartMs = departAt
        var minStartEpochSec: Long? = null
        for ((from, to) in pairs) {
            currentCoroutineContext().ensureActive()
            val body = try {
                fetch(transitUrl(from, to, nextDepartMs))
            } catch (e: HttpStatusException) {
                if (e.code == 400 || e.code == 422) return emptyList() else throw e
            }
            val best = withContext(Dispatchers.Default) {
                try {
                    pickEarliestLeg(body, minStartEpochSec)
                } catch (e: SerializationException) {
                    throw IOException("Unexpected answer", e)
                } catch (e: DateTimeException) {
                    throw IOException("Unexpected answer", e)
                } catch (e: IllegalArgumentException) {
                    throw IOException("Unexpected answer", e)
                }
            } ?: return emptyList()
            chosen += best
            val endSec = Instant.parse(best.endTime).epochSecond
            minStartEpochSec = endSec
            nextDepartMs = endSec * 1000L
        }

        return withContext(Dispatchers.Default) {
            try {
                listOfNotNull(stitchTransit(chosen))
            } catch (e: DateTimeException) {
                throw IOException("Unexpected answer", e)
            } catch (e: IllegalArgumentException) {
                throw IOException("Unexpected answer", e)
            }
        }
    }

    private fun transitUrl(from: LatLng, to: LatLng, departAt: Long?): String {
        val timePart = departAt?.let {
            try {
                "&time=${Instant.ofEpochSecond(it / 1000)}"
            } catch (_: DateTimeException) {
                ""
            }
        }.orEmpty()
        return "$TRANSIT?fromPlace=${from.lat},${from.lng}&toPlace=${to.lat},${to.lng}$timePart"
    }

    private fun pickEarliestLeg(body: String, minStartEpochSec: Long?): Itinerary? {
        val answer = JSON.decodeFromString<TransitAnswer>(body)
        // Stops close together have no ride between them, only the walk.
        return earliest(answer.itineraries, minStartEpochSec) ?: earliest(answer.direct, minStartEpochSec)
    }

    private fun earliest(itineraries: List<Itinerary>, minStartEpochSec: Long?): Itinerary? {
        val candidates = itineraries.mapNotNull { itinerary ->
            if (itinerary.legs.isEmpty() || !itinerary.legs.all { it.mode in MODES }) return@mapNotNull null
            val startSec = try {
                Instant.parse(itinerary.startTime).epochSecond
            } catch (_: DateTimeException) {
                return@mapNotNull null
            }
            val endSec = try {
                Instant.parse(itinerary.endTime).epochSecond
            } catch (_: DateTimeException) {
                return@mapNotNull null
            }
            if (endSec < startSec) return@mapNotNull null
            if (minStartEpochSec != null && startSec < minStartEpochSec - 60) return@mapNotNull null
            val hasRide = itinerary.legs.any { MODES[it.mode]?.isRide == true }
            Triple(itinerary, endSec, hasRide)
        }
        // Prefer itineraries with an actual transit ride so walk-only options do not cause stitchTransit to drop the journey.
        val preferred = candidates.filter { it.third }.ifEmpty { candidates }
        return preferred.minByOrNull { it.second }?.first
    }

    private fun profile(mode: DirectionsMode) = when (mode) {
        DirectionsMode.WALK -> TravelProfile.FOOT
        DirectionsMode.CYCLE -> TravelProfile.BIKE
        else -> TravelProfile.CAR
    }

    private fun roads(body: String, mode: DirectionsMode): List<Suggestion> {
        val travel = when (mode) {
            DirectionsMode.WALK -> TravelMode.WALK
            DirectionsMode.CYCLE -> TravelMode.CYCLE
            else -> TravelMode.DRIVE
        }
        return JSON.decodeFromString<RoadAnswer>(body).routes.mapNotNull { route ->
            val points = route.geometry?.coordinates.orEmpty().mapNotNull(::point)
            if (points.size < 2) return@mapNotNull null
            val junctions = route.legs.flatMap { it.steps }.flatMap { it.intersections }
                .filter { it.bearings.size >= 4 }.mapNotNullTo(HashSet()) { point(it.location) }
            val speeds = route.legs.flatMap { it.annotation.speed }.map { sanitizeRoadSpeed(it, travel.cruise) }
            val planned = TripBuilder().apply {
                road(travel, points, speeds, junctions)
            }.build() ?: return@mapNotNull null
            val summary = route.legs.map { it.summary }.filter { it.isNotBlank() }.distinct().take(2).joinToString(" · ")
            Suggestion(mode, planned, summary)
        }.sortedBy { it.seconds }
    }

    private fun point(c: List<Double>) = if (c.size >= 2 && Geo.isValid(c[1], c[0])) RoutePoint(c[1], c[0]) else null

    private fun transit(body: String): List<Suggestion> = JSON.decodeFromString<TransitAnswer>(body).itineraries
        .mapNotNull { itinerary ->
            try {
                journey(itinerary)
            } catch (_: DateTimeException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        .distinctBy { s -> s.departs to s.planned.trip.legs.map { it.vehicle } }
        .take(4)

    private fun journey(i: Itinerary): Suggestion? = stitchTransit(listOf(i))

    private fun stitchTransit(itineraries: List<Itinerary>): Suggestion? {
        if (itineraries.isEmpty()) return null
        val firstItinerary = itineraries.first()
        val lastItinerary = itineraries.last()
        val start = Instant.parse(firstItinerary.startTime)
        fun seconds(time: String) = (Instant.parse(time).epochSecond - start.epochSecond).toDouble()
        val builder = TripBuilder()
        var lastLegEnd = 0.0
        for (itinerary in itineraries) {
            for (leg in itinerary.legs) {
                // A journey with a leg Pinpoint cannot travel, such as a flight, is left out.
                val mode = MODES[leg.mode] ?: return null
                val geom = leg.legGeometry
                val decodedLine = if (geom != null) decode(geom.points, geom.precision) else emptyList()
                val line = decodedLine.ifEmpty {
                    listOfNotNull(
                        leg.from.point.takeIf { Geo.isValid(it.lat, it.lng) },
                        leg.to.point.takeIf { Geo.isValid(it.lat, it.lng) },
                    )
                }
                if (line.size < 2) continue
                val rawDeparts = seconds(leg.startTime)
                val rawArrives = seconds(leg.endTime)
                val departs = maxOf(rawDeparts, lastLegEnd)
                val arrives = maxOf(rawArrives, departs)
                lastLegEnd = arrives
                if (mode == TravelMode.WALK) {
                    builder.walk(line, departs, arrives)
                    continue
                }
                val calls = leg.intermediateStops.orEmpty().mapNotNull { stop ->
                    if (!Geo.isValid(stop.lat, stop.lon)) return@mapNotNull null
                    val arrivalTime = stop.arrival ?: stop.departure ?: return@mapNotNull null
                    val rawArrival = try {
                        seconds(arrivalTime)
                    } catch (_: DateTimeException) {
                        return@mapNotNull null
                    }
                    val arrival = rawArrival.coerceIn(departs, arrives)
                    val rawDeparture = stop.departure?.let {
                        try {
                            seconds(it)
                        } catch (_: DateTimeException) {
                            null
                        }
                    } ?: arrival
                    val departure = rawDeparture.coerceIn(arrival, arrives)
                    Call(stop.point.latLng, arrival, departure)
                }
                val template = TripLeg(
                    mode, 0, 0,
                    line = leg.displayName ?: leg.routeShortName, towards = leg.headsign, board = leg.from.name, alight = leg.to.name,
                    stops = calls.size + 1, color = parseRgbHex(leg.routeColor), departs = clock(leg.startTime, leg.from.tz),
                )
                builder.ride(template, line, departs, arrives, calls)
            }
        }
        val planned = builder.build() ?: return null
        if (planned.trip.legs.none { it.mode.isRide }) return null
        val firstLeg = firstItinerary.legs.firstOrNull() ?: return null
        val lastLeg = lastItinerary.legs.lastOrNull() ?: return null
        return Suggestion(
            DirectionsMode.TRANSIT, planned,
            departs = clock(firstItinerary.startTime, firstLeg.from.tz),
            arrives = clock(lastItinerary.endTime, lastLeg.to.tz),
            startsAt = start.toEpochMilli(),
        )
    }

    private fun clock(time: String, zone: String?): String {
        val at = zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        return ZonedDateTime.ofInstant(Instant.parse(time), at).format(CLOCK)
    }

    companion object {
        private const val TRANSIT = "https://api.transitous.org/api/v5/plan"
        /** Across a continent, with its alternatives, an answer has 5 to 7 MB. */
        internal const val MAX_RESPONSE_BYTES = 12 * 1024 * 1024
        internal const val MAX_POLYLINE_POINTS = 100_000
        internal const val MIN_ROAD_SPEED_MPS = 0.2
        internal const val MAX_ROAD_SPEED_MPS = 80.0
        private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
        private val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        internal fun sanitizeRoadSpeed(rawMps: Double, fallbackMps: Double): Double =
            if (rawMps.isFinite() && rawMps in MIN_ROAD_SPEED_MPS..MAX_ROAD_SPEED_MPS) rawMps else fallbackMps

        internal fun parseRgbHex(raw: String?): Int? {
            val hex = raw?.trim()?.removePrefix("#") ?: return null
            if (hex.length != 6 || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
            return hex.toIntOrNull(16)?.takeIf { it in 0..0xFFFFFF }
        }

        private val MODES = mapOf(
            "WALK" to TravelMode.WALK, "BUS" to TravelMode.BUS, "COACH" to TravelMode.BUS, "TRAM" to TravelMode.TRAM,
            "SUBWAY" to TravelMode.METRO, "SUBURBAN" to TravelMode.TRAIN, "RAIL" to TravelMode.TRAIN,
            "REGIONAL_RAIL" to TravelMode.TRAIN, "REGIONAL_FAST_RAIL" to TravelMode.TRAIN,
            "HIGHSPEED_RAIL" to TravelMode.TRAIN, "LONG_DISTANCE" to TravelMode.TRAIN, "NIGHT_RAIL" to TravelMode.TRAIN,
            "FERRY" to TravelMode.FERRY, "FUNICULAR" to TravelMode.CABLE, "AERIAL_LIFT" to TravelMode.CABLE,
        )

        /** Google's polyline encoding, with a variable number of decimals. */
        internal fun decode(text: String, precision: Int): List<RoutePoint> {
            if (precision !in 0..10 || text.isEmpty()) return emptyList()
            var scale = 1.0
            repeat(precision) { scale *= 10 }
            val out = ArrayList<RoutePoint>()
            var i = 0
            fun next(): Long? {
                var value = 0L
                var shift = 0
                while (i < text.length) {
                    val c = text[i++].code - 63
                    if (c < 0 || shift >= 60) return null
                    value = value or ((c and 0x1f).toLong() shl shift)
                    shift += 5
                    if (c < 0x20) return if (value and 1L != 0L) (value shr 1).inv() else value shr 1
                }
                return null
            }
            var lat = 0L
            var lng = 0L
            while (i < text.length && out.size < MAX_POLYLINE_POINTS) {
                val dLat = next() ?: break
                val dLng = next() ?: break
                lat += dLat
                lng += dLng
                val pLat = lat / scale
                val pLng = lng / scale
                if (Geo.isValid(pLat, pLng)) out += RoutePoint(pLat, pLng)
            }
            return out
        }
    }

    @Serializable private class RoadAnswer(val routes: List<Road> = emptyList())
    @Serializable private class Road(val geometry: Line? = null, val legs: List<RoadLeg> = emptyList())
    @Serializable private class Line(val coordinates: List<List<Double>> = emptyList())
    @Serializable private class RoadLeg(val summary: String = "", val steps: List<Step> = emptyList(), val annotation: Annotation = Annotation())
    @Serializable private class Annotation(val speed: List<Double> = emptyList())
    @Serializable private class Step(val intersections: List<Intersection> = emptyList())
    @Serializable private class Intersection(val location: List<Double> = emptyList(), val bearings: List<Int> = emptyList())

    @Serializable private class TransitAnswer(
        val itineraries: List<Itinerary> = emptyList(),
        /** Ways without any ride. */
        val direct: List<Itinerary> = emptyList(),
    )
    @Serializable private class Itinerary(val startTime: String, val endTime: String, val legs: List<Leg> = emptyList())
    @Serializable private class Leg(
        val mode: String,
        val from: Stop,
        val to: Stop,
        val startTime: String,
        val endTime: String,
        val headsign: String? = null,
        val routeColor: String? = null,
        val routeShortName: String? = null,
        val displayName: String? = null,
        val intermediateStops: List<Stop>? = null,
        val legGeometry: Encoded? = null,
    )
    @Serializable private class Stop(
        val name: String = "", val lat: Double, val lon: Double, val tz: String? = null,
        val arrival: String? = null, val departure: String? = null,
    ) {
        val point: RoutePoint get() = RoutePoint(lat, lon)
    }
    @Serializable private class Encoded(val points: String = "", val precision: Int = 6)
}
