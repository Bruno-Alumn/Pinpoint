package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Linger
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException

/** Building outlines from OpenStreetMap, by way of the public Overpass server. */
class Buildings(private val fetch: suspend (String) -> String = { Http.get(it, timeoutMs = 15_000).decodeToString() }) {

    /** The building at [p], or the closest one a few steps away. Null if there is none, or no connection. */
    suspend fun at(p: LatLng): Building? {
        val near = "around:$REACH_M,${p.lat},${p.lng}"
        val query = "[out:json][timeout:10];(way($near)[building];relation($near)[building];);out tags geom 60;"
        val found = try {
            JSON.decodeFromString<Answer>(fetch("$SERVER?data=${Http.encode(query)}")).elements
        } catch (_: IOException) {
            return null
        } catch (_: SerializationException) {
            return null
        }
        return found.filter { it.tags["building"] !in listOf("roof", "no") }
            .flatMap { e -> e.outlines().map { Building(it, e.tags["name"], lively(e.tags)) } }
            .filter { Linger.area(it.outline) >= 15 }
            .map { it to Linger.distanceTo(it.outline, p) }
            .filter { it.second <= REACH_M }
            // Where several cover the spot, such as a shop inside a mall, the smallest fits best.
            .minWithOrNull(compareBy({ it.second }, { Linger.area(it.first.outline) }))?.first
    }

    private fun Element.outlines(): List<List<LatLng>> =
        (listOf(geometry) + members.filter { it.role == "outer" }.map { it.geometry })
            .map { ring -> ring.map { LatLng(it.lat, it.lon) } }
            .filter { it.size >= 4 && it.first() == it.last() }
            .map { it.dropLast(1) }

    private fun lively(tags: Map<String, String>) = "shop" in tags || tags["tourism"] in setOf("museum", "gallery", "attraction") ||
        tags["building"] in setOf("retail", "supermarket", "train_station", "transportation", "commercial", "kiosk")

    private companion object {
        const val SERVER = "https://overpass-api.de/api/interpreter"
        const val REACH_M = 30
        val JSON = Json { ignoreUnknownKeys = true }
    }

    @Serializable private class Answer(val elements: List<Element> = emptyList())
    @Serializable private class Element(
        val tags: Map<String, String> = emptyMap(), val geometry: List<Node> = emptyList(), val members: List<Member> = emptyList(),
    )
    @Serializable private class Member(val role: String = "", val geometry: List<Node> = emptyList())
    @Serializable private class Node(val lat: Double, val lon: Double)
}
