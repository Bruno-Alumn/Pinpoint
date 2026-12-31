package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.GpxCodec
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.map.OfflineMapCache
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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
    @Transient val skippedItems: Int = 0,
    @Transient val skippedSettings: Int = 0,
) {
    val isEmpty: Boolean
        get() = favorites.isEmpty() && routes.isEmpty() && routines.isEmpty() && settings == null

    val hasSkippedData: Boolean
        get() = skippedItems > 0 || skippedSettings > 0

    fun skippedSummary(): String? {
        if (!hasSkippedData) return null
        val parts = buildList {
            if (skippedItems > 0) add("$skippedItems damaged ${plural(skippedItems, "item")}")
            if (skippedSettings > 0) add("$skippedSettings invalid ${plural(skippedSettings, "setting")}")
        }
        return "Skipped ${parts.joinToString(" and ")} from this backup"
    }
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
    const val MAX_BYTES = 32 * 1024 * 1024

    /** Looking for the intact entries of a damaged file takes many times its size in memory. */
    private const val MAX_SALVAGE_CHARS = 10 * 1024 * 1024
    private val LEADING_VERSION = Regex("""^\s*\{\s*"format"\s*:\s*"pinpoint-backup"\s*,\s*"version"\s*:\s*(\d{1,9})""")
    internal const val MAX_JSON_DEPTH = 64
    internal const val MAX_FAVORITES = 20_000
    internal const val MAX_ROUTES = 5_000
    internal const val MAX_ROUTINES = 2_000
    internal const val MAX_STEPS_PER_ROUTINE = 1_000
    internal const val MAX_POINTS_PER_ROUTE = GpxCodec.MAX_POINTS

    private const val SAME_PLACE_M = 5.0
    private val STILL_INTERVALS_MS = listOf(1000L, 2000L, 5000L)
    private val MOVING_INTERVALS_MS = listOf(200L, 500L, 1000L)
    private val FILE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    @OptIn(ExperimentalSerializationApi::class)
    private val ENCODE_JSON = Json {
        encodeDefaults = true
        explicitNulls = false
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

    /**
     * Writes [document] to what [open] returns, which is left alone if [parse] would refuse the result.
     * It is never held in memory, where a large library leaves too little room for it.
     *
     * @throws BackupException if it would be too large.
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun write(document: BackupDocument, open: () -> OutputStream) {
        ENCODE_JSON.encodeToStream(BackupDocument.serializer(), document, SizeCheck())
        open().use { ENCODE_JSON.encodeToStream(BackupDocument.serializer(), document, it) }
    }

    private class SizeCheck : OutputStream() {
        private var size = 0L
        override fun write(b: Int) = add(1)
        override fun write(b: ByteArray, off: Int, len: Int) = add(len)
        private fun add(count: Int) {
            size += count
            if (size > MAX_BYTES) throw BackupException("This backup would be larger than 32 MB. Leave routes out, or delete long ones first.")
        }
    }

    fun parse(input: InputStream): BackupDocument {
        val bytes = readBounded(input, MAX_BYTES)
        if (bytes.size > MAX_SALVAGE_CHARS) decodeLarge(bytes)?.let { return usable(it) }
        return parse(decodeText(bytes))
    }

    /** Spares a large file the detour through text. Null if anything about it needs a closer look. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeLarge(bytes: ByteArray): BackupDocument? {
        // UTF-16, whose bytes say nothing on their own.
        if (bytes[0] == 0xFE.toByte() || bytes[0] == 0xFF.toByte()) return null
        checkJsonDepth(bytes.size, MAX_JSON_DEPTH) { bytes[it].toInt().toChar() }
        return decodeIntact { DECODE_JSON.decodeFromStream(BackupDocument.serializer(), bytes.inputStream()) }
    }

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
            }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun parse(raw: String): BackupDocument {
        val cleanRaw = raw.removePrefix("\uFEFF")
        if (cleanRaw.length > MAX_BYTES) {
            throw BackupException("Backup file is larger than 32 MB.")
        }
        checkJsonDepth(cleanRaw.length, MAX_JSON_DEPTH) { cleanRaw[it] }
        decodeIntact { DECODE_JSON.decodeFromString(BackupDocument.serializer(), cleanRaw) }?.let { return usable(it) }
        if (cleanRaw.length > MAX_SALVAGE_CHARS) {
            // Too large to look at closely, but Pinpoint writes its version first.
            val version = LEADING_VERSION.find(cleanRaw.take(256))?.groupValues?.get(1)?.toIntOrNull() ?: 0
            throw BackupException(if (version > CURRENT_VERSION) "This backup needs a newer version of Pinpoint." else "This file is not a valid Pinpoint backup.")
        }
        val root = try {
            DECODE_JSON.parseToJsonElement(cleanRaw) as? JsonObject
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

        return usable(decodeDocumentResilient(root, version))
    }

    private fun usable(decoded: BackupDocument): BackupDocument {
        val sanitized = sanitizeDocument(decoded)
        if (sanitized.isEmpty) {
            throw BackupException("This backup has nothing to restore.")
        }
        return sanitized
    }

    /** Null if anything about the file needs a closer look. */
    private inline fun decodeIntact(decode: () -> BackupDocument): BackupDocument? = try {
        decode().takeIf { it.format == FORMAT && it.version in 1..CURRENT_VERSION }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * Decodes a backup root object item-by-item so a single corrupted favorite, route, or routine
     * entry cannot discard the rest of a valid backup, tracking skipped counts for UI disclosure.
     */
    private fun decodeDocumentResilient(root: JsonObject, version: Int): BackupDocument {
        val appVersion = (root["appVersion"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val exportedAt = (root["exportedAt"] as? JsonPrimitive)?.longOrNull ?: 0L
        val (favorites, favSkipped) = decodeList(root["favorites"], Place.serializer())
        val (routes, routeSkipped) = decodeList(root["routes"], SavedRoute.serializer())
        val (routines, routineSkipped) = decodeList(root["routines"], Routine.serializer())
        val settingsElement = root["settings"]
        val (settings, settingsSkipped) = when {
            settingsElement == null || settingsElement is JsonNull -> null to 0
            settingsElement is JsonObject -> decodeSettingsResilient(settingsElement)
            else -> null to 1
        }
        return BackupDocument(
            format = FORMAT,
            version = version,
            appVersion = appVersion,
            exportedAt = exportedAt,
            favorites = favorites,
            routes = routes,
            routines = routines,
            settings = settings,
            skippedItems = favSkipped + routeSkipped + routineSkipped,
            skippedSettings = settingsSkipped,
        )
    }

    /**
     * Decodes [obj] into [Settings]. If a single sub-field is corrupt (for example a malformed
     * preset or linger block), strips only the failing keys so all other settings survive.
     */
    internal fun decodeSettingsResilient(obj: JsonObject): Pair<Settings?, Int> {
        try {
            return DECODE_JSON.decodeFromJsonElement(Settings.serializer(), obj) to 0
        } catch (_: SerializationException) {
            // Fall through to per-key salvage.
        } catch (_: IllegalArgumentException) {
            // Fall through to per-key salvage.
        }
        val validEntries = LinkedHashMap<String, JsonElement>(obj.size)
        var droppedKeys = 0
        for ((k, v) in obj) {
            if (probeSettingsEntry(k, v) != null) validEntries[k] = v else droppedKeys++
        }
        if (validEntries.isEmpty()) return null to droppedKeys.coerceAtLeast(1)
        val parsed = try {
            DECODE_JSON.decodeFromJsonElement(Settings.serializer(), JsonObject(validEntries))
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return if (parsed != null) parsed to droppedKeys else null to obj.size.coerceAtLeast(1)
    }

    private fun probeSettingsEntry(key: String, value: JsonElement): Settings? = try {
        DECODE_JSON.decodeFromJsonElement(Settings.serializer(), JsonObject(mapOf(key to value)))
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun <T> decodeList(element: JsonElement?, serializer: KSerializer<T>): Pair<List<T>, Int> {
        if (element == null || element is JsonNull) return emptyList<T>() to 0
        val array = element as? JsonArray ?: return emptyList<T>() to 1
        val out = ArrayList<T>(array.size)
        var skipped = 0
        for (item in array) {
            try {
                out += DECODE_JSON.decodeFromJsonElement(serializer, item)
            } catch (_: SerializationException) {
                // Skip damaged individual record rather than failing the whole backup.
                skipped++
            } catch (_: IllegalArgumentException) {
                // Skip damaged individual record rather than failing the whole backup.
                skipped++
            }
        }
        return out to skipped
    }

    /** Linear O(N) nesting guard to prevent StackOverflowError in recursive JSON parsing. */
    private inline fun checkJsonDepth(length: Int, maxDepth: Int, charAt: (Int) -> Char) {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in 0 until length) {
            val c = charAt(i)
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> if (++depth > maxDepth) throw BackupException("This file is not a valid Pinpoint backup.")
                '}', ']' -> if (depth > 0) depth--
            }
        }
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
                    val index = PlaceIndex(merged)
                    val usedIds = merged.mapTo(HashSet()) { it.id }
                    for (incoming in backup.favorites) {
                        val matchIdx = index.findFirstMatch(incoming.at)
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
                            val nextIdx = merged.size
                            merged += incoming.copy(id = id)
                            index.add(nextIdx, incoming.at)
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
                    val existingPaths = merged.mapTo(HashSet()) { it.path }
                    for (incoming in backup.routes) {
                        if (existingPaths.add(incoming.path)) {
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
                        // An older version of a routine edited since. Both would start by themselves.
                        val older = incoming.id.isNotBlank() && routines.any { it.id == incoming.id && !sameRoutineContent(it, incoming) }
                        val added = if (older) incoming.copy(schedule = incoming.schedule?.copy(on = false)) else incoming
                        val exists = merged.any { sameRoutineContent(it, incoming) || sameRoutineContent(it, added) }
                        if (!exists) {
                            val id = uniqueId(incoming.id, usedIds, newId)
                            merged += added.copy(id = id)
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
            // Whether other apps may move the mock location is decided on this phone, never by a file.
            val nextSettings = sanitizeSettings(backup.settings).copy(commands = currentSettings.commands)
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
        val chunks = ArrayList<ByteArray>()
        val buf = ByteArray(64 * 1024)
        var total = 0
        try {
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > maxBytes) throw BackupException("Backup file is larger than 32 MB.")
                chunks += buf.copyOf(read)
            }
        } catch (e: BackupException) {
            throw e
        } catch (e: IOException) {
            throw BackupException("This file could not be read.", e)
        }
        val out = ByteArray(total)
        var at = 0
        for (chunk in chunks) {
            chunk.copyInto(out, at)
            at += chunk.size
        }
        return out
    }

    private fun sanitizeDocument(doc: BackupDocument): BackupDocument {
        val rawFavs = doc.favorites.take(MAX_FAVORITES)
        val rawRoutes = doc.routes.take(MAX_ROUTES)
        val rawRoutines = doc.routines.take(MAX_ROUTINES)
        val cappedDropped = (doc.favorites.size - rawFavs.size) +
            (doc.routes.size - rawRoutes.size) +
            (doc.routines.size - rawRoutines.size)
        val validFavs = rawFavs.mapNotNull(::sanitizePlace)
        val validRoutes = rawRoutes.mapNotNull(::sanitizeRoute)
        val validRoutines = rawRoutines.mapNotNull(::sanitizeRoutine)
        val sanitizedDropped = cappedDropped +
            (rawFavs.size - validFavs.size) +
            (rawRoutes.size - validRoutes.size) +
            (rawRoutines.size - validRoutines.size)
        val favorites = deduplicateFavorites(validFavs)
        val routes = deduplicateRoutes(validRoutes)
        val routines = deduplicateRoutines(validRoutines)
        return doc.copy(
            appVersion = doc.appVersion.trim().take(32),
            exportedAt = doc.exportedAt.coerceAtLeast(0L),
            favorites = favorites,
            routes = routes,
            routines = routines,
            settings = doc.settings?.let(::sanitizeSettings),
            skippedItems = doc.skippedItems + sanitizedDropped,
        )
    }

    private fun sanitizePlace(place: Place): Place? {
        if (!Geo.isValid(place.at.lat, place.at.lng)) return null
        return place.copy(
            id = place.id.trim().take(80),
            name = cleanName(place.name),
            at = LatLng(normZero(place.at.lat), normZero(place.at.lng)),
            savedAt = place.savedAt.coerceAtLeast(0L),
            tags = LibraryFilter.normalizeTags(place.tags),
        )
    }

    private fun sanitizeRoutePoint(point: RoutePoint): RoutePoint? {
        if (!Geo.isValid(point.lat, point.lng)) return null
        val ele = point.ele?.takeIf { it.isFinite() }?.coerceIn(LocationFuzz.MIN_ALTITUDE_M, LocationFuzz.MAX_ALTITUDE_M)?.let(::normZero)
        val name = point.name?.trim()?.replace(Regex("\\s+"), " ")?.take(80)?.ifEmpty { null }
        return point.copy(lat = normZero(point.lat), lng = normZero(point.lng), ele = ele, name = name)
    }

    private fun normZero(v: Double): Double = if (v == 0.0) 0.0 else v

    private fun sanitizeRoute(route: SavedRoute): SavedRoute? {
        if (route.path.size > MAX_POINTS_PER_ROUTE) return null
        val path = route.path.mapNotNull(::sanitizeRoutePoint)
        if (path.size < 2) return null
        val stops = route.stops.take(MAX_POINTS_PER_ROUTE).mapNotNull(::sanitizeRoutePoint)
        val track = route.track.take(MAX_POINTS_PER_ROUTE).mapNotNull(::sanitizeRoutePoint)
        val speed = if (route.speedKmh.isFinite()) route.speedKmh.coerceIn(0.5, 300.0) else 5.0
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
        val steps = routine.steps.take(MAX_STEPS_PER_ROUTINE).mapNotNull(::sanitizeStep)
        if (steps.isEmpty()) return null
        val schedule = routine.schedule?.let { s ->
            val validDays = s.days.filterTo(HashSet()) { it in 1..7 }
            Schedule(
                minute = Math.floorMod(s.minute, 24 * 60),
                days = validDays,
                on = s.on && validDays.isNotEmpty(),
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
            minutes = step.minutes.coerceIn(0, Step.MAX_STAY_MINUTES),
            until = step.until?.let { Math.floorMod(it, 24 * 60) },
            hint = null,
        )
    }

    fun sanitizeSettings(settings: Settings): Settings {
        val still = settings.stillIntervalMs.coerceIn(0L, 60_000L)
        val moving = settings.movingIntervalMs.coerceIn(0L, 60_000L)
        return settings.copy(
            accuracyM = LocationFuzz.clampAccuracy(settings.accuracyM),
            altitudeM = LocationFuzz.clampAltitude(settings.altitudeM),
            stillIntervalMs = STILL_INTERVALS_MS.minBy { abs(it - still) },
            movingIntervalMs = MOVING_INTERVALS_MS.minBy { abs(it - moving) },
            mapCacheLimitMb = OfflineMapCache.CACHE_LIMIT_OPTIONS_MB.minBy { abs(it - OfflineMapCache.clampCacheLimitMb(settings.mapCacheLimitMb)) },
            joystickPresets = JoystickSpeedPresets.sanitize(settings.joystickPresets),
            linger = settings.linger.sanitized(),
        )
    }

    private fun deduplicateFavorites(places: List<Place>): List<Place> {
        val out = mutableListOf<Place>()
        val index = PlaceIndex(out)
        val seenIds = HashSet<String>(places.size)
        for (p in places) {
            val match = index.findFirstMatch(p.at)
            if (match >= 0) {
                val prev = out[match]
                out[match] = prev.copy(tags = LibraryFilter.normalizeTags(prev.tags + p.tags))
            } else {
                val unique = if (p.id.isNotEmpty() && !seenIds.add(p.id)) p.copy(id = "") else p
                val nextIdx = out.size
                out += unique
                index.add(nextIdx, unique.at)
            }
        }
        return out
    }

    /** O(1) spatial lookup matching [samePlace] across the globe, including ±180° antimeridian and polar caps. */
    private class PlaceIndex(private val places: List<Place>) {
        private val cells = HashMap<Long, MutableList<Int>>(places.size.coerceAtLeast(16))
        private val polar = ArrayList<Int>()

        init {
            for (i in places.indices) add(i, places[i].at)
        }

        fun add(index: Int, at: LatLng) {
            if (abs(at.lat) > POLAR_LAT_CUTOFF) {
                polar += index
                return
            }
            val key = cellKey(latCell(at.lat), lngCell(at.lng))
            cells.getOrPut(key) { ArrayList(2) }.add(index)
        }

        fun findFirstMatch(at: LatLng): Int {
            var best = Int.MAX_VALUE
            if (abs(at.lat) > POLAR_LAT_CUTOFF - LAT_CELL_DEG) {
                for (idx in polar) {
                    if (idx < best && samePlace(places[idx].at, at)) best = idx
                }
            }
            if (abs(at.lat) <= POLAR_LAT_CUTOFF + LAT_CELL_DEG) {
                val cLat = latCell(at.lat)
                val cLng = lngCell(at.lng)
                for (dLat in -1..1) {
                    val nLat = cLat + dLat
                    for (dLng in -1..1) {
                        val nLng = Math.floorMod(cLng + dLng, LNG_CELL_COUNT)
                        val bucket = cells[cellKey(nLat, nLng)] ?: continue
                        for (idx in bucket) {
                            if (idx < best && samePlace(places[idx].at, at)) best = idx
                        }
                    }
                }
            }
            return if (best == Int.MAX_VALUE) -1 else best
        }

        private fun latCell(lat: Double): Int = kotlin.math.floor(lat / LAT_CELL_DEG).toInt()
        private fun lngCell(lng: Double): Int =
            Math.floorMod(kotlin.math.floor((Geo.normalizeLng(lng) + 180.0) / LNG_CELL_DEG).toInt(), LNG_CELL_COUNT)
        private fun cellKey(latCell: Int, lngCell: Int): Long =
            (latCell.toLong() shl 32) or (lngCell.toLong() and 0xFFFFFFFFL)

        companion object {
            private const val LAT_CELL_DEG = 0.0001
            private const val LNG_CELL_DEG = 0.001
            private const val LNG_CELL_COUNT = 360_000
            private const val POLAR_LAT_CUTOFF = 85.0
        }
    }

    private fun deduplicateRoutes(routes: List<SavedRoute>): List<SavedRoute> {
        val out = mutableListOf<SavedRoute>()
        val seenPaths = HashSet<List<RoutePoint>>(routes.size)
        val seenIds = HashSet<String>(routes.size)
        for (r in routes) {
            if (seenPaths.add(r.path)) {
                val unique = if (r.id.isNotEmpty() && !seenIds.add(r.id)) r.copy(id = "") else r
                out += unique
            }
        }
        return out
    }

    private fun deduplicateRoutines(routines: List<Routine>): List<Routine> {
        val out = mutableListOf<Routine>()
        val seenIds = HashSet<String>(routines.size)
        for (r in routines) {
            val dup = out.any { sameRoutineContent(it, r) }
            if (!dup) {
                val unique = if (r.id.isNotEmpty() && !seenIds.add(r.id)) r.copy(id = "") else r
                out += unique
            }
        }
        return out
    }

    private fun sameRoutineContent(a: Routine, b: Routine): Boolean =
        a.name == b.name && a.steps == b.steps && a.atEnd == b.atEnd && a.schedule == b.schedule

    private fun samePlace(a: LatLng, b: LatLng): Boolean =
        abs(a.lat - b.lat) <= 0.0001 && Geo.distance(a, b) <= SAME_PLACE_M

    private fun isPlaceholderName(name: String): Boolean =
        name.equals("Unnamed", ignoreCase = true) || name.equals("Dropped pin", ignoreCase = true)

    private fun cleanName(name: String): String =
        name.trim().replace(Regex("\\s+"), " ").take(80).ifEmpty { "Unnamed" }

    private fun uniqueId(preferred: String, used: MutableSet<String>, newId: () -> String): String {
        val trimmed = preferred.trim()
        if (trimmed.isNotEmpty() && used.add(trimmed)) return trimmed
        repeat(64) {
            val candidate = newId().trim()
            if (candidate.isNotEmpty() && used.add(candidate)) return candidate
        }
        while (true) {
            val fallback = UUID.randomUUID().toString()
            if (used.add(fallback)) return fallback
        }
    }
}

private fun plural(count: Int, singular: String): String = if (count == 1) singular else "${singular}s"
