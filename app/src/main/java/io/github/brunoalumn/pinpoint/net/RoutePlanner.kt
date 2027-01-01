package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.TravelProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException

/** Why a line does not follow roads although it was asked to. */
enum class NoWay { OUT_OF_REACH, NO_ROAD, TOO_MANY_STOPS }

/** The line through a set of stops, and whether it follows real roads. If it should but does not, [why] tells the reason. */
data class PlannedPath(val points: List<RoutePoint>, val snapped: Boolean, val why: NoWay? = null)

/** Road routing on public OSRM servers, with straight lines when they cannot be reached. */
class RoutePlanner(
    private val fetch: suspend (String) -> String = {
        Http.get(it, timeoutMs = 15_000, maxBytes = MAX_RESPONSE_BYTES).decodeToString()
    },
) {
    // Undo, reverse and speed changes ask for routes that were just answered.
    private val answers = object : LinkedHashMap<String, List<RoutePoint>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, List<RoutePoint>>) = size > 24
    }

    suspend fun plan(stops: List<RoutePoint>, profile: TravelProfile, snap: Boolean): PlannedPath {
        val valid = stops.filter { Geo.isValid(it.lat, it.lng) }
        if (valid.size < 2) return PlannedPath(valid, false)
        if (!snap) return PlannedPath(straight(valid), false)
        if (valid.size > MAX_STOPS) return PlannedPath(straight(valid), false, NoWay.TOO_MANY_STOPS)
        return try {
            val line = snap(valid, profile)
            if (line != null) PlannedPath(line, true) else PlannedPath(straight(valid), false, NoWay.NO_ROAD)
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            // OSRM answers 400 when no road connects the stops.
            val why = if (e is HttpStatusException && e.code == 400) NoWay.NO_ROAD else NoWay.OUT_OF_REACH
            PlannedPath(straight(valid), false, why)
        }
    }

    /** Null if no road connects the stops. */
    private suspend fun snap(stops: List<RoutePoint>, profile: TravelProfile): List<RoutePoint>? {
        val coordinates = stops.joinToString(";") { "${it.lng},${it.lat}" }
        val url = "${server(profile)}/$coordinates?overview=full&geometries=geojson"
        synchronized(answers) { answers[url] }?.let { return it }
        val body = fetch(url)
        val line = withContext(Dispatchers.Default) {
            val answer = try {
                JSON.decodeFromString<Answer>(body)
            } catch (e: SerializationException) {
                throw IOException("Unexpected answer", e)
            } catch (e: IllegalArgumentException) {
                throw IOException("Unexpected answer", e)
            }
            answer.routes.firstOrNull()?.geometry?.coordinates.orEmpty()
                .mapNotNull { c -> if (c.size >= 2 && Geo.isValid(c[1], c[0])) RoutePoint(c[1], c[0]) else null }
        }
        if (line.size < 2) return null
        synchronized(answers) { answers[url] = line }
        return line
    }

    companion object {
        internal const val MAX_STOPS = 100
        private const val MAX_RESPONSE_BYTES = 12 * 1024 * 1024
        private val JSON = Json { ignoreUnknownKeys = true }

        // The project-osrm.org demo server only knows car routes: it accepts foot and bike in
        // the URL but answers with driving directions. FOSSGIS runs OSRM with real profiles.
        fun server(profile: TravelProfile): String = when (profile) {
            TravelProfile.CAR -> "https://router.project-osrm.org/route/v1/driving"
            TravelProfile.BIKE -> "https://routing.openstreetmap.de/routed-bike/route/v1/driving"
            TravelProfile.FOOT -> "https://routing.openstreetmap.de/routed-foot/route/v1/driving"
        }

        fun straight(stops: List<RoutePoint>): List<RoutePoint> = buildList {
            stops.forEachIndexed { i, stop ->
                if (i > 0) Geo.between(stops[i - 1].latLng, stop.latLng).forEach { add(RoutePoint(it.lat, it.lng)) }
                add(stop)
            }
        }
    }

    @Serializable
    private class Answer(val routes: List<Route> = emptyList())

    @Serializable
    private class Route(val geometry: Line? = null)

    @Serializable
    private class Line(val coordinates: List<List<Double>> = emptyList())
}
