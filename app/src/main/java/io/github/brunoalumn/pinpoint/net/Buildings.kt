package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Linger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

/** Building outlines from OpenStreetMap, by way of the public Overpass servers. */
class Buildings(
    private val fetch: suspend (String) -> String = {
        Http.get(it, timeoutMs = 8_000, maxBytes = MAX_RESPONSE_BYTES, maxAttempts = 1).decodeToString()
    },
) {

    /** The building at [p], or the closest one a few steps away. Null if there is none. Throws [IOException] when no server answers. */
    suspend fun at(p: LatLng): Building? {
        if (!Geo.isValid(p.lat, p.lng)) return null
        // The servers measure to the walls, so in the middle of a large hall nothing seems to be near.
        val near = closest(around(p, REACH_M, 60), p)
        if (near != null && near.isAround(p)) return near
        // What is near may be a kiosk inside that hall.
        val wide = try {
            closest(around(p, WIDE_REACH_M, 400), p)
        } catch (e: IOException) {
            near ?: throw e
        }
        return if (wide?.isAround(p) == true) wide else near ?: wide
    }

    private fun Building.isAround(p: LatLng) = Linger.distanceTo(outline, p) == 0.0

    private suspend fun around(p: LatLng, meters: Int, limit: Int): List<Element> {
        val near = "around:$meters,${p.lat},${p.lng}"
        // "out tags geom" would leave out the walls of buildings drawn in several pieces.
        val query = "[out:json][timeout:10];(way($near)[building];relation($near)[building];);out body geom $limit;"
        return ask("data=${Http.encode(query)}")
    }

    private suspend fun closest(found: List<Element>, p: LatLng): Building? =
        withContext(Dispatchers.Default) {
            found.filter { it.tags["building"] !in listOf("roof", "no") }
                .flatMap { e -> e.outlines().map { Building(it, e.tags["name"], lively(e.tags)) } }
                .filter { b -> Linger.area(b.outline).let { it.isFinite() && it >= 15 } }
                .map { it to Linger.distanceTo(it.outline, p) }
                .filter { it.second.isFinite() && it.second <= REACH_M }
                // Where several cover the spot, such as a shop inside a mall, the smallest fits best.
                .minWithOrNull(compareBy({ it.second }, { Linger.area(it.first.outline) }))?.first
        }

    /** The server that answered last, to be asked first the next time. */
    @Volatile private var answering = 0

    /** These servers are run by volunteers and often busy, so a second one stands by. */
    private suspend fun ask(query: String): List<Element> {
        var problem: IOException? = null
        val from = answering
        for (i in SERVERS.indices) {
            val at = (from + i) % SERVERS.size
            val server = SERVERS[at]
            currentCoroutineContext().ensureActive()
            try {
                val raw = fetch("$server?$query")
                val answer = withContext(Dispatchers.Default) { JSON.decodeFromString<Answer>(raw) }
                // Out of time or memory still counts as a success to the web server.
                if (!answer.remark.contains("error", ignoreCase = true)) {
                    answering = at
                    return answer.elements
                }
                problem = IOException(answer.remark)
            } catch (e: UnknownHostException) {
                // No DNS / offline: fail fast instead of stalling across every mirror.
                throw e
            } catch (e: NoRouteToHostException) {
                // No route / airplane mode: fail fast instead of stalling across every mirror.
                throw e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                problem = e
            } catch (e: SerializationException) {
                problem = IOException("Unexpected answer", e)
            } catch (e: IllegalArgumentException) {
                problem = IOException("Unexpected answer", e)
            }
        }
        throw problem ?: IOException()
    }

    private fun Element.outlines(): List<List<LatLng>> =
        (listOf(geometry) + members.filter { it.role == "outer" }.map { it.geometry })
            .mapNotNull { ring ->
                if (ring.any { !Geo.isValid(it.lat, it.lon) }) null
                else ring.map { LatLng(it.lat, it.lon) }
            }
            .let(::joinRings)
            .filter { it.size >= 4 && it.first() == it.last() }
            .map { it.dropLast(1) }

    /** Large buildings are often drawn in several pieces, which share their ends. */
    private fun joinRings(pieces: List<List<LatLng>>): List<List<LatLng>> {
        val (open, rings) = pieces.filter { it.size > 1 }.partition { it.first() != it.last() }
        val left = open.toMutableList()
        val joined = rings.toMutableList()
        while (left.isNotEmpty()) {
            val line = left.removeAt(0).toMutableList()
            while (line.first() != line.last()) {
                val i = left.indexOfFirst { it.first() == line.last() || it.last() == line.last() }
                if (i < 0) break
                val next = left.removeAt(i)
                line += (if (next.first() == line.last()) next else next.asReversed()).drop(1)
            }
            joined += line
        }
        return joined
    }

    private fun lively(tags: Map<String, String>) = "shop" in tags || tags["tourism"] in setOf("museum", "gallery", "attraction") ||
        tags["building"] in setOf("retail", "supermarket", "train_station", "transportation", "commercial", "kiosk")

    private companion object {
        // overpass-api.de is two machines behind one name. Asked one by one, either may be down.
        val SERVERS = listOf("z.overpass-api.de", "lz4.overpass-api.de", "overpass.private.coffee").map { "https://$it/api/interpreter" }
        const val REACH_M = 30
        /** Enough for the middle of airport terminals and exhibition halls. */
        const val WIDE_REACH_M = 200
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        val JSON = Json { ignoreUnknownKeys = true }
    }

    @Serializable private class Answer(val elements: List<Element> = emptyList(), val remark: String = "")
    @Serializable private class Element(
        val tags: Map<String, String> = emptyMap(), val geometry: List<Node> = emptyList(), val members: List<Member> = emptyList(),
    )
    @Serializable private class Member(val role: String = "", val geometry: List<Node> = emptyList())
    @Serializable private class Node(val lat: Double, val lon: Double)
}
