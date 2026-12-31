package io.github.brunoalumn.pinpoint.data

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineRun
import io.github.brunoalumn.pinpoint.auto.RoutineTemplates
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.RouteProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Snapshot of a removed library entry paired with its original index for one-tap Undo. */
@Immutable
data class RemovedItem<T>(val item: T, val index: Int)

/**
 * Everything Pinpoint remembers, in two JSON files. The library (favorites, routes, history)
 * can grow large, so the small preferences that change often live apart from it.
 */
class PinpointStore(
    dir: File,
    private val io: Executor,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val libraryFile = JsonFile(File(dir, "library.json"), Library.serializer(), Library(), ::salvageLibrary)
    private val prefsFile = JsonFile(File(dir, "prefs.json"), Prefs.serializer(), Prefs(), ::salvagePrefs)
    private val backupLock = Any()

    val library: StateFlow<Library> = libraryFile.state
    val prefs: StateFlow<Prefs> = prefsFile.state

    // Favorites

    /** Saves a place. Saving the same spot again renames the existing favorite and preserves tags unless new ones are given. */
    fun addFavorite(name: String, at: LatLng, tags: List<String> = emptyList()): Place {
        if (!Geo.isValid(at.lat, at.lng)) {
            return Place("", clean(name), at, clock(), LibraryFilter.normalizeTags(tags))
        }
        return libraryFile.updateReturning { lib ->
            val twin = lib.favorites.firstOrNull { samePlace(it.at, at) }
            val normalized = LibraryFilter.normalizeTags(tags)
            val place = twin?.copy(
                name = clean(name),
                tags = if (normalized.isNotEmpty()) normalized else twin.tags,
            ) ?: Place(newId(), clean(name), at, clock(), normalized)
            val updated = lib.copy(
                favorites = if (twin == null) listOf(place) + lib.favorites else lib.favorites.replace(place) { it.id == twin.id },
            )
            updated to place
        }
    }

    fun updateFavorite(id: String, name: String, at: LatLng, tags: List<String>? = null) {
        if (!Geo.isValid(at.lat, at.lng)) return
        libraryFile.update { lib ->
            val normalized = tags?.let(LibraryFilter::normalizeTags)
            lib.copy(
                favorites = lib.favorites
                    .filterNot { it.id != id && samePlace(it.at, at) }
                    .map {
                        if (it.id == id) it.copy(name = clean(name), at = at, tags = normalized ?: it.tags)
                        else it
                    },
            )
        }
    }

    fun setFavoriteTags(id: String, tags: List<String>) = libraryFile.update { lib ->
        val normalized = LibraryFilter.normalizeTags(tags)
        lib.copy(
            favorites = lib.favorites.map { if (it.id == id) it.copy(tags = normalized) else it },
        )
    }

    fun removeFavorite(id: String) {
        removeFavoriteForUndo(id)
    }

    /** Atomically removes a favorite and returns its snapshot + index for one-tap Undo. */
    fun removeFavoriteForUndo(id: String): RemovedItem<Place>? = libraryFile.updateReturning { lib ->
        val index = lib.favorites.indexOfFirst { it.id == id }
        val removed = lib.favorites.getOrNull(index) ?: return@updateReturning lib to null
        lib.copy(favorites = lib.favorites.filterNot { it.id == id }) to RemovedItem(removed, index)
    }

    fun restoreFavorite(place: Place, index: Int) = libraryFile.update { lib ->
        if (lib.favorites.any { it.id == place.id }) return@update lib
        val cleaned = place.copy(tags = LibraryFilter.normalizeTags(place.tags))
        val withoutTwin = lib.favorites.filterNot { samePlace(it.at, cleaned.at) }
        lib.copy(favorites = withoutTwin.insert(index, cleaned))
    }

    fun favoriteAt(at: LatLng): Place? = library.value.favorites.firstOrNull { samePlace(it.at, at) }

    // Routes

    /** Saves a route. The same id, or the same path under a new name, updates in place. */
    fun saveRoute(route: SavedRoute): SavedRoute = libraryFile.updateReturning { lib ->
        val cleanId = route.id.trim()
        val twin = lib.routes.firstOrNull { (cleanId.isNotEmpty() && it.id == cleanId) || it.path == route.path }
        val saved = route.copy(
            id = twin?.id ?: cleanId.ifEmpty(newId),
            name = clean(route.name),
            savedAt = clock(),
        )
        val updated = lib.copy(
            routes = if (twin == null) listOf(saved) + lib.routes else lib.routes.replace(saved) { it.id == twin.id },
        )
        updated to saved
    }

    fun renameRoute(id: String, name: String) = libraryFile.update { lib ->
        lib.copy(routes = lib.routes.map { if (it.id == id) it.copy(name = clean(name)) else it })
    }

    fun removeRoute(id: String) {
        removeRouteForUndo(id)
    }

    /** Atomically removes a saved route and returns its snapshot + index for one-tap Undo. */
    fun removeRouteForUndo(id: String): RemovedItem<SavedRoute>? = libraryFile.updateReturning { lib ->
        val index = lib.routes.indexOfFirst { it.id == id }
        val removed = lib.routes.getOrNull(index) ?: return@updateReturning lib to null
        lib.copy(routes = lib.routes.filterNot { it.id == id }) to RemovedItem(removed, index)
    }

    fun restoreRoute(route: SavedRoute, index: Int) = libraryFile.update { lib ->
        if (lib.routes.any { it.id == route.id }) return@update lib
        val withoutTwin = lib.routes.filterNot { it.path == route.path }
        lib.copy(routes = withoutTwin.insert(index, route))
    }

    // Routines

    fun saveRoutine(routine: Routine): Routine {
        val saved = routine.copy(id = routine.id.trim().ifEmpty(newId), name = clean(routine.name))
        libraryFile.update { lib ->
            val known = lib.routines.any { it.id == saved.id }
            lib.copy(routines = if (known) lib.routines.replace(saved) { it.id == saved.id } else lib.routines + saved)
        }
        return saved
    }

    /** Gives [place] its [name] in every routine that goes there, and in names made up of their places. */
    fun nameSteps(place: Place, name: String) = libraryFile.update { lib ->
        if (lib.routines.none { r -> r.steps.any { it.place == place } }) return@update lib
        lib.copy(
            routines = lib.routines.map { r ->
                val steps = r.steps.map { if (it.place == place) it.copy(place = place.copy(name = clean(name))) else it }
                val named = r.name == clean(r.steps.joinToString(", ") { it.name })
                if (steps == r.steps) r else r.copy(steps = steps, name = if (named) clean(steps.joinToString(", ") { it.name }) else r.name)
            },
        )
    }

    fun duplicateRoutine(id: String): Routine? = libraryFile.updateReturning { lib ->
        val index = lib.routines.indexOfFirst { it.id == id }
        val source = lib.routines.getOrNull(index) ?: return@updateReturning lib to null
        val draft = RoutineTemplates.duplicate(source, lib.routines.map { it.name })
        val copy = draft.copy(id = newId(), name = clean(draft.name))
        lib.copy(routines = lib.routines.insert(index + 1, copy)) to copy
    }

    fun removeRoutine(id: String) {
        removeRoutineForUndo(id)
    }

    /** Atomically removes a routine and returns its snapshot + index for one-tap Undo. */
    fun removeRoutineForUndo(id: String): RemovedItem<Routine>? = libraryFile.updateReturning { lib ->
        val index = lib.routines.indexOfFirst { it.id == id }
        val removed = lib.routines.getOrNull(index) ?: return@updateReturning lib to null
        lib.copy(routines = lib.routines.filterNot { it.id == id }) to RemovedItem(removed, index)
    }

    fun restoreRoutine(routine: Routine, index: Int) = libraryFile.update { lib ->
        if (lib.routines.any { it.id == routine.id }) lib else lib.copy(routines = lib.routines.insert(index, routine))
    }

    // History

    /** Records a use. Repeats move to the top instead of piling up. */
    fun recordPlace(name: String, at: LatLng) {
        if (!Geo.isValid(at.lat, at.lng)) return
        record(HistoryEntry(newId(), clean(name), at, clock())) {
            it.route == null && samePlace(it.at, at)
        }
    }

    fun recordRoute(route: SavedRoute) {
        val start = route.path.firstOrNull()?.takeIf { Geo.isValid(it.lat, it.lng) } ?: return
        record(HistoryEntry(newId(), clean(route.name), start.latLng, clock(), route)) {
            it.route?.path == route.path
        }
    }

    private fun record(entry: HistoryEntry, isRepeat: (HistoryEntry) -> Boolean) = libraryFile.update { lib ->
        lib.copy(history = (listOf(entry) + lib.history.filterNot(isRepeat)).capped())
    }

    fun removeHistory(id: String) {
        removeHistoryForUndo(id)
    }

    /** Atomically removes one history entry and returns its snapshot + index for one-tap Undo. */
    fun removeHistoryForUndo(id: String): RemovedItem<HistoryEntry>? = libraryFile.updateReturning { lib ->
        val index = lib.history.indexOfFirst { it.id == id }
        val removed = lib.history.getOrNull(index) ?: return@updateReturning lib to null
        lib.copy(history = lib.history.filterNot { it.id == id }) to RemovedItem(removed, index)
    }

    fun restoreHistoryEntry(entry: HistoryEntry, index: Int) = libraryFile.update { lib ->
        if (lib.history.any { it.id == entry.id }) return@update lib
        val withoutTwin = lib.history.filterNot { sameHistoryEntry(it, entry) }
        lib.copy(history = withoutTwin.insert(index, entry).capped())
    }

    fun clearHistory() = libraryFile.update { it.copy(history = emptyList()) }

    fun restoreHistory(entries: List<HistoryEntry>) = libraryFile.update { lib ->
        val merged = ArrayList<HistoryEntry>(lib.history.size + entries.size)
        for (item in (lib.history + entries).sortedByDescending { it.usedAt }) {
            if (merged.none { it.id == item.id || sameHistoryEntry(it, item) }) {
                merged += item
                if (merged.size >= MAX_HISTORY) break
            }
        }
        lib.copy(history = merged.capped())
    }

    /** Recorded tracks can be huge, and the file must stay small enough to load. The latest entry always stays. */
    private fun List<HistoryEntry>.capped(): List<HistoryEntry> {
        var points = 0
        return take(MAX_HISTORY).filterIndexed { i, entry ->
            val size = entry.route?.let { it.path.size + it.track.size + it.stops.size } ?: 0
            (i == 0 || points + size <= MAX_HISTORY_POINTS).also { fits -> if (fits) points += size }
        }
    }

    // Backup

    /**
     * Applies a backup document atomically across library and settings, returning the computed plan
     * alongside an exact snapshot of the previous state for one-tap undo.
     */
    fun applyBackup(
        backup: BackupDocument,
        selection: BackupSelection,
        mode: BackupMode,
    ): Pair<BackupPlan, BackupSnapshot> {
        var libChanged = false
        var prefsChanged = false
        val outcome = synchronized(backupLock) {
            synchronized(libraryFile) {
                synchronized(prefsFile) {
                    val prevLibrary = libraryFile.currentLocked()
                    val prevPrefs = prefsFile.currentLocked()
                    val prevSettings = prevPrefs.settings
                    val computed = PinpointBackup.plan(prevLibrary, prevSettings, backup, selection, mode, newId)
                    libChanged = libraryFile.setLocked(computed.library)
                    val prevRun = prevPrefs.run
                    val nextRun = if (prevRun != null && prevRun.routine.id.isNotEmpty()) {
                        val matching = computed.library.routines.firstOrNull { it.id == prevRun.routine.id }
                        val stillValid = matching != null && matching.isReady &&
                            matching.steps == prevRun.routine.steps && matching.atEnd == prevRun.routine.atEnd
                        if (stillValid) prevRun else null
                    } else {
                        prevRun
                    }
                    prefsChanged = if (computed.settings != prevSettings || nextRun != prevRun) {
                        prefsFile.setLocked(prevPrefs.copy(settings = computed.settings, run = nextRun))
                    } else {
                        false
                    }
                    computed to BackupSnapshot(prevLibrary, prevSettings)
                }
            }
        }
        if (libChanged) libraryFile.scheduleFlush()
        if (prefsChanged) prefsFile.scheduleFlush()
        return outcome
    }

    fun restoreSnapshot(snapshot: BackupSnapshot) {
        var libChanged = false
        var prefsChanged = false
        synchronized(backupLock) {
            synchronized(libraryFile) {
                synchronized(prefsFile) {
                    // Places visited since the restore stay in the history.
                    val history = libraryFile.currentLocked().history
                    libChanged = libraryFile.setLocked(snapshot.library.copy(history = history))
                    val prevPrefs = prefsFile.currentLocked()
                    prefsChanged = prefsFile.setLocked(prevPrefs.copy(settings = snapshot.settings))
                }
            }
        }
        if (libChanged) libraryFile.scheduleFlush()
        if (prefsChanged) prefsFile.scheduleFlush()
    }

    // Preferences

    fun updatePrefs(change: (Prefs) -> Prefs) = prefsFile.update(change)

    fun setLastPaused(paused: Boolean) = prefsFile.update {
        if (it.lastPaused == paused) it else it.copy(lastPaused = paused)
    }

    fun updateSettings(change: (Settings) -> Settings) = prefsFile.update { it.copy(settings = change(it.settings)) }

    @OptIn(ExperimentalSerializationApi::class)
    private inner class JsonFile<T : Any>(
        private val file: File,
        private val serializer: KSerializer<T>,
        empty: T,
        private val salvage: ((String) -> T?)? = null,
    ) {
        private var salvagedOnLoad = false
        private val initial = load()
        private val flow = MutableStateFlow(initial ?: empty)
        val state = flow.asStateFlow()

        private val scheduled = AtomicBoolean(false)
        private val writeLock = Any()
        private var lastSaved: T? = if (salvagedOnLoad) null else initial

        init {
            if (salvagedOnLoad) scheduleFlush()
        }

        fun currentLocked(): T = flow.value

        fun setLocked(next: T): Boolean {
            if (next == flow.value) return false
            flow.value = next
            return true
        }

        fun scheduleFlush() {
            if (scheduled.compareAndSet(false, true)) {
                // Coalesces rapid bursts into a single serialized write + fsync.
                io.execute(::flush)
            }
        }

        fun update(change: (T) -> T) {
            updateReturning { current -> change(current) to Unit }
        }

        fun <R> updateReturning(change: (T) -> Pair<T, R>): R {
            val result: R
            val changed: Boolean
            synchronized(this) {
                val prev = flow.value
                val (next, out) = change(prev)
                result = out
                changed = next != prev
                if (changed) flow.value = next
            }
            if (changed) scheduleFlush()
            return result
        }

        private fun flush() {
            while (scheduled.getAndSet(false)) {
                save()
            }
        }

        private fun load(): T? {
            val staleTmp = File(file.path + ".tmp")
            if (staleTmp.exists()) staleTmp.delete()
            if (!file.exists()) return null
            if (file.length() > MAX_STORE_BYTES) {
                quarantine()
                return null
            }
            return try {
                // A library full of long tracks is too large to hold as text as well.
                file.inputStream().buffered().use { JSON.decodeFromStream(serializer, it) }
            } catch (_: IOException) {
                quarantine()
                null
            } catch (_: SerializationException) {
                rescue()
            } catch (_: IllegalArgumentException) {
                rescue()
            }
        }

        private fun rescue(): T? {
            // Picking a larger file apart could run out of memory on every launch.
            val raw = if (file.length() > MAX_SALVAGE_BYTES) null else try {
                file.readText(StandardCharsets.UTF_8)
            } catch (_: IOException) {
                null
            }
            quarantine()
            return raw?.let { salvage?.invoke(it) }?.also { salvagedOnLoad = true }
        }

        private fun quarantine() {
            // Keep the unreadable file for rescue rather than overwriting it; replace any prior backup so renameTo succeeds.
            val target = File(file.path + ".damaged")
            if (target.exists()) target.delete()
            if (!file.renameTo(target)) file.delete()
        }

        private fun save() {
            synchronized(writeLock) {
                val snapshot = flow.value
                if (snapshot == lastSaved) return
                val temp = File(file.path + ".tmp")
                var committed = false
                try {
                    file.parentFile?.mkdirs()
                    temp.outputStream().use {
                        val buffered = it.buffered()
                        JSON.encodeToStream(serializer, snapshot, buffered)
                        buffered.flush()
                        it.fd.sync()
                    }
                    // Better to miss a change than to keep what could not be loaded again.
                    if (temp.length() <= MAX_STORE_BYTES && temp.renameTo(file)) {
                        lastSaved = snapshot
                        committed = true
                    }
                } catch (_: IOException) {
                    // A full disk loses this save, not the running session; the next change retries.
                } catch (_: SerializationException) {
                    // Nothing that can be written.
                } catch (_: IllegalArgumentException) {
                    // Nothing that can be written.
                } finally {
                    if (!committed) temp.delete()
                }
            }
        }
    }

    companion object {
        const val MAX_HISTORY = 50
        internal const val MAX_HISTORY_POINTS = 450_000
        private const val MAX_STORE_BYTES = 96L * 1024 * 1024
        private const val MAX_SALVAGE_BYTES = 10L * 1024 * 1024
        private const val SAME_PLACE_M = 5.0
        private val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        /** Salvages valid records item-by-item when a structurally valid library.json has a damaged entry. */
        private fun salvageLibrary(raw: String): Library? {
            val root = try {
                JSON.parseToJsonElement(raw) as? JsonObject
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null

            fun <E> decodeItems(key: String, ser: KSerializer<E>, valid: (E) -> Boolean = { true }): List<E> {
                val arr = root[key] as? JsonArray ?: return emptyList()
                val out = ArrayList<E>(arr.size)
                for (el in arr) {
                    val decoded = try {
                        JSON.decodeFromJsonElement(ser, el)
                    } catch (_: SerializationException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                    if (decoded != null && valid(decoded)) out += decoded
                }
                return out
            }

            val favorites = decodeItems("favorites", Place.serializer()) { Geo.isValid(it.at.lat, it.at.lng) }
            val routes = decodeItems("routes", SavedRoute.serializer()) { r ->
                r.path.size >= 2 && r.path.all { Geo.isValid(it.lat, it.lng) }
            }
            val history = decodeItems("history", HistoryEntry.serializer()) { Geo.isValid(it.at.lat, it.at.lng) }
                .take(MAX_HISTORY)
            val routines = decodeItems("routines", Routine.serializer()) { it.steps.isNotEmpty() }
            val salvaged = Library(favorites, routes, history, routines)
            return if (favorites.isEmpty() && routes.isEmpty() && history.isEmpty() && routines.isEmpty()) null else salvaged
        }

        /** Salvages valid preference fields individually when prefs.json has a corrupt entry or schema drift. */
        private fun salvagePrefs(raw: String): Prefs? {
            val root = try {
                JSON.parseToJsonElement(raw) as? JsonObject
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null

            var recovered = false
            fun <E> decodeField(key: String, ser: KSerializer<E>, valid: (E) -> Boolean = { true }): E? {
                val el = root[key] ?: return null
                val decoded = try {
                    JSON.decodeFromJsonElement(ser, el)
                } catch (_: SerializationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
                return decoded?.takeIf(valid)?.also { recovered = true }
            }

            val settings = (root["settings"] as? JsonObject)
                ?.let { PinpointBackup.decodeSettingsResilient(it).first }
                ?.let {
                    recovered = true
                    PinpointBackup.sanitizeSettings(it)
                }
                ?: Settings()
            val lastPlace = decodeField("lastPlace", Place.serializer()) { Geo.isValid(it.at.lat, it.at.lng) }
            val lastLinger = (root["lastLinger"] as? JsonPrimitive)?.booleanOrNull?.also { recovered = true } ?: false
            val lastPaused = (root["lastPaused"] as? JsonPrimitive)?.booleanOrNull?.also { recovered = true } ?: false
            val held = decodeField("held", Place.serializer()) { Geo.isValid(it.at.lat, it.at.lng) }
            val heldAlong = decodeField("heldAlong", RouteProgress.serializer()) { held != null && it.isValid }
            val injecting = (root["mocking"] as? JsonPrimitive)?.booleanOrNull ?: false
            val run = decodeField("run", RoutineRun.serializer()) {
                it.routine.isReady && it.step in it.routine.steps.indices
            }
            val camera = decodeField("camera", CameraPosition.serializer()) {
                Geo.isValid(it.center.lat, it.center.lng) && it.zoom.isFinite()
            }
            val askedLocation = (root["askedLocation"] as? JsonPrimitive)?.booleanOrNull?.also { recovered = true } ?: false
            val joystick = decodeField("joystick", JoystickPrefs.serializer()) ?: JoystickPrefs()
            val offlineRegions = (root["offlineRegions"] as? JsonArray)?.let { arr ->
                val out = ArrayList<OfflineRegion>(arr.size)
                for (el in arr) {
                    val region = try {
                        JSON.decodeFromJsonElement(OfflineRegion.serializer(), el)
                    } catch (_: SerializationException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                    if (region != null && Geo.isValid(region.bounds.center.lat, region.bounds.center.lng)) {
                        out += region
                    }
                }
                if (out.isNotEmpty()) recovered = true
                out
            } ?: emptyList()

            if (!recovered) return null
            return Prefs(
                settings = settings,
                lastPlace = lastPlace,
                lastLinger = lastLinger,
                lastPaused = lastPaused,
                held = held,
                heldAlong = heldAlong,
                injecting = injecting,
                run = run,
                camera = camera,
                askedLocation = askedLocation,
                joystick = joystick,
                offlineRegions = offlineRegions,
            )
        }

        private fun samePlace(a: LatLng, b: LatLng) = abs(a.lat - b.lat) <= 0.0001 && Geo.distance(a, b) <= SAME_PLACE_M
        private fun sameHistoryEntry(a: HistoryEntry, b: HistoryEntry): Boolean = when {
            a.route == null && b.route == null -> samePlace(a.at, b.at)
            a.route != null && b.route != null -> a.route.path == b.route.path
            else -> false
        }
        private fun clean(name: String) = name.trim().replace(Regex("\\s+"), " ").take(80).ifEmpty { "Unnamed" }
        private fun <T> List<T>.replace(item: T, match: (T) -> Boolean) = map { if (match(it)) item else it }
        private fun <T> List<T>.insert(index: Int, item: T) = toMutableList().apply { add(index.coerceIn(0, size), item) }
    }
}
