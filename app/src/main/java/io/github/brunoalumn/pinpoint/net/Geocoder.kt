package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.Collections
import java.util.Locale

data class SearchResult(val name: String, val detail: String, val at: LatLng)

/** Place search on OpenStreetMap's Nominatim, held to its limit of one request per second. */
class Geocoder {
    private val gate = Mutex()
    private var lastRequestAt = 0L
    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<String, List<SearchResult>>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, List<SearchResult>>) = size > 40
        },
    )

    /** Throws [IOException] when offline or refused. */
    suspend fun search(query: String): List<SearchResult> {
        val key = query.trim().lowercase()
        cache[key]?.let { return it }
        val url = "$BASE/search?format=jsonv2&limit=12&q=${Http.encode(query.trim())}"
        val results = decode<List<Hit>>(request(url)).mapNotNull(::toResult).distinctBy { it.name to it.detail }
        cache[key] = results
        return results
    }

    /** A short name for a spot on the map, or null if there is nothing there or no connection. */
    suspend fun nameOf(at: LatLng): String? = try {
        val url = "$BASE/reverse?format=jsonv2&zoom=17&lat=${at.lat}&lon=${at.lng}"
        decode<Hit>(request(url)).let(::toResult)?.name
    } catch (_: IOException) {
        null
    }

    private suspend fun request(url: String): String = gate.withLock {
        val wait = lastRequestAt + 1_000 - System.currentTimeMillis()
        if (wait in 1..1_000) delay(wait)
        lastRequestAt = System.currentTimeMillis()
        Http.get(url, mapOf("Accept-Language" to Locale.getDefault().toLanguageTag())).decodeToString()
    }

    private inline fun <reified T> decode(body: String): T = try {
        JSON.decodeFromString<T>(body)
    } catch (e: SerializationException) {
        throw IOException("Unexpected answer", e)
    }

    private fun toResult(hit: Hit): SearchResult? {
        val lat = hit.lat?.toDoubleOrNull() ?: return null
        val lng = hit.lon?.toDoubleOrNull() ?: return null
        if (!Geo.isValid(lat, lng)) return null
        val parts = hit.display_name.orEmpty().split(", ")
        val name = hit.name?.takeIf { it.isNotBlank() } ?: parts.take(2).joinToString(" ")
        val detail = parts.dropWhile { it == name || it in name.split(" ") }.joinToString(", ")
        return SearchResult(name.ifBlank { "Unnamed place" }, detail, LatLng(lat, lng))
    }

    @Suppress("PropertyName")
    @Serializable
    private class Hit(
        val lat: String? = null,
        val lon: String? = null,
        val name: String? = null,
        val display_name: String? = null,
    )

    private companion object {
        const val BASE = "https://nominatim.openstreetmap.org"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
