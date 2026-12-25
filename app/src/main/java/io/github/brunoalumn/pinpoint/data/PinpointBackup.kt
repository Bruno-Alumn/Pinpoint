package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.map.OfflineMapCache
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class BackupMode(val label: String) {
    MERGE("Merge"),
    REPLACE("Replace"),
}

@Immutable
data class BackupSelection(
    val favorites: Boolean = true,
    val routes: Boolean = true,
    val routines: Boolean = true,
    val settings: Boolean = true,
) {
    fun hasAnyFor(doc: BackupDocument): Boolean =
        (favorites && doc.favorites.isNotEmpty()) ||
            (routes && doc.routes.isNotEmpty()) ||
            (routines && doc.routines.isNotEmpty()) ||
            (settings && doc.settings != null)

    fun hasAnyFor(library: Library): Boolean =
        (favorites && library.favorites.isNotEmpty()) ||
            (routes && library.routes.isNotEmpty()) ||
            (routines && library.routines.isNotEmpty()) ||
            settings
}

@Immutable
@Serializable
data class BackupDocument(
    val format: String,
    val version: Int,
    val appVersion: String = "",
    val exportedAt: Long = 0L,
    val favorites: List<Place> = emptyList(),
    val routes: List<SavedRoute> = emptyList(),
    val routines: List<Routine> = emptyList(),
    val settings: Settings? = null,
) {
    val isEmpty: Boolean
        get() = favorites.isEmpty() && routes.isEmpty() && routines.isEmpty() && settings == null
}

/** Snapshot of library and settings taken immediately before a restore, enabling one-tap undo. */
@Immutable
data class BackupSnapshot(
    val library: Library,
    val settings: Settings,
)

/** Computed outcome of applying a [BackupDocument] against the current store state. */
@Immutable
data class BackupPlan(
    val mode: BackupMode,
    val library: Library,
    val settings: Settings,
    val favoritesAdded: Int = 0,
    val favoritesUpdated: Int = 0,
    val favoritesReplaced: Int = 0,
    val routesAdded: Int = 0,
    val routesReplaced: Int = 0,
    val routinesAdded: Int = 0,
    val routinesReplaced: Int = 0,
    val settingsApplied: Boolean = false,
    val hasChanges: Boolean = false,
) {
    fun previewSummary(): String {
        if (!hasChanges) return "Already up to date"
        val parts = mutableListOf<String>()
        when (mode) {
            BackupMode.MERGE -> {
                if (favoritesAdded > 0) parts += "+$favoritesAdded ${plural(favoritesAdded, "favorite")}"
                if (favoritesUpdated > 0) parts += "updates $favoritesUpdated ${plural(favoritesUpdated, "favorite")}"
                if (routesAdded > 0) parts += "+$routesAdded ${plural(routesAdded, "route")}"
                if (routinesAdded > 0) parts += "+$routinesAdded ${plural(routinesAdded, "routine")}"
                if (settingsApplied) parts += "applies settings"
            }
            BackupMode.REPLACE -> {
                if (favoritesReplaced > 0) parts += "$favoritesReplaced ${plural(favoritesReplaced, "favorite")}"
                if (routesReplaced > 0) parts += "$routesReplaced ${plural(routesReplaced, "route")}"
                if (routinesReplaced > 0) parts += "$routinesReplaced ${plural(routinesReplaced, "routine")}"
                if (settingsApplied) parts += "settings"
                if (parts.isNotEmpty()) return "Replaces selected data with ${parts.joinToString(", ")}"
            }
        }
        return if (parts.isEmpty()) "Already up to date" else parts.joinToString(" · ")
    }

    fun appliedNotice(): String {
        if (!hasChanges) return "Everything in this backup is already in Pinpoint"
        val parts = mutableListOf<String>()
        when (mode) {
            BackupMode.MERGE -> {
                val favCount = favoritesAdded + favoritesUpdated
                if (favCount > 0) parts += "$favCount ${plural(favCount, "favorite")}"
                if (routesAdded > 0) parts += "$routesAdded ${plural(routesAdded, "route")}"
                if (routinesAdded > 0) parts += "$routinesAdded ${plural(routinesAdded, "routine")}"
                if (settingsApplied) parts += "settings"
            }
            BackupMode.REPLACE -> {
                if (favoritesReplaced > 0) parts += "$favoritesReplaced ${plural(favoritesReplaced, "favorite")}"
                if (routesReplaced > 0) parts += "$routesReplaced ${plural(routesReplaced, "route")}"
                if (routinesReplaced > 0) parts += "$routinesReplaced ${plural(routinesReplaced, "routine")}"
                if (settingsApplied) parts += "settings"
            }
        }
        return if (parts.isEmpty()) "Backup restored" else "Restored ${parts.joinToString(", ")}"
    }
}

/**
 * Versioned JSON backup and restore for Pinpoint favorites, saved routes, routines, and settings.
 */
object PinpointBackup {
    const val FORMAT = "pinpoint-backup"
    const val CURRENT_VERSION = 1
    const val MAX_BYTES = 10 * 1024 * 1024

    private const val SAME_PLACE_M = 5.0
    private val STILL_INTERVALS_MS = listOf(1000L, 2000L, 5000L)
    private val MOVING_INTERVALS_MS = listOf(200L, 500L, 1000L)
    private val FILE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    private val ENCODE_JSON = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val DECODE_JSON = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    fun suggestedFileName(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val date = FILE_DATE.format(Instant.ofEpochMilli(nowMillis).atZone(zone))
        return "pinpoint-backup-$date.json"
    }

    fun defaultSelection(doc: BackupDocument): BackupSelection = BackupSelection(
        favorites = doc.favorites.isNotEmpty(),
        routes = doc.routes.isNotEmpty(),
        routines = doc.routines.isNotEmpty(),
        settings = doc.settings != null,
    )

    fun defaultExportSelection(library: Library): BackupSelection = BackupSelection(
        favorites = library.favorites.isNotEmpty(),
        routes = library.routes.isNotEmpty(),
        routines = library.routines.isNotEmpty(),
        settings = true,
    )

    fun create(
        library: Library,
        settings: Settings,
        appVersion: String,
        exportedAt: Long = System.currentTimeMillis(),
        selection: BackupSelection = BackupSelection(),
    ): BackupDocument = BackupDocument(
        format = FORMAT,
        version = CURRENT_VERSION,
        appVersion = appVersion.trim().take(32),
        exportedAt = exportedAt.coerceAtLeast(0L),
        favorites = if (selection.favorites) library.favorites else emptyList(),
        routes = if (selection.routes) library.routes else emptyList(),
        routines = if (selection.routines) library.routines else emptyList(),
        settings = if (selection.settings) sanitizeSettings(settings) else null,
    )

    fun encode(document: BackupDocument): String = ENCODE_JSON.encodeToString(BackupDocument.serializer(), document)

    fun parse(input: InputStream): BackupDocument {
        val bytes = readBounded(input, MAX_BYTES)
        return parse(String(bytes, StandardCharsets.UTF_8))
    }

    fun parse(raw: String): BackupDocument {
        if (raw.toByteArray(StandardCharsets.UTF_8).size > MAX_BYTES) {
            throw BackupException("Backup file is larger than 10 MB.")
        }
        val root = try {
            DECODE_JSON.parseToJsonElement(raw) as? JsonObject
        } catch (e: SerializationException) {
            throw BackupException("This file is not a valid Pinpoint backup.", e)
        } catch (e: IllegalArgumentException) {
            throw BackupException("This file is not a valid Pinpoint backup.", e)
        } ?: throw BackupException("This file is not a valid Pinpoint backup.")

        val format = (root["format"] as? JsonPrimitive)?.contentOrNull
        if (format != FORMAT) {
            throw BackupException("This file is not a Pinpoint backup.")
        }
        val version = (root["version"] as? JsonPrimitive)?.intOrNull
            ?: throw BackupException("This file is not a valid Pinpoint backup.")
        if (version <= 0) {
            throw BackupException("This file is not a valid Pinpoint backup.")
        }
        if (version > CURRENT_VERSION) {
            throw BackupException("This backup needs a newer version of Pinpoint.")
        }

        val decoded = try {
            DECODE_JSON.decodeFromJsonElement(BackupDocument.serializer(), root)
        } catch (e: SerializationException) {
            throw BackupException("This backup file is damaged or incomplete.", e)
        } catch (e: IllegalArgumentException) {
            throw BackupException("This backup file is damaged or incomplete.", e)
        }

        val sanitized = sanitizeDocument(decoded)
        if (sanitized.isEmpty) {
            throw BackupException("This backup has nothing to restore.")
        }
        return sanitized
    }

    fun plan(
        currentLibrary: Library,
        currentSettings: Settings,
        backup: BackupDocument,
        selection: BackupSelection,
        mode: BackupMode,
        newId: () -> String = { UUID.randomUUID().toString() },
    ): BackupPlan {
        var favorites = currentLibrary.favorites
        var routes = currentLibrary.routes
        var routines = currentLibrary.routines
        var settings = currentSettings

        var favoritesAdded = 0
        var favoritesUpdated = 0
        var favoritesReplaced = 0
        var routesAdded = 0
        var routesReplaced = 0
        var routinesAdded = 0
        var routinesReplaced = 0
        var settingsApplied = false

        if (selection.favorites && backup.favorites.isNotEmpty()) {
            when (mode) {
                BackupMode.MERGE -> {
                    val merged = favorites.toMutableList()
                    val usedIds = merged.mapTo(HashSet()) { it.id }
                    for (incoming in backup.favorites) {
                        val matchIdx = merged.indexOfFirst { existing ->
                            (incoming.id.isNotEmpty() && existing.id == incoming.id) ||
                                samePlace(existing.at, incoming.at)
                        }
                        if (matchIdx >= 0) {
                            val existing = merged[matchIdx]
                            val combinedTags = LibraryFilter.normalizeTags(existing.tags + incoming.tags)
                            val improvedName = if (isPlaceholderName(existing.name) && !isPlaceholderName(incoming.name)) {
                                incoming.name
                            } else {
                                existing.name
                            }
                            val updated = existing.copy(name = improvedName, tags = combinedTags)
                            if (updated != existing) {
                                merged[matchIdx] = updated
                                favoritesUpdated++
                            }
                        } else {
                            val id = uniqueId(incoming.id, usedIds, newId)
                            merged += incoming.copy(id = id)
                            favoritesAdded++
                        }
                    }
                    favorites = merged
                }
                BackupMode.REPLACE -> {
                    val usedIds = HashSet<String>()
                    favorites = backup.favorites.map { it.copy(id = uniqueId(it.id, usedIds, newId)) }
                    favoritesReplaced = favorites.size
                }
            }
        }

        if (selection.routes && backup.routes.isNotEmpty()) {
            when (mode) {
                BackupMode.MERGE -> {
                    val merged = routes.toMutableList()
                    val usedIds = merged.mapTo(HashSet()) { it.id }
                    for (incoming in backup.routes) {
                        val exists = merged.any { existing ->
                            (incoming.id.isNotEmpty() && existing.id == incoming.id) ||
                                existing.path == incoming.path
                        }
                        if (!exists) {
                            val id = uniqueId(incoming.id, usedIds, newId)
                            merged += incoming.copy(id = id)
                            routesAdded++
                        }
                    }
                    routes = merged
                }
                BackupMode.REPLACE -> {
                    val usedIds = HashSet<String>()
                    routes = backup.routes.map { it.copy(id = uniqueId(it.id, usedIds, newId)) }
                    routesReplaced = routes.size
                }
            }
        }

        if (selection.routines && backup.routines.isNotEmpty()) {
            when (mode) {
                BackupMode.MERGE -> {
                    val merged = routines.toMutableList()
                    val usedIds = merged.mapTo(HashSet()) { it.id }
                    for (incoming in backup.routines) {
                        val exists = merged.any { existing ->
                            (incoming.id.isNotEmpty() && existing.id == incoming.id) ||
                                sameRoutineContent(existing, incoming)
                        }
                        if (!exists) {
                            val id = uniqueId(incoming.id, usedIds, newId)
                            merged += incoming.copy(id = id)
                            routinesAdded++
                        }
                    }
                    routines = merged
                }
                BackupMode.REPLACE -> {
                    val usedIds = HashSet<String>()
                    routines = backup.routines.map { it.copy(id = uniqueId(it.id, usedIds, newId)) }
                    routinesReplaced = routines.size
                }
            }
        }

        if (selection.settings && backup.settings != null) {
            val nextSettings = sanitizeSettings(backup.settings)
            if (nextSettings != currentSettings || mode == BackupMode.REPLACE) {
                settings = nextSettings
                settingsApplied = nextSettings != currentSettings
            }
        }

        val nextLibrary = currentLibrary.copy(
            favorites = favorites,
            routes = routes,
            routines = routines,
        )
        val hasChanges = nextLibrary != currentLibrary || settings != currentSettings
        return BackupPlan(
            mode = mode,
            library = nextLibrary,
            settings = settings,
            favoritesAdded = favoritesAdded,
            favoritesUpdated = favoritesUpdated,
            favoritesReplaced = favoritesReplaced,
            routesAdded = routesAdded,
            routesReplaced = routesReplaced,
            routinesAdded = routinesAdded,
            routinesReplaced = routinesReplaced,
            settingsApplied = settingsApplied,
            hasChanges = hasChanges,
        )
    }

    fun librarySummary(library: Library): String {
        val parts = buildList {
            if (library.favorites.isNotEmpty()) add("${library.favorites.size} ${plural(library.favorites.size, "favorite")}")
            if (library.routes.isNotEmpty()) add("${library.routes.size} ${plural(library.routes.size, "route")}")
            if (library.routines.isNotEmpty()) add("${library.routines.size} ${plural(library.routines.size, "routine")}")
        }
        return if (parts.isEmpty()) "Settings only (library is empty)" else parts.joinToString(" · ")
    }

    fun documentSummary(doc: BackupDocument): String {
        val parts = buildList {
            if (doc.favorites.isNotEmpty()) add("${doc.favorites.size} ${plural(doc.favorites.size, "favorite")}")
            if (doc.routes.isNotEmpty()) add("${doc.routes.size} ${plural(doc.routes.size, "route")}")
            if (doc.routines.isNotEmpty()) add("${doc.routines.size} ${plural(doc.routines.size, "routine")}")
            if (doc.settings != null) add("settings")
        }
        return parts.joinToString(" · ")
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        try {
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) throw BackupException("Backup file is larger than 10 MB.")
                out.write(buf, 0, read)
            }
        } catch (e: BackupException) {
            throw e
        } catch (e: IOException) {
            throw BackupException("This file could not be read.", e)
        }
        return out.toByteArray()
    }

    private fun sanitizeDocument(doc: BackupDocument): BackupDocument {
        val favorites = deduplicateFavorites(doc.favorites.mapNotNull(::sanitizePlace))
        val routes = deduplicateRoutes(doc.routes.mapNotNull(::sanitizeRoute))
        val routines = deduplicateRoutines(doc.routines.mapNotNull(::sanitizeRoutine))
        return doc.copy(
            appVersion = doc.appVersion.trim().take(32),
            exportedAt = doc.exportedAt.coerceAtLeast(0L),
            favorites = favorites,
            routes = routes,
            routines = routines,
            settings = doc.settings?.let(::sanitizeSettings),
        )
    }

    private fun sanitizePlace(place: Place): Place? {
        if (!Geo.isValid(place.at.lat, place.at.lng)) return null
        return place.copy(
            id = place.id.trim().take(80),
            name = cleanName(place.name),
            savedAt = place.savedAt.coerceAtLeast(0L),
            tags = LibraryFilter.normalizeTags(place.tags),
        )
    }

    private fun sanitizeRoutePoint(point: RoutePoint): RoutePoint? {
        if (!Geo.isValid(point.lat, point.lng)) return null
        val ele = point.ele?.takeIf { it.isFinite() }?.coerceIn(LocationFuzz.MIN_ALTITUDE_M, LocationFuzz.MAX_ALTITUDE_M)
        val name = point.name?.trim()?.replace(Regex("\\s+"), " ")?.take(80)?.ifEmpty { null }
        return point.copy(ele = ele, name = name)
    }

    private fun sanitizeRoute(route: SavedRoute): SavedRoute? {
        val path = route.path.mapNotNull(::sanitizeRoutePoint)
        if (path.size < 2) return null
        val stops = route.stops.mapNotNull(::sanitizeRoutePoint)
        val track = route.track.mapNotNull(::sanitizeRoutePoint)
        val speed = if (route.speedKmh.isFinite()) route.speedKmh.coerceIn(1.0, 200.0) else 5.0
        val trip = route.trip?.takeIf { isValidTrip(it, path) }
        return route.copy(
            id = route.id.trim().take(80),
            name = cleanName(route.name),
            stops = stops,
            track = track,
            path = path,
            speedKmh = speed,
            savedAt = route.savedAt.coerceAtLeast(0L),
            trip = trip,
        )
    }

    private fun isValidTrip(trip: Trip, path: List<RoutePoint>): Boolean {
        if (!trip.fits(path)) return false
        if (trip.limits.any { !it.isFinite() || it <= 0.0 }) return false
        if (trip.legs.any { !it.seconds.isFinite() || it.seconds < 0.0 }) return false
        return true
    }

    private fun sanitizeRoutine(routine: Routine): Routine? {
        val steps = routine.steps.mapNotNull(::sanitizeStep)
        if (steps.isEmpty()) return null
        val schedule = routine.schedule?.let { s ->
            Schedule(
                minute = Math.floorMod(s.minute, 24 * 60),
                days = s.days.filterTo(HashSet()) { it in 1..7 },
                on = s.on,
            )
        }
        return routine.copy(
            id = routine.id.trim().take(80),
            name = cleanName(routine.name.ifBlank { steps.joinToString(", ") { it.name } }),
            steps = steps,
            schedule = schedule,
        )
    }

    private fun sanitizeStep(step: Step): Step? {
        val route = step.route?.let(::sanitizeRoute)
        val place = if (route == null) step.place?.let(::sanitizePlace) else null
        if (route == null && place == null) return null
        return step.copy(
            place = place,
            route = route,
            minutes = step.minutes.coerceIn(0, 24 * 60),
            until = step.until?.let { Math.floorMod(it, 24 * 60) },
            hint = null,
        )
    }

    fun sanitizeSettings(settings: Settings): Settings = settings.copy(
        accuracyM = LocationFuzz.clampAccuracy(settings.accuracyM),
        altitudeM = LocationFuzz.clampAltitude(settings.altitudeM),
        stillIntervalMs = STILL_INTERVALS_MS.minBy { abs(it - settings.stillIntervalMs) },
        movingIntervalMs = MOVING_INTERVALS_MS.minBy { abs(it - settings.movingIntervalMs) },
        mapCacheLimitMb = OfflineMapCache.CACHE_LIMIT_OPTIONS_MB.minBy { abs(it - OfflineMapCache.clampCacheLimitMb(settings.mapCacheLimitMb)) },
        joystickPresets = JoystickSpeedPresets.sanitize(settings.joystickPresets),
        linger = settings.linger.sanitized(),
    )

    private fun deduplicateFavorites(places: List<Place>): List<Place> {
        val out = mutableListOf<Place>()
        for (p in places) {
            val match = out.indexOfFirst { (p.id.isNotEmpty() && it.id == p.id) || samePlace(it.at, p.at) }
            if (match >= 0) {
                val prev = out[match]
                out[match] = prev.copy(tags = LibraryFilter.normalizeTags(prev.tags + p.tags))
            } else {
                out += p
            }
        }
        return out
    }

    private fun deduplicateRoutes(routes: List<SavedRoute>): List<SavedRoute> {
        val out = mutableListOf<SavedRoute>()
        for (r in routes) {
            val dup = out.any { (r.id.isNotEmpty() && it.id == r.id) || it.path == r.path }
            if (!dup) out += r
        }
        return out
    }

    private fun deduplicateRoutines(routines: List<Routine>): List<Routine> {
        val out = mutableListOf<Routine>()
        for (r in routines) {
            val dup = out.any { (r.id.isNotEmpty() && it.id == r.id) || sameRoutineContent(it, r) }
            if (!dup) out += r
        }
        return out
    }

    private fun sameRoutineContent(a: Routine, b: Routine): Boolean =
        a.name == b.name && a.steps == b.steps && a.atEnd == b.atEnd && a.schedule == b.schedule

    private fun samePlace(a: LatLng, b: LatLng): Boolean = Geo.distance(a, b) <= SAME_PLACE_M

    private fun isPlaceholderName(name: String): Boolean =
        name.equals("Unnamed", ignoreCase = true) || name.equals("Dropped pin", ignoreCase = true)

    private fun cleanName(name: String): String =
        name.trim().replace(Regex("\\s+"), " ").take(80).ifEmpty { "Unnamed" }

    private fun uniqueId(preferred: String, used: MutableSet<String>, newId: () -> String): String {
        if (preferred.isNotEmpty() && used.add(preferred)) return preferred
        while (true) {
            val candidate = newId()
            if (candidate.isNotEmpty() && used.add(candidate)) return candidate
        }
    }
}

private fun plural(count: Int, singular: String): String = if (count == 1) singular else "${singular}s"
