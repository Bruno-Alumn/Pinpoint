package io.github.brunoalumn.pinpoint.data

import io.github.brunoalumn.pinpoint.core.Geo
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Holds the one unsaved route in the editor that has a recorded track or many stops, which is too large for saved instance state.
 * The state keeps only a token, so a file left by an earlier session is never picked up by mistake.
 */
class DraftTrackFile(private val file: File) {
    /** [snapped] tells whether the stops added to the track already follow roads. */
    @Serializable
    data class Entry(val token: String, val route: SavedRoute, val snapped: Boolean = false)

    /** Returns false when nothing was written, for example on a full disk. */
    @Synchronized
    fun save(token: String, route: SavedRoute, snapped: Boolean = false): Boolean {
        val temp = File(file.path + ".tmp")
        var committed = false
        try {
            val encoded = JSON.encodeToString(Entry.serializer(), Entry(token, route, snapped)).toByteArray(StandardCharsets.UTF_8)
            if (encoded.size > MAX_BYTES) return false
            file.parentFile?.mkdirs()
            temp.writeBytes(encoded)
            committed = temp.renameTo(file)
        } catch (_: IOException) {
            // Losing the draft copy must not disturb the running session.
        } catch (_: IllegalArgumentException) {
            // Not encodable, such as a non-finite speed.
        } finally {
            if (!committed) temp.delete()
        }
        return committed
    }

    @Synchronized
    fun load(token: String): Entry? {
        if (!file.exists() || file.length() > MAX_BYTES) return null
        return try {
            JSON.decodeFromString(Entry.serializer(), file.readText(StandardCharsets.UTF_8))
                .takeIf { it.token == token }
                ?.takeIf { entry ->
                    val r = entry.route
                    (r.track.isNotEmpty() || r.stops.isNotEmpty()) && r.path.size >= 2 &&
                        (r.track + r.path + r.stops).all { Geo.isValid(it.lat, it.lng) }
                }
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
    }

    private companion object {
        const val MAX_BYTES = 32 * 1024 * 1024
        val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    }
}
