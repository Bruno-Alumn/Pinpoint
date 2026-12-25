package io.github.brunoalumn.pinpoint.data

import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineTemplates
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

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
    private val libraryFile = JsonFile(File(dir, "library.json"), Library.serializer(), Library())
    private val prefsFile = JsonFile(File(dir, "prefs.json"), Prefs.serializer(), Prefs())

    val library: StateFlow<Library> = libraryFile.state
    val prefs: StateFlow<Prefs> = prefsFile.state

    // Favorites

    /** Saves a place. Saving the same spot again renames the existing favorite and preserves tags unless new ones are given. */
    fun addFavorite(name: String, at: LatLng, tags: List<String> = emptyList()): Place = libraryFile.updateReturning { lib ->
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

    fun updateFavorite(id: String, name: String, at: LatLng, tags: List<String>? = null) = libraryFile.update { lib ->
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

    fun setFavoriteTags(id: String, tags: List<String>) = libraryFile.update { lib ->
        val normalized = LibraryFilter.normalizeTags(tags)
        lib.copy(
            favorites = lib.favorites.map { if (it.id == id) it.copy(tags = normalized) else it },
        )
    }

    fun removeFavorite(id: String) = libraryFile.update { lib ->
        lib.copy(favorites = lib.favorites.filterNot { it.id == id })
    }

    fun restoreFavorite(place: Place, index: Int) = libraryFile.update { lib ->
        if (lib.favorites.any { it.id == place.id }) lib else lib.copy(favorites = lib.favorites.insert(index, place))
    }

    fun favoriteAt(at: LatLng): Place? = library.value.favorites.firstOrNull { samePlace(it.at, at) }

    // Routes

    /** Saves a route. The same id, or the same path under a new name, updates in place. */
    fun saveRoute(route: SavedRoute): SavedRoute = libraryFile.updateReturning { lib ->
        val twin = lib.routes.firstOrNull { it.id == route.id || it.path == route.path }
        val saved = route.copy(
            id = twin?.id ?: route.id.ifEmpty(newId),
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

    fun removeRoute(id: String) = libraryFile.update { lib -> lib.copy(routes = lib.routes.filterNot { it.id == id }) }

    fun restoreRoute(route: SavedRoute, index: Int) = libraryFile.update { lib ->
        if (lib.routes.any { it.id == route.id }) lib else lib.copy(routes = lib.routes.insert(index, route))
    }

    // Routines

    fun saveRoutine(routine: Routine): Routine {
        val saved = routine.copy(id = routine.id.ifEmpty(newId), name = clean(routine.name))
        libraryFile.update { lib ->
            val known = lib.routines.any { it.id == saved.id }
            lib.copy(routines = if (known) lib.routines.replace(saved) { it.id == saved.id } else lib.routines + saved)
        }
        return saved
    }

    fun duplicateRoutine(id: String): Routine? = libraryFile.updateReturning { lib ->
        val index = lib.routines.indexOfFirst { it.id == id }
        val source = lib.routines.getOrNull(index) ?: return@updateReturning lib to null
        val draft = RoutineTemplates.duplicate(source, lib.routines.map { it.name })
        val copy = draft.copy(id = newId(), name = clean(draft.name))
        lib.copy(routines = lib.routines.insert(index + 1, copy)) to copy
    }

    fun removeRoutine(id: String) = libraryFile.update { lib -> lib.copy(routines = lib.routines.filterNot { it.id == id }) }

    fun restoreRoutine(routine: Routine, index: Int) = libraryFile.update { lib ->
        if (lib.routines.any { it.id == routine.id }) lib else lib.copy(routines = lib.routines.insert(index, routine))
    }

    // History

    /** Records a use. Repeats move to the top instead of piling up. */
    fun recordPlace(name: String, at: LatLng) = record(HistoryEntry(newId(), clean(name), at, clock())) {
        it.route == null && samePlace(it.at, at)
    }

    fun recordRoute(route: SavedRoute) {
        val start = route.path.firstOrNull() ?: return
        record(HistoryEntry(newId(), clean(route.name), start.latLng, clock(), route)) {
            it.route?.path == route.path
        }
    }

    private fun record(entry: HistoryEntry, isRepeat: (HistoryEntry) -> Boolean) = libraryFile.update { lib ->
        lib.copy(history = (listOf(entry) + lib.history.filterNot(isRepeat)).take(MAX_HISTORY))
    }

    fun removeHistory(id: String) = libraryFile.update { lib -> lib.copy(history = lib.history.filterNot { it.id == id }) }

    fun clearHistory() = libraryFile.update { it.copy(history = emptyList()) }

    fun restoreHistory(entries: List<HistoryEntry>) = libraryFile.update { lib ->
        lib.copy(history = (lib.history + entries).distinctBy { it.id }.sortedByDescending { it.usedAt }.take(MAX_HISTORY))
    }

    // Backup

    /**
     * Applies a backup document across library and settings, returning the computed plan
     * alongside a snapshot of the previous state for one-tap undo.
     */
    fun applyBackup(
        backup: BackupDocument,
        selection: BackupSelection,
        mode: BackupMode,
    ): Pair<BackupPlan, BackupSnapshot> {
        val (plan, snapshot) = libraryFile.updateReturning { prevLibrary ->
            val prevSettings = prefs.value.settings
            val computed = PinpointBackup.plan(prevLibrary, prevSettings, backup, selection, mode, newId)
            computed.library to (computed to BackupSnapshot(prevLibrary, prevSettings))
        }
        if (plan.settings != snapshot.settings) {
            prefsFile.update { it.copy(settings = plan.settings) }
        }
        return plan to snapshot
    }

    fun restoreSnapshot(snapshot: BackupSnapshot) {
        libraryFile.update { snapshot.library }
        prefsFile.update { it.copy(settings = snapshot.settings) }
    }

    // Preferences

    fun updatePrefs(change: (Prefs) -> Prefs) = prefsFile.update(change)

    fun updateSettings(change: (Settings) -> Settings) = prefsFile.update { it.copy(settings = change(it.settings)) }

    private inner class JsonFile<T : Any>(private val file: File, private val serializer: KSerializer<T>, empty: T) {
        private val initial = load()
        private val flow = MutableStateFlow(initial ?: empty)
        val state = flow.asStateFlow()

        private val scheduled = AtomicBoolean(false)
        private val writeLock = Any()
        private var lastSaved: T? = initial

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
            if (changed && scheduled.compareAndSet(false, true)) {
                // Coalesces rapid bursts into a single serialized write + fsync.
                io.execute(::flush)
            }
            return result
        }

        private fun flush() {
            while (scheduled.getAndSet(false)) {
                save()
            }
        }

        private fun load(): T? {
            if (!file.exists()) return null
            return try {
                JSON.decodeFromString(serializer, file.readText())
            } catch (_: SerializationException) {
                quarantine()
                null
            } catch (_: IllegalArgumentException) {
                quarantine()
                null
            } catch (_: IOException) {
                quarantine()
                null
            }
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
                try {
                    file.parentFile?.mkdirs()
                    temp.outputStream().use {
                        it.write(JSON.encodeToString(serializer, snapshot).toByteArray())
                        it.fd.sync()
                    }
                    if (temp.renameTo(file)) {
                        lastSaved = snapshot
                    } else {
                        temp.delete()
                    }
                } catch (_: IOException) {
                    temp.delete()
                    // A full disk loses this save, not the running session; the next change retries.
                }
            }
        }
    }

    companion object {
        const val MAX_HISTORY = 50
        private const val SAME_PLACE_M = 5.0
        private val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        private fun samePlace(a: LatLng, b: LatLng) = Geo.distance(a, b) <= SAME_PLACE_M
        private fun clean(name: String) = name.trim().replace(Regex("\\s+"), " ").take(80).ifEmpty { "Unnamed" }
        private fun <T> List<T>.replace(item: T, match: (T) -> Boolean) = map { if (match(it)) item else it }
        private fun <T> List<T>.insert(index: Int, item: T) = toMutableList().apply { add(index.coerceIn(0, size), item) }
    }
}
