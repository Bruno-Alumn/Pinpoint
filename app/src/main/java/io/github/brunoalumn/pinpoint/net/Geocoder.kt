package io.github.brunoalumn.pinpoint.net

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.Collections
import java.util.Locale
import kotlin.math.roundToInt

data class SearchResult(val name: String, val detail: String, val at: LatLng)

/** The server is there, but has asked for a pause. */
class SearchBusyException(cause: Throwable? = null) : IOException("Search is busy", cause)

/** Place search on OpenStreetMap's Nominatim, held to its limit of one request per second. */
class Geocoder(
    private val fetch: suspend (String) -> String = {
        Http.get(
            it,
            mapOf("Accept-Language" to Locale.getDefault().toLanguageTag()),
            maxBytes = MAX_RESPONSE_BYTES,
            maxAttempts = 1,
        ).decodeToString()
    },
    private val nanoClock: () -> Long = System::nanoTime,
    private val minIntervalMs: Long = 1_000L,
) {
    private val gate = Mutex()
    private var nextAllowedNs = 0L
    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<String, List<SearchResult>>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, List<SearchResult>>) = size > 40
        },
    )
    private val reverseCache = Collections.synchronizedMap(
        object : LinkedHashMap<Long, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<Long, String>) = size > 64
        },
    )

    /** Throws [IOException] when offline or refused. */
    suspend fun search(query: String): List<SearchResult> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val key = trimmed.lowercase(Locale.ROOT)
        cache[key]?.let { return it }
        val url = "$BASE/search?format=jsonv2&limit=12&q=${Http.encode(trimmed)}"
        val results = decode<List<Hit>>(request(url, patient = false)).mapNotNull(::toResult).distinctBy { it.name to it.detail }
        // Do not permanently cache empty answers from transient Nominatim hiccups.
        if (results.isNotEmpty()) cache[key] = results
        return results
    }

    /** A short name for a spot on the map, or null if there is nothing there or no connection. */
    suspend fun nameOf(at: LatLng): String? {
        if (!Geo.isValid(at.lat, at.lng)) return null
        val key = reverseKey(at)
        reverseCache[key]?.let { return it }
        return try {
            val url = "$BASE/reverse?format=jsonv2&zoom=17&lat=${at.lat}&lon=${at.lng}"
            val name = decode<Hit>(request(url, patient = true)).let(::toResult)?.name
            if (name != null) reverseCache[key] = name
            name
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun reverseKey(at: LatLng): Long {
        val latCell = (at.lat * 10_000.0).roundToInt()
        val lngCell = (at.lng * 10_000.0).roundToInt()
        return (latCell.toLong() shl 32) or (lngCell.toLong() and 0xFFFFFFFFL)
    }

    /**
     * Reserves a monotonic 1 req/s slot without holding the mutex across the network round-trip.
     * Someone who is typing a search is told at once that it is busy; a name in the background can wait.
     */
    private suspend fun request(url: String, patient: Boolean): String {
        for (attempt in 0..1) {
            while (true) {
                val longWaitMs = gate.withLock {
                    val waitMs = ((nextAllowedNs - nanoClock()) / 1_000_000L).coerceAtLeast(0L)
                    if (waitMs > MAX_INLINE_RETRY_MS) return@withLock waitMs
                    if (waitMs > 0L) delay(waitMs)
                    nextAllowedNs = maxOf(nanoClock(), nextAllowedNs) + minIntervalMs * 1_000_000L
                    0L
                }
                if (longWaitMs == 0L) break
                if (!patient) throw SearchBusyException()
                // Not while holding the gate, or a search would have to wait as well.
                delay(longWaitMs)
            }
            try {
                return fetch(url)
            } catch (e: HttpStatusException) {
                val cooldownMs = computeRateLimitCooldownMs(e.code, e.retryAfterMs) ?: throw e
                gate.withLock {
                    val cooldownEndNs = nanoClock() + cooldownMs * 1_000_000L
                    if (cooldownEndNs > nextAllowedNs) nextAllowedNs = cooldownEndNs
                }
                if (attempt > 0 || cooldownMs > MAX_INLINE_RETRY_MS) throw SearchBusyException(e)
            }
        }
        throw IOException("Geocoder request failed")
    }

    private inline fun <reified T> decode(body: String): T = try {
        JSON.decodeFromString<T>(body)
    } catch (e: SerializationException) {
        throw IOException("Unexpected answer", e)
    } catch (e: IllegalArgumentException) {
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

    internal companion object {
        const val BASE = "https://nominatim.openstreetmap.org"
        internal const val MAX_RESPONSE_BYTES = 1024 * 1024
        internal const val MAX_INLINE_RETRY_MS = 5_000L
        private const val MIN_429_COOLDOWN_MS = 2_000L
        private const val DEFAULT_429_COOLDOWN_MS = 5_000L
        private const val MAX_429_COOLDOWN_MS = 60_000L
        private const val MIN_503_COOLDOWN_MS = 1_000L
        private const val DEFAULT_503_COOLDOWN_MS = 2_000L
        private const val MAX_503_COOLDOWN_MS = 15_000L
        val JSON = Json { ignoreUnknownKeys = true }

        internal fun computeRateLimitCooldownMs(code: Int, retryAfterMs: Long?): Long? = when (code) {
            429 -> retryAfterMs?.coerceIn(MIN_429_COOLDOWN_MS, MAX_429_COOLDOWN_MS) ?: DEFAULT_429_COOLDOWN_MS
            503 -> retryAfterMs?.coerceIn(MIN_503_COOLDOWN_MS, MAX_503_COOLDOWN_MS) ?: DEFAULT_503_COOLDOWN_MS
            else -> null
        }
    }
}
