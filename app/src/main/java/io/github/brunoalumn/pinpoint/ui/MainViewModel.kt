package io.github.brunoalumn.pinpoint.ui

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.location.LocationCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import io.github.brunoalumn.pinpoint.BuildConfig
import io.github.brunoalumn.pinpoint.app
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineTemplate
import io.github.brunoalumn.pinpoint.auto.RoutineTemplates
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.auto.Travel
import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.GpxCodec
import io.github.brunoalumn.pinpoint.core.GpxException
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.ParsedLocation
import io.github.brunoalumn.pinpoint.core.ProfileMetric
import io.github.brunoalumn.pinpoint.core.RouteFix
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProfileBuilder
import io.github.brunoalumn.pinpoint.core.Timeline
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.toRoutePoint
import io.github.brunoalumn.pinpoint.data.BackupDocument
import io.github.brunoalumn.pinpoint.data.BackupException
import io.github.brunoalumn.pinpoint.data.BackupMode
import io.github.brunoalumn.pinpoint.data.BackupSelection
import io.github.brunoalumn.pinpoint.data.CacheStats
import io.github.brunoalumn.pinpoint.data.CameraPosition
import io.github.brunoalumn.pinpoint.data.FavoriteTagFilter
import io.github.brunoalumn.pinpoint.data.HistoryEntry
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.OfflineBounds
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.data.OfflineRegion
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.PinpointBackup
import io.github.brunoalumn.pinpoint.data.discardIfEmpty
import io.github.brunoalumn.pinpoint.data.fillDocument
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.TravelProfile
import io.github.brunoalumn.pinpoint.map.CacheBucket
import io.github.brunoalumn.pinpoint.map.MapState
import io.github.brunoalumn.pinpoint.map.OfflineDownloadProgress
import io.github.brunoalumn.pinpoint.map.OfflineMapCache
import io.github.brunoalumn.pinpoint.map.OfflineRegionPlan
import io.github.brunoalumn.pinpoint.map.OfflineRegionPlanner
import io.github.brunoalumn.pinpoint.net.AppUpdater
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.ReleaseUpdate
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import io.github.brunoalumn.pinpoint.net.NoWay
import io.github.brunoalumn.pinpoint.net.RoutePlanner
import io.github.brunoalumn.pinpoint.net.SearchResult
import io.github.brunoalumn.pinpoint.net.Suggestion
import java.io.File
import io.github.brunoalumn.pinpoint.net.SearchBusyException
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class Screen { MAP, SEARCH, LIBRARY, ROUTINE, SETTINGS }

/** Parts of the long settings page that other screens link to. */
enum class SettingsSection { STORAGE, ABOUT }

enum class Shelf(val label: String) { FAVORITES("Favorites"), ROUTES("Routes"), ROUTINES("Routines"), RECENT("Recent") }

/** The search screen is choosing a place for something, instead of showing it on the map. */
class Picking(val hint: String, val back: Screen, val onPick: (Endpoint) -> Unit)

enum class PanelTab { PIN, ROUTE }

internal enum class MapBackStep {
    CLOSE_ROUTE_OPTIONS,
    CLOSE_ROUTE_PROFILE,
    CLOSE_LINGER_OPTIONS,
    CLOSE_DIRECTIONS,
    DESELECT_STOP,
    LEAVE_ROUTE_TAB,
    CLEAR_PIN,
}

internal fun nextMapBackStep(
    routeOptionsOpen: Boolean,
    directionsOpen: Boolean,
    hasSelectedStop: Boolean,
    tab: PanelTab,
    hasPin: Boolean,
    routeProfileOpen: Boolean = false,
    lingerOptionsOpen: Boolean = false,
): MapBackStep? = when {
    routeOptionsOpen -> MapBackStep.CLOSE_ROUTE_OPTIONS
    routeProfileOpen -> MapBackStep.CLOSE_ROUTE_PROFILE
    lingerOptionsOpen -> MapBackStep.CLOSE_LINGER_OPTIONS
    directionsOpen -> MapBackStep.CLOSE_DIRECTIONS
    hasSelectedStop -> MapBackStep.DESELECT_STOP
    tab == PanelTab.ROUTE -> MapBackStep.LEAVE_ROUTE_TAB
    hasPin -> MapBackStep.CLEAR_PIN
    else -> null
}

internal fun resolveDirectionsEnds(
    tab: PanelTab,
    pin: Pin?,
    mapCenter: LatLng,
    favoriteAtCenter: String?,
    here: Endpoint?,
    currentEnds: Pair<Endpoint?, Endpoint?>,
    following: Boolean,
): Pair<Endpoint?, Endpoint?> {
    val resolved = DirectionsStops.resolveOnOpen(
        tab = tab,
        pin = pin,
        mapCenter = mapCenter,
        favoriteAtCenter = favoriteAtCenter,
        here = here,
        current = listOf(currentEnds.first, currentEnds.second),
        following = following,
    )
    return resolved.firstOrNull() to resolved.lastOrNull()
}

@Immutable
data class Pin(val at: LatLng, val name: String? = null, val favoriteId: String? = null) {
    /**
     * The pin once the favorite it shows was edited from [before] to [after]. One that only lies there under a
     * name of its own, as from a search, keeps that name while nothing but the tags changed.
     */
    fun following(before: Place, after: Place): Pin =
        if (favoriteId != after.id && before.name == after.name && before.at == after.at) this else Pin(after.at, after.name, after.id)

    /** The one of [favorites] it stands for, or else the one that lies [there]. */
    fun favoriteIn(favorites: List<Place>, there: Place?): Place? = favorites.firstOrNull { it.id == favoriteId } ?: there
}

/** A route being drawn. */
@Immutable
data class RouteDraft(
    val id: String = "",
    val name: String? = null,
    val stops: List<RoutePoint> = emptyList(),
    val track: List<RoutePoint> = emptyList(),
    val snap: Boolean = true,
    val loop: LoopMode = LoopMode.ONCE,
    val speedKmh: Double = Pace.WALK.kmh,
    /** The whole line to travel, kept in step with everything above. */
    val path: List<RoutePoint> = emptyList(),
    val snapped: Boolean = false,
    /** How to travel [track], if it came from directions. */
    val suggested: Trip? = null,
    val realistic: Boolean = true,
    val linger: Boolean = false,
) {
    /** The suggested trip, for as long as the line is still the one it was made for. */
    val trip: Trip? get() = suggested?.takeIf { it.fits(path) }
    val seconds: Double by lazy {
        trip?.takeIf { realistic }?.let { Timeline(path, it).seconds } ?: (meters / (speedKmh / 3.6))
    }
    val isEmpty: Boolean get() = stops.isEmpty() && track.isEmpty()
    val playable: Boolean get() = path.size > 1 && meters >= 1.0
    val meters: Double by lazy { Geo.length(path) }
    val profile: TravelProfile
        get() = when (Pace.nearest(speedKmh)) {
            Pace.WALK, Pace.JOG -> TravelProfile.FOOT
            Pace.CYCLE -> TravelProfile.BIKE
            Pace.DRIVE -> TravelProfile.CAR
        }

    fun toRoute(name: String) = 
        SavedRoute(id, name, stops, track, path, snap, profile, loop, speedKmh, trip = trip, realistic = realistic, linger = linger)
}

internal fun SavedRoute.toDraft() = RouteDraft(
    id, name.ifEmpty { null }, stops, track, snap, loop, speedKmh, path,
    suggested = trip, realistic = realistic, linger = linger,
    // It may have been saved before its way along roads was found.
).let { it.copy(snapped = snap && legs(it).size > 1 && (trip != null || path.size != straightPath(it).size)) }

/** The points of a route to connect, in order, including the way back when looping. */
private fun legs(d: RouteDraft): List<RoutePoint> {
    val open = listOfNotNull(d.track.lastOrNull()) + d.stops
    val start = d.track.firstOrNull() ?: d.stops.firstOrNull() ?: return open
    val closes = d.loop == LoopMode.LOOP && d.track.size + d.stops.size > 1 &&
        Geo.distance(open.last().latLng, start.latLng) > 1
    return if (closes) open + start else open
}

private fun straightPath(d: RouteDraft): List<RoutePoint> =
    // The first leg starts on the track's last point, which is already in the line.
    d.track + RoutePlanner.straight(legs(d)).drop(if (d.track.isEmpty()) 0 else 1)

/** A server that answers but is overloaded is not a matter of the connection. */
internal fun failedDirections(e: IOException): DirectionsState =
    if (e is HttpStatusException && (e.code == 429 || e.code >= 500)) DirectionsState.Busy else DirectionsState.Offline

/** Whether this journey set off before [now]. Times are shown in minutes, so the minute it leaves in still counts. */
internal fun Suggestion.hasLeft(now: Long): Boolean = startsAt != null && startsAt + 60_000 <= now

/** Whether it is worth asking again when directions are opened once more between the same places. */
internal fun DirectionsState.isOutdated(now: Long): Boolean = when (this) {
    DirectionsState.Offline, DirectionsState.Busy -> true
    is DirectionsState.Found -> options.any { it.hasLeft(now) }
    DirectionsState.Idle, DirectionsState.Loading -> false
}

/** Whether the way has to be looked up when directions by [mode] are opened once more between the same places. */
internal fun DirectionsState.asksOnOpen(mode: DirectionsMode, now: Long): Boolean = when (this) {
    // After Android ended the app in the background the places are back, but the way between them is not.
    DirectionsState.Idle -> true
    // Where nothing runs at this hour, something may later. Roads stay as they are.
    is DirectionsState.Found -> isOutdated(now) || options.isEmpty() && mode == DirectionsMode.TRANSIT
    else -> isOutdated(now)
}

/** The line below the length of a drawn route. */
internal fun routeDetail(draft: RouteDraft, planning: Boolean, noWay: NoWay?): String = when {
    planning -> "Finding the way…"
    draft.stops.size + draft.track.size < 2 -> "1 stop placed"
    draft.snap && draft.stops.isNotEmpty() && !draft.snapped -> when (noWay) {
        NoWay.OUT_OF_REACH -> "Straight lines, roads are out of reach"
        NoWay.TOO_MANY_STOPS -> "Straight lines, too many stops to follow roads"
        NoWay.NO_ROAD, null -> "Straight lines, no road route found"
    }
    draft.track.isNotEmpty() -> draft.name ?: "Imported track"
    draft.snapped -> "${draft.stops.size} stops along roads"
    else -> "${draft.stops.size} stops in straight lines"
}

/** Whether the way along roads was still being looked up. A path of its own is left alone, as offline it could not be found again. */
internal fun lacksWay(d: RouteDraft): Boolean =
    d.snap && !d.snapped && legs(d).size > 1 && d.path.size == straightPath(d).size

/** Whether both lines run through the same points, whatever those are called. A long track is not copied, as this is asked while dragging a slider. */
internal fun samePlaces(a: List<RoutePoint>, b: List<RoutePoint>): Boolean =
    a === b || a.size == b.size && a.indices.all { a[it].lat == b[it].lat && a[it].lng == b[it].lng }

/** Whether the way looked up for [asked] is still the one [now] needs. Going there and back takes the same way as going once. */
internal fun stillAnswers(asked: RouteDraft, now: RouteDraft): Boolean =
    now.stops == asked.stops && now.track == asked.track && now.snap == asked.snap && (!now.snap || now.profile == asked.profile) &&
        (now.loop == LoopMode.LOOP) == (asked.loop == LoopMode.LOOP)

/** Whether [now] still needs a way looked up, after it was changed from how it was [planned] while being played. */
internal fun needsNewWay(planned: RouteDraft, now: RouteDraft): Boolean =
    (now.loop == LoopMode.LOOP) != (planned.loop == LoopMode.LOOP) || now.snap && now.profile != planned.profile || lacksWay(now)

/** Whether both would be planned alike: between the same stops, along the same kind of roads. */
private fun sameWay(a: RouteDraft, b: RouteDraft): Boolean =
    a.track.isEmpty() && b.track.isEmpty() && samePlaces(a.stops, b.stops) &&
        a.snap == b.snap && (!a.snap || a.profile == b.profile) && (a.loop == LoopMode.LOOP) == (b.loop == LoopMode.LOOP)

/** Without its last point it is a new drawing, which must not be saved over the route it came from. */
internal fun RouteDraft.orBlank(): RouteDraft = if (isEmpty) copy(id = "", name = null, suggested = null) else this

/** Whether [route] is this drawing under way, rather than one that a routine set off on. */
internal fun RouteDraft.isPlayedAs(route: SavedRoute): Boolean =
    samePlaces(stops, route.stops) && samePlaces(track, route.track)

/** Whether a deferred road lookup is needed after restoring [loaded] while [current] may have changed playback options from [placeholder]. */
internal fun mergeRestoredDraft(loaded: RouteDraft, placeholder: RouteDraft, current: RouteDraft): RouteDraft? {
    if (current === placeholder) return loaded
    if (current.stops !== placeholder.stops || current.track !== placeholder.track || current.id != placeholder.id) return null
    val merged = loaded.copy(
        snap = if (current.snap != placeholder.snap) current.snap else loaded.snap,
        loop = if (current.loop != placeholder.loop) current.loop else loaded.loop,
        speedKmh = if (current.speedKmh != placeholder.speedKmh) current.speedKmh else loaded.speedKmh,
        realistic = if (current.realistic != placeholder.realistic) current.realistic else loaded.realistic,
        linger = if (current.linger != placeholder.linger) current.linger else loaded.linger,
    )
    return if (merged.snap != loaded.snap || needsNewWay(loaded, merged)) {
        merged.copy(path = straightPath(merged), snapped = false)
    } else {
        merged
    }
}

internal const val UNNAMED = "Dropped pin"

/** Whether a delayed reverse-geocoding lookup may still stamp [id] at [at] without clobbering a rename or move. */
internal fun shouldApplyFavoriteName(
    favorites: List<Place>,
    id: String,
    at: LatLng,
    unnamed: String = UNNAMED,
): Boolean = favorites.any { it.id == id && it.name == unnamed && it.at == at }

/** Picks the best enabled location provider allowed by the granted location precision. */
internal fun selectCurrentLocationProvider(
    providers: List<String>,
    hasFine: Boolean,
    sdkInt: Int,
): String? = when {
    sdkInt >= 31 && "fused" in providers -> "fused"
    hasFine && LocationManager.GPS_PROVIDER in providers -> LocationManager.GPS_PROVIDER
    LocationManager.NETWORK_PROVIDER in providers -> LocationManager.NETWORK_PROVIDER
    hasFine -> providers.firstOrNull { it != LocationManager.PASSIVE_PROVIDER }
    else -> null
}

/** Whether it is too large for saved instance state, and has to go to a file. */
internal fun needsFile(d: RouteDraft): Boolean = d.track.isNotEmpty() || d.stops.size > UiStateBundle.MAX_SAVED_DRAFT_STOPS

@Immutable
sealed interface SearchState {
    data object Idle : SearchState
    data object Loading : SearchState
    data object Offline : SearchState
    data object Busy : SearchState
    @Immutable
    data class Found(val results: List<SearchResult>) : SearchState
}

/** One end of the directions being asked for. */
@Immutable
data class Endpoint(val name: String?, val at: LatLng)

@Immutable
sealed interface DirectionsState {
    data object Idle : DirectionsState
    data object Loading : DirectionsState
    data object Offline : DirectionsState
    data object Busy : DirectionsState
    @Immutable
    data class Found(val options: List<Suggestion>) : DirectionsState
}

/** [onGone] runs once the message is gone without its action being used. */
class Notice(val text: String, val action: String? = null, val onGone: () -> Unit = {}, val onAction: () -> Unit = {})

class MainViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val graph = application.app
    val store = graph.store
    val session = graph.session
    val access = graph.access
    val tiles = graph.tiles
    private val controller = graph.controller

    /** The draft last written to [PinpointApp.draftTrack], with the token that finds it again. */
    private class StoredTrack(val draft: RouteDraft, val token: String, val pendingReplan: Boolean = false)

    private var storedTrack: StoredTrack? = null

    /** Guards against overwriting [savedState] while restoring state in [init]. */
    private var restoring = true

    /** Set when mocking was already running, started by a routine or the tile, before this screen opened. */
    private val underway = session.state.value.let { if (it.injecting) it.position else null }

    val map = MapState(
        store.prefs.value.camera.let { last ->
            if (underway != null) CameraPosition(underway, (last?.zoom ?: 0.0).coerceAtLeast(15.0))
            else last ?: CameraPosition(LatLng(40.4168, -3.7038), 6.0)
        },
    )

    val real = graph.realLocation

    /** A first start has no last view to return to, so it opens on the real location once that is known. */
    private var homing = store.prefs.value.camera == null && underway == null

    private var _screen by mutableStateOf(Screen.MAP)
    var screen: Screen
        get() = _screen
        set(value) {
            // A message on the sheet can lead to another screen, which may already be open beside the map.
            if (value != Screen.MAP) layersSheetOpen = false
            if (_screen == value) return
            _screen = value
            persistSavedState()
        }
    var tab by mutableStateOf(PanelTab.PIN)
        private set
    var pin by mutableStateOf<Pin?>(null)
        private set
    var draft by mutableStateOf(RouteDraft())
        private set
    var planning by mutableStateOf(false)
        private set

    /** The stops that no way along roads was found for, and why. */
    private var wayless by mutableStateOf<Pair<List<RoutePoint>, NoWay>?>(null)

    /** Why the draft runs in straight lines instead of along roads, until its stops change or it is looked up again. */
    val noWay: NoWay? get() = wayless?.takeIf { it.first === draft.stops && it.first.isNotEmpty() && draft.snap && !draft.snapped }?.second
    var selectedStop by mutableStateOf<Int?>(null)
        private set

    var routeOptionsOpen by mutableStateOf(false)
    var routeProfileOpen by mutableStateOf(false)
    var lingerOptionsOpen by mutableStateOf(false)
    /** Transient wander radius shown on the map while dragging the live Linger slider before commit. */
    var lingerRadiusPreviewM by mutableStateOf<Double?>(null)
        private set
    var profileMetric by mutableStateOf(ProfileMetric.ELEVATION)
    var loadingElevation by mutableStateOf(false)
        private set
    var elevationFailed by mutableStateOf(false)
        private set
    /** Enriched elevation copy keyed by active playback route path identity, without mutating MockSession. */
    var activeRouteElevation by mutableStateOf<Pair<List<RoutePoint>, List<RoutePoint>>?>(null)
        private set

    /** Favorite currently open in the edit/tag dialog from the map or library. */
    private var _editingFavoriteId by mutableStateOf<String?>(null)
    var editingFavoriteId: String?
        get() = _editingFavoriteId
        set(value) {
            if (_editingFavoriteId == value) return
            _editingFavoriteId = value
            persistSavedState()
        }

    /** Target point shown on the map while dragging the route scrubber. */
    var scrubPreview by mutableStateOf<LatLng?>(null)
        private set

    /** The camera keeps the moving dot centered until the user pans away. */
    var following by mutableStateOf(underway != null)
        private set
    var opening by mutableStateOf(false)
        private set
    var locating by mutableStateOf(false)
        private set
    var askOverlay by mutableStateOf(false)
    private var joystickWaiting = false

    var query by mutableStateOf("")
        private set
    var search by mutableStateOf<SearchState>(SearchState.Idle)
        private set
    var typedLocation by mutableStateOf<ParsedLocation?>(null)
        private set

    var directionsOpen by mutableStateOf(false)
        private set
    /** Ordered directions waypoints: origin, optional intermediate stops, destination. */
    var waypoints by mutableStateOf(DirectionsStops.default())
        private set
    var directionsMode by mutableStateOf(DirectionsMode.WALK)
        private set
    var directions by mutableStateOf<DirectionsState>(DirectionsState.Idle)
        private set
    var chosen by mutableIntStateOf(0)
        private set
    var picking by mutableStateOf<Picking?>(null)
        private set

    private var _shelf by mutableStateOf(Shelf.FAVORITES)
    var shelf: Shelf
        get() = _shelf
        set(value) {
            if (_shelf == value) return
            _shelf = value
            persistSavedState()
        }
    val runner = graph.runner

    /** The route waiting for a file to be picked. */
    var exporting: SavedRoute? = null

    /** Whether [routine] has changes that were not saved. */
    private var routineEdited = false

    /** Goes up with every routine opened in the editor, which then starts from the top. */
    var editorVisit by mutableIntStateOf(0)
        private set

    /** Opens [value] in the editor as it is. */
    private fun loadRoutine(value: Routine, edited: Boolean = false) {
        _routine = value
        routineEdited = edited
        persistSavedState()
    }

    /** The routine being put together. Setting it is an edit. */
    private var _routine by mutableStateOf<Routine?>(null)
    var routine: Routine?
        get() = _routine
        set(value) {
            if (_routine == value) return
            _routine = value
            routineEdited = true
            persistSavedState()
        }


    /** Parsed backup waiting for confirmation in the Restore dialog. */
    var pendingBackup by mutableStateOf<BackupDocument?>(null)
        private set
    var backupBusy by mutableStateOf(false)
        private set

    /** Controls the Map Layers & Offline Download bottom sheet (also reachable from Settings). */
    private var _layersSheetOpen by mutableStateOf(false)
    var layersSheetOpen: Boolean
        get() = _layersSheetOpen
        set(value) {
            if (_layersSheetOpen == value) return
            _layersSheetOpen = value
            persistSavedState()
        }
    /** Optional tag filter restricting which saved favorite pins appear on the map (null = all). */
    private var _mapFavoriteTag by mutableStateOf<String?>(null)
    var mapFavoriteTag: String?
        get() = _mapFavoriteTag
        set(value) {
            if (_mapFavoriteTag == value) return
            _mapFavoriteTag = value
            persistSavedState()
        }
    private var _offlineDetail by mutableStateOf(OfflineDetail.STREETS)
    var offlineDetail: OfflineDetail
        get() = _offlineDetail
        set(value) {
            if (_offlineDetail == value) return
            _offlineDetail = value
            persistSavedState()
        }
    var offlineDownload by mutableStateOf<OfflineDownloadProgress?>(null)
        private set
    var cacheStats by mutableStateOf(CacheStats.EMPTY)
        private set

    val notices = Channel<Notice>(Channel.BUFFERED)

    private var planJob: Job? = null
    private var planGen = 0
    private var plannedAs: RouteDraft? = null
    private var replanJob: Job? = null
    private var elevationJob: Job? = null
    private var elevationGen = 0
    private var elevationTargetPath: List<RoutePoint>? = null
    private var searchJob: Job? = null
    private var searchGen = 0
    private var nameJob: Job? = null
    private var waypointNameJob: Job? = null
    private var openJob: Job? = null
    private var openGen = 0
    private var directionsJob: Job? = null
    private var directionsGen = 0
    private var importGpxJob: Job? = null
    private var importGpxGen = 0
    private var offlineJob: Job? = null
    private var offlineGen = 0
    private var offlineCancelSilent = false
    private var activeOfflineLayer: MapLayer? = null
    @Volatile
    private var activeOfflinePaths: Set<String> = emptySet()
    private var removingRegion by mutableStateOf<String?>(null)

    /** The saved area that is being downloaded again. */
    var updatingRegion by mutableStateOf<String?>(null)
        private set
    private var cacheStatsGen = 0
    private var locateJob: Job? = null
    private var locateCancel: CancellationSignal? = null
    private val answered = object : LinkedHashMap<Pair<List<LatLng>, DirectionsMode>, List<Suggestion>>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Pair<List<LatLng>, DirectionsMode>, List<Suggestion>>) = size > 12
    }

    val settings: Settings get() = store.prefs.value.settings
    fun updateSettings(change: (Settings) -> Settings) {
        val before = store.prefs.value.settings.linger
        store.updateSettings(change)
        val after = store.prefs.value.settings.linger
        if (after != before) session.updateLinger(after)
    }

    /** Previews a wander radius on the map during slider drag without persisting or mutating the session. */
    fun previewLingerRadius(radiusM: Double?) {
        lingerRadiusPreviewM = radiusM?.let(LingerConfig::clampRadius)
    }

    /** Updates linger config live (persisted in Settings) and optionally reframes the map around an area zone. */
    fun updateLinger(next: LingerConfig, reframe: Boolean = false) {
        lingerRadiusPreviewM = null
        val clean = next.sanitized()
        store.updateSettings { it.copy(linger = clean) }
        session.updateLinger(clean)
        if (reframe && clean.mode == LingerMode.AREA) {
            val anchor = session.state.value.let { it.origin ?: it.lingerAt ?: it.position }
            if (anchor != null) {
                map.fit(LingerConfig.boundingBox(anchor, clean.radiusM))
            }
        }
    }

    fun pinHomeWidget() {
        if (!io.github.brunoalumn.pinpoint.widget.PinpointWidget.requestPin(graph)) {
            say("Add Pinpoint Quick Control from your launcher's widgets menu")
        }
    }

    private fun say(text: String, action: String? = null, onGone: () -> Unit = {}, onAction: () -> Unit = {}) {
        if (notices.trySend(Notice(text, action, onGone, onAction)).isFailure) onGone()
    }

    // Lifecycle

    init {
        val restored = UiStateBundle.restore(savedState)
        if (restored != null) {
            homing = false
            _screen = restored.screen
            tab = restored.tab
            _shelf = restored.shelf
            _mapFavoriteTag = reconcileMapFavoriteTag(store.library.value.favorites, restored.mapFavoriteTag)
            pin = restored.pin?.let { p ->
                val favorite = if (p.name == null) p.favoriteIn(store.library.value.favorites, store.favoriteAt(p.at)) else null
                if (favorite != null) Pin(p.at, favorite.name, favorite.id) else p
            }
            query = restored.query
            typedLocation = parseTypedQuery(restored.query.trim())
            directionsOpen = restored.directionsOpen
            directionsMode = restored.directionsMode
            waypoints = restored.waypoints
            routineEdited = restored.routineEdited
            _routine = restored.routine?.let { left ->
                store.library.value.routines.firstOrNull { it.id == left.id && !routineEdited }
                    ?: UiStateBundle.rehydrateRoutine(left, store.library.value.routes)
            }
            if (_screen == Screen.ROUTINE && _routine == null) _screen = Screen.MAP
            _editingFavoriteId = restored.editingFavoriteId?.takeIf { id ->
                store.library.value.favorites.any { it.id == id }
            }
            _layersSheetOpen = restored.layersSheetOpen
            _offlineDetail = restored.offlineDetail
            draft = UiStateBundle.buildRestoredDraft(restored, store.library.value.routes)
        }
        restoring = false
        if (restored?.draftTrackToken == null) graph.updateDraftTrack { clear() }
        if (restored != null) {
            val trackToken = restored.draftTrackToken
            if (trackToken != null) {
                restoreDraftTrack(trackToken)
            } else if (draft.track.isEmpty() && lacksWay(draft)) {
                replanOnceIdle(draft)
            }
            if (directionsOpen) {
                backfillWaypointNames()
                if (DirectionsStops.readyCoords(waypoints) != null) findDirections()
            }
            if (pin?.name == null) pin?.let { namePin(it.at) }
            if (screen == Screen.SEARCH && query.isNotBlank()) onQuery(query)
        }
        viewModelScope.launch {
            val first = real.fix.filterNotNull().first()
            if (homing && pin == null && !session.state.value.active) map.flyTo(first.at, 15.0)
            homing = false
        }
    }

    /** Keeps a recorded track, or a route of many stops, across process death. Saved instance state is too small for either. */
    private fun storeDraftTrack() {
        val current = draft
        val last = storedTrack
        val pendingReplan = replanJob?.isActive == true && plannedAs?.let { sameRoute(it, current) && needsNewWay(it, current) } == true
        if (last != null && last.draft === current && last.pendingReplan == pendingReplan) return
        if (!needsFile(current)) {
            if (last != null) graph.updateDraftTrack { clear() }
            storedTrack = null
            return
        }
        // Added stops may settle between pausing and stopping, after the token has already been saved.
        val token = last?.takeIf { it.draft.track === current.track }?.token ?: UUID.randomUUID().toString()
        val toStore = if (pendingReplan) current.copy(path = straightPath(current), snapped = false) else current
        storedTrack = StoredTrack(current, token, pendingReplan)
        graph.updateDraftTrack { save(token, toStore.toRoute(toStore.name.orEmpty()), toStore.snapped) }
    }

    private fun restoreDraftTrack(token: String) {
        val placeholder = draft
        // Keeps the token if the app stops again before the file is read.
        storedTrack = StoredTrack(placeholder, token)
        viewModelScope.launch {
            val saved = withContext(graph.draftDispatcher) { graph.draftTrack.load(token) }
            val loaded = saved?.let { it.route.toDraft().copy(snapped = it.snapped) }
            if (loaded == null) {
                if (draft !== placeholder) return@launch
                storedTrack = null
                if (draft.stops.size >= 2 && draft.track.isEmpty()) replanOnceIdle(draft)
                return@launch
            }
            // Anything opened or edited in the meantime wins; playback-option toggles merge onto the loaded draft.
            val touched = draft !== placeholder || storedTrack?.token != token
            val merged = mergeRestoredDraft(loaded, placeholder, draft) ?: return@launch
            draft = merged
            storedTrack = if (touched) StoredTrack(loaded.copy(), token) else StoredTrack(draft, token)
            // The way along roads was still being looked up when the app went away.
            if (lacksWay(draft)) replanOnceIdle(draft)
            if (touched) {
                storeDraftTrack()
                persistSavedState()
            }
        }
    }

    private fun snapshotUiState(): SavedUiState = SavedUiState(
        // What a place was being picked for is not kept, so go back to where it was asked for.
        screen = if (_screen == Screen.SEARCH) picking?.back ?: _screen else _screen,
        tab = tab,
        shelf = _shelf,
        mapFavoriteTag = _mapFavoriteTag,
        query = query,
        pin = pin,
        draftId = draft.id,
        draftName = draft.name,
        draftStops = draft.stops,
        draftHasTrack = draft.track.isNotEmpty(),
        draftTrackToken = storedTrack?.takeIf { it.draft === draft }?.token,
        draftSnap = draft.snap,
        draftLoop = draft.loop,
        draftSpeedKmh = draft.speedKmh,
        draftRealistic = draft.realistic,
        draftLinger = draft.linger,
        directionsOpen = directionsOpen,
        directionsMode = directionsMode,
        waypoints = waypoints,
        routine = _routine,
        routineEdited = routineEdited,
        editingFavoriteId = _editingFavoriteId,
        layersSheetOpen = _layersSheetOpen,
        offlineDetail = _offlineDetail,
    )

    private fun persistSavedState() {
        if (!restoring) UiStateBundle.save(savedState, snapshotUiState())
    }

    /** Before Android 9 the state is saved between pausing and stopping, so stopping is too late for it. */
    fun onPause() {
        storeDraftTrack()
        persistSavedState()
    }

    fun onStop() {
        storeDraftTrack()
        persistSavedState()
        real.stop()
    }

    override fun onCleared() {
        locateCancel?.cancel()
        locateCancel = null
        super.onCleared()
    }

    fun onResume() {
        access.refresh()
        real.start()
        tiles.refill()
        if (joystickWaiting) {
            joystickWaiting = false
            if (access.canDrawOverlays()) toggleJoystick()
        }
        updates.onResume(settings.autoCheckUpdates)
    }

    fun saveCamera() {
        val camera = map.camera
        store.updatePrefs { it.copy(camera = camera) }
        persistSavedState()
    }

    fun onIntent(intent: Intent) {
        val sharedExtraText = if (intent.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val file = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.takeIf { it.scheme == "content" }
            Intent.ACTION_SEND -> (
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                )?.takeIf { it.scheme == "content" }
            else -> null
        }
        val preferTextOverStream = intent.action == Intent.ACTION_SEND &&
            shouldPreferSharedText(intent.type, hasStream = file != null, text = sharedExtraText)
        if (file != null && !preferTextOverStream) {
            clearExternalOverlays()
            if (isSelfFileProviderUri(file.authority, graph.packageName)) {
                say("This file cannot be opened")
                return
            }
            val mime = intent.type
            when (classifySharedUri(file.toString(), mime, null)) {
                SharedUriKind.ROUTE_FILE -> importGpx(file)
                SharedUriKind.BACKUP_JSON -> loadBackup(file)
                SharedUriKind.INSPECT_JSON -> viewModelScope.launch {
                    val kind = withContext(Dispatchers.IO) {
                        val displayName = queryDisplayName(file)
                        when (val byName = classifySharedUri(file.toString(), mime, displayName)) {
                            SharedUriKind.INSPECT_JSON -> peekSharedUriKind(file)
                            else -> byName
                        }
                    }
                    if (kind == SharedUriKind.BACKUP_JSON) loadBackup(file) else importGpx(file)
                }
            }
            return
        }
        val text = when (intent.action) {
            Intent.ACTION_SEND -> sharedExtraText
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
            Intent.ACTION_VIEW -> intent.dataString?.takeIf { it.isNotBlank() }
            else -> null
        } ?: return
        clearExternalOverlays()
        openText(text)
    }

    private fun clearExternalOverlays() {
        picking = null
        layersSheetOpen = false
        editingFavoriteId = null
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        graph.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (_: Exception) {
        null
    }

    private fun peekSharedUriKind(uri: Uri): SharedUriKind = try {
        graph.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(JSON_PEEK_BYTES)
            var total = 0
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n <= 0) break
                total += n
            }
            if (total <= 0) SharedUriKind.ROUTE_FILE
            else classifyJsonPrefix(decodePrefixBytes(buf, total))
        } ?: SharedUriKind.ROUTE_FILE
    } catch (_: Exception) {
        SharedUriKind.ROUTE_FILE
    }

    /** Opens anything that points at a place: coordinates, a geo URI or a map link. */
    fun openText(text: String) {
        val safeText = text.take(MAX_SHARED_TEXT_CHARS)
        val requestedZoom = extractGeoZoom(safeText)
        screen = Screen.MAP
        val gen = ++openGen
        openJob?.cancel()
        openJob = null
        opening = false
        CoordinateParser.find(safeText)?.let { return show(it.label, it.latLng, zoom = requestedZoom) }
        opening = true
        openJob = viewModelScope.launch {
            try {
                val found = graph.shares.resolve(safeText)
                if (openGen != gen) return@launch
                if (found != null) show(found.label, found.latLng, zoom = requestedZoom) else {
                    // Otherwise the next place would be dropped on the map instead of where it was meant to go.
                    if (picking != null) screen = Screen.SEARCH
                    say("No location found in that text")
                }
            } catch (_: SearchBusyException) {
                if (openGen == gen) {
                    if (picking != null) screen = Screen.SEARCH
                    say("Search is busy. Try again in a minute.", "Retry") { openText(safeText) }
                }
            } catch (_: IOException) {
                if (openGen == gen) {
                    if (picking != null) screen = Screen.SEARCH
                    say("Opening this link needs a connection", "Retry") { openText(safeText) }
                }
            } finally {
                if (openGen == gen) {
                    opening = false
                    openJob = null
                }
            }
        }
    }

    /** Stops the active mock session and cancels any running or pending routine cleanly. */
    fun stop() {
        lingerRadiusPreviewM = null
        controller.stop()
    }

    // Pins

    val target: LatLng get() = pin?.at ?: map.center

    fun choose(tab: PanelTab) {
        this.tab = tab
        selectedStop = null
        directionsOpen = false
        routeOptionsOpen = false
        routeProfileOpen = false
        lingerOptionsOpen = false
        lingerRadiusPreviewM = null
        cancelScrub()
        persistSavedState()
    }

    fun show(name: String?, at: LatLng, zoom: Double? = null) {
        screen = Screen.MAP
        picking?.let {
            picking = null
            screen = it.back
            return it.onPick(Endpoint(name, at))
        }
        directionsOpen = false
        choose(PanelTab.PIN)
        following = false
        dropPin(at, name)
        val targetZoom = zoom?.takeIf { it.isFinite() }?.coerceIn(3.0, 19.0) ?: map.zoom.coerceAtLeast(15.0)
        map.flyTo(at, targetZoom)
    }

    fun dropPinAt(at: LatLng) = dropPin(at, null)

    /** Selects a saved favorite tapped directly on the map without moving the camera unexpectedly. */
    fun selectFavoriteOnMap(place: Place) {
        following = false
        dropPin(place.at, place.name, place.id)
    }

    /** Smoothly zooms into a tapped favorite cluster so individual places separate cleanly. */
    fun expandFavoriteCluster(places: List<Place>) {
        if (places.isEmpty()) return
        following = false
        if (map.zoom >= 16.5) {
            val first = places[0].at
            val refX = io.github.brunoalumn.pinpoint.core.Mercator.x(first.lng)
            var sumDx = 0.0
            var sumY = 0.0
            for (p in places) {
                sumDx += io.github.brunoalumn.pinpoint.map.MapState.wrap(
                    io.github.brunoalumn.pinpoint.core.Mercator.x(p.at.lng) - refX,
                )
                sumY += io.github.brunoalumn.pinpoint.core.Mercator.y(p.at.lat)
            }
            val center = io.github.brunoalumn.pinpoint.core.Mercator.toLatLng(
                refX + sumDx / places.size,
                (sumY / places.size).coerceIn(0.0, 1.0),
            )
            map.flyTo(center, (map.zoom + 1.8).coerceAtMost(18.5))
        } else {
            map.fit(places.map { it.at })
        }
    }

    private fun dropPin(at: LatLng, name: String?, favoriteId: String? = null) {
        val matchedFav = if (favoriteId != null) {
            store.library.value.favorites.firstOrNull { it.id == favoriteId }
        } else {
            store.favoriteAt(at)
        }
        val resolvedName = name ?: matchedFav?.name
        val resolvedId = favoriteId ?: matchedFav?.id?.takeIf { resolvedName == matchedFav.name }
        pin = Pin(at, resolvedName, resolvedId)
        persistSavedState()
        nameJob?.cancel()
        if (pin?.name == null) namePin(at)
    }

    private fun namePin(at: LatLng) {
        nameJob?.cancel()
        nameJob = viewModelScope.launch {
            delay(300)
            val found = graph.geocoder.nameOf(at) ?: return@launch
            if (pin?.at == at && pin?.name == null) {
                pin = Pin(at, found, pin?.favoriteId)
                persistSavedState()
            }
        }
    }

    fun clearPin() {
        nameJob?.cancel()
        pin = null
        persistSavedState()
    }

    /** With [linger], wanders around the building or custom area there instead of standing still. */
    fun teleport(name: String? = pin?.name, at: LatLng = target, linger: Boolean = false) {
        lingerRadiusPreviewM = null
        val lingerCfg = store.prefs.value.settings.linger
        if (!controller.teleport(name ?: UNNAMED, at, linger, lingerConfig = lingerCfg)) {
            say("Choose Pinpoint as the mock location app first")
            return
        }
        // Glides over and frames the wander zone (or zooms to building/street level).
        if (linger && lingerCfg.mode == LingerMode.AREA) {
            map.fit(LingerConfig.boundingBox(at, lingerCfg.radiusM))
        } else {
            map.flyTo(at, map.zoom.coerceAtLeast(if (linger) 18.0 else 15.0))
        }
        following = true
        clearPin()
        if (name == null) nameSession(at)
    }

    /** Swaps the placeholder name for a real one once the lookup returns. */
    private fun nameSession(at: LatLng) {
        viewModelScope.launch {
            val found = graph.geocoder.nameOf(at) ?: return@launch
            session.rename(at, found)
            if (store.library.value.history.any { it.route == null && it.at == at }) store.recordPlace(found, at)
            store.updatePrefs { p -> if (p.lastPlace?.at == at) p.copy(lastPlace = p.lastPlace.copy(name = found)) else p }
        }
    }

    /** From a list: teleport and go look at it. */
    fun teleportTo(name: String?, at: LatLng) {
        screen = Screen.MAP
        directionsOpen = false
        choose(PanelTab.PIN)
        clearPin()
        teleport(name, at)
    }

    fun toggleFavorite() {
        val at = target
        val currentPin = pin
        val existing = currentPin?.favoriteId?.let { id ->
            store.library.value.favorites.firstOrNull { it.id == id }
        } ?: store.favoriteAt(at)
        if (existing != null) {
            removeFavorite(existing.id)
            if (currentPin?.favoriteId == existing.id) {
                pin = currentPin.copy(favoriteId = null)
                persistSavedState()
            }
        } else {
            val name = currentPin?.name
            val saved = store.addFavorite(name ?: UNNAMED, at)
            if (currentPin != null) {
                pin = currentPin.copy(favoriteId = saved.id)
                persistSavedState()
            }
            say("Saved to favorites", "Add tags") { editingFavoriteId = saved.id }
            if (name == null) viewModelScope.launch {
                val found = graph.geocoder.nameOf(at) ?: return@launch
                // It may have been renamed or moved in the meantime.
                if (shouldApplyFavoriteName(store.library.value.favorites, saved.id, at)) {
                    store.updateFavorite(saved.id, found, at)
                    val shown = pin
                    if (shown != null && shown.favoriteId == saved.id && shown.name == null && shown.at == at) {
                        pin = shown.copy(name = found)
                        persistSavedState()
                    }
                }
            }
        }
    }

    /** Changes a favorite, along with the pin that shows it. */
    fun editFavorite(id: String, name: String, at: LatLng, tags: List<String>) {
        val favorites = store.library.value.favorites
        val before = favorites.firstOrNull { it.id == id } ?: return
        val shown = pin?.let { it.favoriteIn(favorites, store.favoriteAt(it.at)) }
        store.updateFavorite(id, name, at, tags)
        val edited = store.library.value.favorites.firstOrNull { it.id == id } ?: return
        if (shown?.id != id) return
        val moved = pin?.following(before, edited)
        if (moved == pin) return
        // A name still being looked up is no longer wanted.
        nameJob?.cancel()
        pin = moved
        persistSavedState()
    }

    fun removeFavorite(id: String) {
        val removed = store.removeFavoriteForUndo(id) ?: return
        say("Removed ${removed.item.name}", "Undo") { store.restoreFavorite(removed.item, removed.index) }
    }

    // Following and finding

    fun onMapMoved() {
        map.dragged()
        homing = false
        following = false
    }

    /** Centers on the mock position, or returns false when the real one is wanted instead. */
    fun centerOnMock(): Boolean {
        val s = session.state.value
        val at = s.position
        if (!s.injecting || at == null) return false
        map.flyTo(at, map.zoom.coerceAtLeast(15.0))
        following = true
        return true
    }

    /** Brings the live mock session into focus, returning to the route player if a route is active. */
    fun focusMock() {
        directionsOpen = false
        if (session.state.value.route != null) {
            tab = PanelTab.ROUTE
            selectedStop = null
            routeOptionsOpen = false
        }
        persistSavedState()
        centerOnMock()
    }

    /** Leaves the active route player to inspect the map without stopping the route. */
    fun browseMap() {
        following = false
        choose(PanelTab.PIN)
    }

    /** Shows the last real location while a mock one is in use, or returns false when none is known. */
    fun centerOnReal(): Boolean {
        val at = real.fix.value?.at ?: return false
        following = false
        map.flyTo(at, map.zoom.coerceAtLeast(15.0))
        return true
    }

    /** Needs the location permission, which the caller has just checked. */
    @SuppressLint("MissingPermission")
    fun findMe() {
        if (!real.allowed) return
        val manager = graph.getSystemService(LocationManager::class.java) ?: return
        if (!LocationManagerCompat.isLocationEnabled(manager)) return say("Location is turned off on this phone")
        val providers = try {
            manager.getProviders(true)
        } catch (_: SecurityException) {
            return
        } catch (_: IllegalArgumentException) {
            return
        }
        real.start()
        val recent = real.fix.value
        if (recent != null) centerOnReal()
        val trips = map.trips
        val provider = selectCurrentLocationProvider(providers, hasFine = real.hasFine, sdkInt = Build.VERSION.SDK_INT) ?: return
        locateCancel?.cancel()
        locateJob?.cancel()
        locating = true
        val cancel = CancellationSignal()
        locateCancel = cancel
        val timeout = viewModelScope.launch {
            delay(12_000)
            cancel.cancel()
            if (locateCancel === cancel) {
                locateCancel = null
                locating = false
            }
            if (recent == null) say("No location fix yet. Try again outdoors.")
        }
        locateJob = timeout
        try {
            LocationManagerCompat.getCurrentLocation(manager, provider, cancel, ContextCompat.getMainExecutor(graph)) { fix ->
                timeout.cancel()
                if (locateCancel === cancel) {
                    locateCancel = null
                    locating = false
                }
                if (fix != null && !LocationCompat.isMock(fix)) showMe(fix, stay = map.trips != trips) else if (recent == null) say("No location fix yet. Try again outdoors.")
            }
        } catch (_: SecurityException) {
            timeout.cancel()
            if (locateCancel === cancel) {
                locateCancel = null
                locating = false
            }
        } catch (_: IllegalArgumentException) {
            timeout.cancel()
            if (locateCancel === cancel) {
                locateCancel = null
                locating = false
            }
        }
    }

    /**
     * Hands over the real location, at once or as soon as there is a fix. Needs the location
     * permission, which the caller has just checked.
     */
    fun withReal(then: (LatLng) -> Unit) {
        real.start()
        real.fix.value?.let { return then(it.at) }
        val manager = graph.getSystemService(LocationManager::class.java)
        if (!LocationManagerCompat.isLocationEnabled(manager)) return say("Location is turned off on this phone")
        val ownSpinner = !locating
        if (ownSpinner) locating = true
        viewModelScope.launch {
            try {
                val fix = withTimeoutOrNull(12_000) { real.fix.filterNotNull().first() }
                if (fix != null) then(fix.at) else say("No location fix yet. Try again outdoors.")
            } finally {
                if (ownSpinner) locating = false
            }
        }
    }

    /** With [stay], the map was moved elsewhere while waiting and is left there. */
    private fun showMe(l: Location, stay: Boolean) {
        real.take(l)
        if (!stay) map.flyTo(LatLng(l.latitude, l.longitude), map.zoom.coerceAtLeast(15.0))
    }

    // Joystick

    fun toggleJoystick() {
        when {
            session.state.value.joystick.visible -> session.showJoystick(false)
            !access.refresh() -> say("Choose Pinpoint as the mock location app first")
            !access.canDrawOverlays() -> askOverlay = true
            else -> {
                val fresh = !session.state.value.active
                val at = target
                val name = pin?.name
                if (controller.showJoystick(name ?: UNNAMED, at) && fresh) {
                    clearPin()
                    if (name == null) nameSession(at)
                }
                centerOnMock()
            }
        }
    }

    fun waitForOverlayPermission() {
        askOverlay = false
        joystickWaiting = true
    }

    // Routes

    private val routeActive: Boolean get() = session.state.value.route != null

    fun addStop(at: LatLng, name: String? = null) {
        if (routeActive) return
        if (draft.stops.lastOrNull()?.let { Geo.distance(it.latLng, at) < 1.0 } == true) return
        selectedStop = null
        editDraft { it.copy(stops = it.stops + at.toRoutePoint(name)) }
    }

    /** Adds where you are now as the next stop, and brings it into view. */
    fun addStopHere(at: LatLng) {
        // A fix can take a while, and the route may be gone by then.
        if (routeActive || directionsOpen || tab != PanelTab.ROUTE) return
        if (draft.stops.lastOrNull()?.let { Geo.distance(it.latLng, at) < 1 } == true) return say("You are already the last stop")
        following = false
        addStop(at)
        if (draft.playable) map.fit(draft.path.map { it.latLng }) else map.flyTo(at, map.zoom.coerceAtLeast(15.0))
    }

    fun selectStop(index: Int?) {
        selectedStop = if (index == selectedStop) null else index
    }

    fun removeStop(index: Int) {
        if (routeActive) return
        selectedStop = null
        editDraft { it.copy(stops = it.stops.filterIndexed { i, _ -> i != index }) }
    }

    fun moveStop(index: Int, to: LatLng, done: Boolean) {
        if (routeActive) return
        val stops = draft.stops.toMutableList()
        if (index !in stops.indices) return
        stops[index] = to.toRoutePoint()
        draft = draft.copy(stops = stops)
        // Straight lines follow the finger; the router is only asked once it lifts.
        if (done) {
            persistSavedState()
            replan()
        } else {
            draft = draft.copy(path = straightPath(draft), snapped = false)
        }
    }

    fun undoStop() {
        if (routeActive) return
        val before = draft
        selectedStop = null
        if (before.stops.isNotEmpty()) editDraft { it.copy(stops = it.stops.dropLast(1)) } else clearRoute()
    }

    fun reverseRoute() {
        if (routeActive) return
        selectedStop = null
        editDraft {
            if (it.track.isEmpty()) {
                it.copy(stops = it.stops.reversed())
            } else {
                // The track is no longer at the front, so the whole line becomes the track.
                it.copy(track = it.path.reversed(), stops = emptyList(), suggested = null)
            }
        }
    }

    fun clearRoute() {
        if (routeActive) return
        val before = draft
        if (before.isEmpty) return
        planGen++
        wayless = null
        elevationGen++
        planJob?.cancel()
        elevationJob?.cancel()
        loadingElevation = false
        elevationFailed = false
        planning = false
        selectedStop = null
        routeProfileOpen = false
        cancelScrub()
        draft = RouteDraft(snap = before.snap, loop = before.loop, speedKmh = before.speedKmh, linger = before.linger)
        persistSavedState()
        say("Route cleared", "Undo") { bringBack(before) }
    }

    /** Undoes clearing [cleared]. Whatever was drawn since can be brought back in turn. */
    private fun bringBack(cleared: RouteDraft) {
        if (routeActive) controller.leaveRoute()
        val newer = draft
        // A search for the newer one may still be running.
        planGen++
        wayless = null
        planJob?.cancel()
        planning = false
        elevationGen++
        elevationJob?.cancel()
        elevationTargetPath = null
        loadingElevation = false
        elevationFailed = false
        selectedStop = null
        cancelScrub()
        draft = cleared
        persistSavedState()
        if (lacksWay(cleared)) replan()
        else if (routeProfileOpen && profileMetric == ProfileMetric.ELEVATION) fetchElevationIfNeeded()
        if (!newer.isEmpty) say("Earlier route is back", "Undo") { bringBack(newer) }
    }

    /** What is set while a routine is on its way is about that way, not about something drawn earlier. */
    private fun playsDraft(): Boolean {
        val route = session.state.value.route?.route ?: return true
        return runner.status.value == null && (draft.isEmpty || draft.isPlayedAs(route))
    }

    fun setLingerOnArrival(on: Boolean) {
        if (routeActive) session.setLingerOnArrival(on)
        if (!playsDraft()) return
        draft = draft.copy(linger = on)
        persistSavedState()
    }

    /** For the suggestion about to be used. Whatever is under way meanwhile keeps its own setting. */
    fun setLingerAfterDirections(on: Boolean) {
        draft = draft.copy(linger = on)
        persistSavedState()
    }

    fun setRealistic(on: Boolean) {
        if (routeActive) session.setRealistic(on)
        if (!playsDraft()) return
        draft = draft.copy(realistic = on)
        persistSavedState()
    }

    fun setSnap(on: Boolean) = editDraft { it.copy(snap = on) }

    fun setLoop(loop: LoopMode) {
        val own = playsDraft()
        if (routeActive) session.setLoop(loop)
        if (!own) return
        val before = draft
        val needsPlan = (loop == LoopMode.LOOP) != (before.loop == LoopMode.LOOP)
        draft = draft.copy(loop = loop)
        persistSavedState()
        if (needsPlan) replanOnceIdle(before)
    }

    fun setSpeed(kmh: Double) {
        if (routeActive) session.setRouteSpeed(kmh)
        if (!playsDraft()) return
        val before = draft
        draft = before.copy(speedKmh = kmh)
        persistSavedState()
        if (draft.snap && draft.profile != before.profile) replanOnceIdle(before)
    }

    /** The way back to the start, or along other roads, is looked up once the route is no longer being played. */
    private fun replanOnceIdle(before: RouteDraft) {
        if (!routeActive) return replan()
        // Several changes in a row still start from the way that was planned.
        val planned = plannedAs?.takeIf { replanJob?.isActive == true && sameRoute(it, before) } ?: before
        plannedAs = planned
        replanJob?.cancel()
        replanJob = viewModelScope.launch {
            session.state.first { it.route == null }
            val now = draft
            if (needsNewWay(planned, now) && sameRoute(now, planned)) replan()
        }
    }

    private fun sameRoute(a: RouteDraft, b: RouteDraft) = a.stops === b.stops && a.track === b.track

    fun previewDraftPoint(at: LatLng?) {
        scrubPreview = at
    }

    fun toggleRouteProfile() {
        routeProfileOpen = !routeProfileOpen
        if (routeProfileOpen) {
            if (profileMetric == ProfileMetric.ELEVATION) fetchElevationIfNeeded()
        } else {
            cancelScrub()
        }
    }

    fun selectProfileMetric(metric: ProfileMetric) {
        profileMetric = metric
        if (metric == ProfileMetric.ELEVATION) fetchElevationIfNeeded()
    }

    fun retryElevation() = fetchElevationIfNeeded(force = true)

    fun fetchElevationIfNeeded(force: Boolean = false) {
        val activePath = session.state.value.route?.route?.path
        val targetPath = activePath ?: draft.path
        if (targetPath.size < 2) return
        if (RouteProfileBuilder.hasElevation(targetPath)) {
            loadingElevation = false
            elevationFailed = false
            return
        }
        if (activePath != null && activeRouteElevation?.first === activePath) {
            loadingElevation = false
            elevationFailed = false
            return
        }
        if (loadingElevation && !force && elevationTargetPath === targetPath) return
        val gen = ++elevationGen
        elevationJob?.cancel()
        elevationTargetPath = targetPath
        loadingElevation = true
        elevationFailed = false
        elevationJob = viewModelScope.launch {
            try {
                val enriched = graph.elevation.enrichPath(targetPath)
                if (elevationGen != gen) return@launch
                if (enriched == null) {
                    elevationFailed = true
                } else {
                    if (session.state.value.route?.route?.path === targetPath) {
                        activeRouteElevation = targetPath to enriched
                    }
                    if (!routeActive && draft.path === targetPath) {
                        draft = draft.copy(path = enriched)
                    }
                }
            } finally {
                if (elevationGen == gen) {
                    loadingElevation = false
                    elevationTargetPath = null
                }
            }
        }
    }

    fun previewScrub(fraction: Double): RouteFix? {
        val fix = session.previewRoute(fraction)
        scrubPreview = fix?.position
        return fix
    }

    fun commitScrub(fraction: Double) {
        scrubPreview = null
        session.seekRoute(fraction)
    }

    fun cancelScrub() {
        scrubPreview = null
    }

    private fun editDraft(change: (RouteDraft) -> RouteDraft) {
        draft = change(draft).orBlank()
        persistSavedState()
        replan()
    }

    /** Asks again for the way along roads after it was out of reach. */
    fun retryWay() {
        if (!routeActive && noWay == NoWay.OUT_OF_REACH) replan()
    }

    private fun replan() {
        val gen = ++planGen
        wayless = null
        elevationGen++
        planJob?.cancel()
        elevationJob?.cancel()
        loadingElevation = false
        elevationFailed = false
        planning = false
        val d = draft
        val legs = legs(d)
        val skip = if (d.track.isEmpty()) 0 else 1
        draft = d.copy(path = straightPath(d), snapped = false)
        if (!d.snap || legs.size < 2) {
            if (routeProfileOpen && profileMetric == ProfileMetric.ELEVATION) fetchElevationIfNeeded()
            return
        }
        planning = true
        planJob = viewModelScope.launch {
            try {
                delay(250)
                val planned = graph.planner.plan(legs, d.profile, snap = true)
                if (planGen != gen) return@launch
                val cur = draft
                if (stillAnswers(d, cur)) {
                    draft = cur.copy(path = cur.track + planned.points.drop(skip), snapped = planned.snapped)
                    wayless = planned.why?.let { draft.stops to it }
                    if (routeProfileOpen && profileMetric == ProfileMetric.ELEVATION) fetchElevationIfNeeded()
                }
            } finally {
                if (planGen == gen) planning = false
            }
        }
    }

    fun playDraft() {
        if (!play()) say(NO_ACCESS)
    }

    private fun play(): Boolean {
        val route = draft.toRoute(draft.name ?: suggestedName())
        if (!controller.playRoute(route)) return false
        clearPin()
        map.flyTo(route.path.first().latLng, map.zoom.coerceAtLeast(15.0))
        following = true
        return true
    }

    fun suggestedName(): String = "Route, ${Format.distance(draft.meters, settings.units)}"

    fun saveRoute(name: String) {
        val saved = store.saveRoute(draft.toRoute(name))
        draft = draft.copy(id = saved.id, name = saved.name)
        persistSavedState()
        say("Route saved")
    }

    /** The draft as it was last opened, which can be opened again. */
    private var opened: RouteDraft? = null

    /** Loads a saved route onto the map, ready to play or change. */
    fun openRoute(route: SavedRoute, play: Boolean = false, notice: String? = null) {
        // The one under way is shown as it is, not ended.
        val underWay = session.state.value.route
        if (!play && underWay != null && (!underWay.finished || runner.status.value != null) && route.id.isNotEmpty() && underWay.route.id == route.id) {
            screen = Screen.MAP
            return focusMock()
        }
        val ended = routeActive && !play
        val before = draft
        val lost = isUnsaved(before, store.library.value.routes, opened)
        val ending = if (runner.status.value != null) "Routine stopped" else "Route ended"
        // Looking at another route must not let the real location through.
        if (ended) controller.leaveRoute()
        planGen++
        wayless = null
        elevationGen++
        planJob?.cancel()
        elevationJob?.cancel()
        loadingElevation = false
        elevationFailed = false
        planning = false
        screen = Screen.MAP
        choose(PanelTab.ROUTE)
        following = false
        draft = route.toDraft()
        opened = draft
        persistSavedState()
        val playing = play && play()
        if (!play) {
            map.fit(route.path.map { it.latLng })
            if (lacksWay(draft)) replan()
        }
        val text = notice ?: if (play && !playing) NO_ACCESS else if (ended && !lost) ending else null
        if (lost) say(text ?: "Your earlier route was replaced", "Undo") { bringBack(before) } else if (text != null) say(text)
    }

    fun renameRoute(id: String, name: String) {
        store.renameRoute(id, name)
        // An open route is saved again under the name it has now.
        if (draft.id == id) store.library.value.routes.firstOrNull { it.id == id }?.let { draft = draft.copy(name = it.name) }
        persistSavedState()
    }

    fun removeRoute(id: String) {
        val removed = store.removeRouteForUndo(id) ?: return
        say("Removed ${removed.item.name}", "Undo") { store.restoreRoute(removed.item, removed.index) }
    }

    fun openHistory(entry: HistoryEntry) = entry.route?.let { openRoute(it.copy(id = "")) } ?: show(entry.name, entry.at)

    fun replay(entry: HistoryEntry) =
        entry.route?.let { openRoute(it.copy(id = ""), play = true) } ?: teleportTo(entry.name, entry.at)

    fun removeHistory(id: String) {
        val removed = store.removeHistoryForUndo(id) ?: return
        say("Removed ${removed.item.name}", "Undo") { store.restoreHistoryEntry(removed.item, removed.index) }
    }

    fun clearHistory() {
        val before = store.library.value.history
        if (before.isEmpty()) return
        store.clearHistory()
        say("History cleared", "Undo") { store.restoreHistory(before) }
    }

    // Directions

    fun openDirections() {
        val mock = session.state.value
        val here = mock.position?.takeIf { mock.injecting }?.let { Endpoint(mock.name, it) }
        val resolved = DirectionsStops.resolveOnOpen(
            tab = tab,
            pin = pin,
            mapCenter = map.center,
            favoriteAtCenter = store.favoriteAt(map.center)?.name,
            here = here,
            current = waypoints,
            following = following,
        )
        choose(PanelTab.ROUTE)
        following = false
        directionsOpen = true
        persistSavedState()
        if (resolved != waypoints) {
            placeWaypoints(resolved)
            val dest = resolved.lastOrNull()
            if (dest != null && dest.name == null) nameWaypoints(dest.at) else backfillWaypointNames()
        } else if (directions.asksOnOpen(directionsMode, System.currentTimeMillis())) {
            findDirections()
        } else {
            backfillWaypointNames()
        }
    }

    fun closeDirections() {
        waypointNameJob?.cancel()
        directionsOpen = false
        persistSavedState()
    }

    fun pickWaypoint(index: Int) {
        if (index !in waypoints.indices) return
        pick(DirectionsStops.slotHint(index, waypoints.size)) { setWaypoint(index, it) }
    }

    fun addDirectionsStop() {
        val updated = DirectionsStops.addStop(waypoints)
        if (updated != waypoints) placeWaypoints(updated)
    }

    fun removeDirectionsStop(index: Int) {
        val updated = DirectionsStops.removeAt(waypoints, index)
        if (updated != waypoints) placeWaypoints(updated)
    }

    fun moveDirectionsStop(fromIndex: Int, toIndex: Int) {
        val updated = DirectionsStops.move(waypoints, fromIndex, toIndex)
        if (updated != waypoints) placeWaypoints(updated)
    }

    fun reverseDirections() = placeWaypoints(DirectionsStops.reverse(waypoints))

    private fun pick(hint: String, onPick: (Endpoint) -> Unit) {
        picking = Picking(hint, screen, onPick)
        onQuery("")
        screen = Screen.SEARCH
    }

    fun closeScreen() {
        val back = picking?.back
        picking = null
        if (back == null && screen == Screen.ROUTINE) offerToContinue("Changes not saved")
        screen = back ?: if (screen == Screen.ROUTINE) Screen.LIBRARY else Screen.MAP
    }

    fun startFrom(at: LatLng) {
        if (directionsOpen) setWaypoint(0, Endpoint(null, at))
    }

    private val nextBackStep: MapBackStep?
        get() = nextMapBackStep(
            routeOptionsOpen = routeOptionsOpen,
            directionsOpen = directionsOpen,
            hasSelectedStop = selectedStop != null,
            tab = tab,
            hasPin = pin != null,
            routeProfileOpen = routeProfileOpen,
            lingerOptionsOpen = lingerOptionsOpen,
        )

    /** Whether the map screen has something for the back gesture to undo before it leaves the app. */
    val canStepBack: Boolean get() = nextBackStep != null

    /** One step back on the map: collapse options/profile, exit directions, deselect stop, return to Pin, then clear pin. */
    fun stepBack() {
        when (nextBackStep) {
            MapBackStep.CLOSE_ROUTE_OPTIONS -> routeOptionsOpen = false
            MapBackStep.CLOSE_ROUTE_PROFILE -> {
                routeProfileOpen = false
                cancelScrub()
            }
            MapBackStep.CLOSE_LINGER_OPTIONS -> {
                lingerOptionsOpen = false
                lingerRadiusPreviewM = null
            }
            MapBackStep.CLOSE_DIRECTIONS -> closeDirections()
            MapBackStep.DESELECT_STOP -> selectStop(null)
            MapBackStep.LEAVE_ROUTE_TAB -> choose(PanelTab.PIN)
            MapBackStep.CLEAR_PIN -> clearPin()
            null -> Unit
        }
    }

    /** A tap on the map fills the first empty waypoint slot, or moves the destination when all are filled. */
    fun tapEnd(at: LatLng, name: String? = null) {
        val end = Endpoint(name ?: store.favoriteAt(at)?.name, at)
        placeWaypoints(DirectionsStops.tapAt(waypoints, end))
        if (end.name == null) nameWaypoints(at)
    }

    private fun setWaypoint(index: Int, end: Endpoint) {
        directionsOpen = true
        placeWaypoints(DirectionsStops.setAt(waypoints, index, end))
        if (end.name == null) nameWaypoints(end.at)
    }

    private fun nameWaypoints(newest: LatLng? = null) {
        waypointNameJob?.cancel()
        waypointNameJob = viewModelScope.launch {
            delay(200)
            // The newest first, then those that were cut off by it.
            for (next in DirectionsStops.namingOrder(waypoints, newest)) {
                if (next !in DirectionsStops.unnamed(waypoints)) continue
                val found = graph.geocoder.nameOf(next) ?: continue
                val updated = DirectionsStops.nameMatching(waypoints, next, found)
                if (updated != waypoints) {
                    waypoints = updated
                    persistSavedState()
                }
            }
        }
    }

    private fun backfillWaypointNames() {
        // There was no connection when they were chosen, or the app was ended before their names were known.
        if (directionsOpen && waypointNameJob?.isActive != true && DirectionsStops.unnamed(waypoints).isNotEmpty()) {
            nameWaypoints()
        }
    }

    private fun placeWaypoints(new: List<Endpoint?>) {
        val normalized = DirectionsStops.normalize(new)
        val wasReady = DirectionsStops.readyCoords(waypoints) != null
        val nowReady = DirectionsStops.readyCoords(normalized) != null
        waypoints = normalized
        if (!wasReady && nowReady) {
            directionsMode = if (DirectionsStops.totalDirectMeters(normalized) < 2_000) DirectionsMode.WALK else DirectionsMode.DRIVE
        }
        val filled = normalized.filterNotNull()
        if (!nowReady && filled.size == 1) {
            map.flyTo(filled[0].at, map.zoom.coerceAtLeast(14.0))
        }
        persistSavedState()
        findDirections()
    }

    fun travelBy(mode: DirectionsMode) {
        directionsMode = mode
        persistSavedState()
        findDirections()
    }

    fun findDirections() {
        val gen = ++directionsGen
        directionsJob?.cancel()
        directionsJob = null
        chosen = 0
        val mode = directionsMode
        val coords = DirectionsStops.readyCoords(waypoints)
        if (coords == null) {
            directions = DirectionsState.Idle
            backfillWaypointNames()
            return
        }
        val cacheKey = coords to mode
        if (mode != DirectionsMode.TRANSIT) {
            answered[cacheKey]?.let { return showDirections(it) }
        }
        directions = DirectionsState.Loading
        directionsJob = viewModelScope.launch {
            try {
                // From the phone's time, by which departures are also shown as gone.
                val departAt = if (mode == DirectionsMode.TRANSIT) System.currentTimeMillis() else null
                val found = graph.directions.suggest(coords, mode, departAt)
                if (directionsGen != gen) return@launch
                // Departures go stale, so public transport is asked for afresh each time.
                if (mode != DirectionsMode.TRANSIT) answered[cacheKey] = found
                showDirections(found)
            } catch (e: IOException) {
                if (directionsGen == gen) directions = failedDirections(e)
            }
        }
    }

    private fun showDirections(found: List<Suggestion>) {
        directions = DirectionsState.Found(found)
        backfillWaypointNames()
    }

    val suggestion: Suggestion? get() = (directions as? DirectionsState.Found)?.options?.getOrNull(chosen)

    fun chooseSuggestion(index: Int) {
        chosen = index
    }

    /** Loads the chosen suggestion as the current route, and sets off if [play]. */
    fun useSuggestion(play: Boolean) {
        val s = suggestion ?: return
        val name = DirectionsStops.routeName(waypoints, UNNAMED)
        openRoute(s.toRoute(name, waypoints.lastOrNull()?.name, draft.linger), play)
    }

    // Routines

    fun editRoutine(existing: Routine?) {
        val left = routine
        val fresh = existing ?: Routine()
        // Something shared with Pinpoint can open the map in the middle of an edit.
        if (left != null && routineEdited && left.id == fresh.id && left != fresh) {
            val visit = editorVisit
            say("Your unsaved changes are back", "Discard") {
                // Not once another routine was opened, as two new ones have the same id.
                if (editorVisit == visit && routine?.id == fresh.id) {
                    loadRoutine(fresh)
                    editorVisit++
                }
            }
        } else {
            offerToContinue("Earlier changes not saved")
            loadRoutine(fresh)
            editorVisit++
        }
        screen = Screen.ROUTINE
    }

    /** Lets go of the changes in the editor, but not for good. False if there are none. */
    private fun offerToContinue(notice: String): Boolean {
        val left = routine ?: return false
        val saved = store.library.value.routines.firstOrNull { it.id == left.id } ?: Routine()
        if (!routineEdited || left == saved) return false
        routineEdited = false
        persistSavedState()
        say(notice, "Continue editing") {
            offerToContinue(notice)
            picking = null
            // Otherwise it goes on where it was left.
            if (routine != left) editorVisit++
            loadRoutine(left, edited = true)
            screen = Screen.ROUTINE
        }
        return true
    }

    fun applyRoutineTemplate(template: RoutineTemplate) {
        val draft = RoutineTemplates.instantiate(template, store.library.value.favorites)
        val offered = offerToContinue("Earlier changes not saved")
        loadRoutine(draft.routine, edited = true)
        editorVisit++
        screen = Screen.ROUTINE
        // The offer would be replaced before anyone could read it.
        if (!offered && draft.matchedPlaces.isNotEmpty()) {
            val matched = draft.matchedPlaces.joinToString(", ")
            if (draft.missingCount > 0) {
                say("Matched $matched · pick ${draft.missingCount} more")
            } else {
                say("Pre-filled $matched from favorites")
            }
        }
    }

    fun duplicateRoutine(id: String) {
        val copy = store.duplicateRoutine(id) ?: return
        say("Duplicated ${copy.name}", "Edit") { editRoutine(copy) }
    }

    fun duplicateEditingRoutine() {
        val current = routine ?: return
        val copy = RoutineTemplates.duplicate(
            current,
            store.library.value.routines.map { it.name },
        )
        routine = copy
        say("Editing copy · tap Save to keep it")
    }

    fun changeStep(index: Int, change: (Step) -> Step) {
        routine = routine?.let { r -> r.copy(steps = r.steps.mapIndexed { i, s -> if (i == index) change(s) else s }) }
    }

    fun addStep(route: SavedRoute) {
        routine = routine?.let { it.copy(steps = it.steps + Step(route = route)) }
    }

    /** Chooses the place of an existing step, or adds a new one. */
    fun pickStep(index: Int?) = pick(if (routine?.steps.isNullOrEmpty()) "Choose where to start" else "Choose where to go") { end ->
        val place = Place("", end.name ?: UNNAMED, end.at)
        if (index != null) {
            val pickedHint = routine?.steps?.getOrNull(index)?.hint
            routine = routine?.let { r ->
                r.copy(
                    steps = r.steps.mapIndexed { i, step ->
                        when {
                            i == index -> step.copy(place = place, route = null, hint = null)
                            pickedHint != null && !step.hasTarget && step.hint.equals(pickedHint, ignoreCase = true) ->
                                step.copy(place = place, route = null, hint = null)
                            else -> step
                        }
                    },
                )
            }
        } else {
            routine = routine?.let { it.copy(steps = it.steps + Step(place, by = if (it.steps.isEmpty()) Travel.TELEPORT else Travel.WALK)) }
        }
        if (end.name == null) viewModelScope.launch {
            val found = graph.geocoder.nameOf(end.at) ?: return@launch
            // It may have been saved in the meantime.
            store.nameSteps(place, found)
            val open = routine ?: return@launch
            val saved = store.library.value.routines.firstOrNull { it.id == open.id && !routineEdited }
            val named = open.copy(steps = open.steps.map { if (it.place == place) it.copy(place = place.copy(name = found)) else it })
            loadRoutine(saved ?: named, routineEdited)
        }
    }

    fun saveRoutine() {
        val r = routine ?: return
        if (!r.isReady) return
        loadRoutine(store.saveRoutine(r.copy(name = r.name.ifBlank { r.steps.joinToString(", ") { it.name } })))
        shelf = Shelf.ROUTINES
        screen = Screen.LIBRARY
    }

    fun removeRoutine(id: String) {
        val removed = store.removeRoutineForUndo(id) ?: return
        if (runner.status.value?.routine?.id == id) runner.cancel()
        say("Removed ${removed.item.name}", "Undo") { store.restoreRoutine(removed.item, removed.index) }
    }

    fun startRoutine(r: Routine) {
        if (!r.isReady) return say("Choose a place for every step first")
        if (!access.refresh()) return say("Choose Pinpoint as the mock location app first")
        runner.start(r)
        clearPin()
        choose(PanelTab.PIN)
        screen = Screen.MAP
        centerOnMock()
    }

    // GPX

    fun importGpx(uri: Uri) {
        if (isSelfFileProviderUri(uri.authority, graph.packageName)) {
            say("This file cannot be opened")
            return
        }
        val gen = ++importGpxGen
        importGpxJob?.cancel()
        importGpxJob = viewModelScope.launch {
            try {
                val doc = withContext(Dispatchers.IO) {
                    val hintName = queryDisplayName(uri) ?: uri.lastPathSegment
                    graph.contentResolver.openInputStream(uri)?.use { input ->
                        GpxCodec.parseRouteFile(input, hintName = hintName)
                    } ?: throw IOException()
                }
                if (importGpxGen != gen) return@launch
                // A handful of planned points stays editable; a recorded track is kept as it is.
                val asTrack = doc.isTrack || doc.path.size > 25
                openRoute(
                    SavedRoute(
                        id = "",
                        name = doc.name ?: "Imported route",
                        stops = if (asTrack) emptyList() else doc.path,
                        track = if (asTrack) doc.path else emptyList(),
                        path = if (asTrack) doc.path else RoutePlanner.straight(doc.path),
                        loop = draft.loop,
                        speedKmh = draft.speedKmh,
                    ),
                    notice = "Imported ${doc.path.size} points",
                )
                if (RouteProfileBuilder.hasElevation(doc.path)) {
                    profileMetric = ProfileMetric.ELEVATION
                    routeProfileOpen = true
                }
            } catch (e: GpxException) {
                if (importGpxGen == gen) say(e.message ?: "This file is not a valid GPX, KML, or GeoJSON route.")
            } catch (_: IOException) {
                if (importGpxGen == gen) say("This file could not be read")
            } catch (_: SecurityException) {
                if (importGpxGen == gen) say("This file could not be read")
            } catch (_: IllegalArgumentException) {
                if (importGpxGen == gen) say("This file could not be read")
            } catch (_: IllegalStateException) {
                if (importGpxGen == gen) say("This file could not be read")
            }
        }
    }

    fun exportGpx(uri: Uri, route: SavedRoute) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) {
                graph.contentResolver.fillDocument(uri) { open ->
                    open().use { it.write(GpxCodec.write(route.name, route.path, route.stops).toByteArray(Charsets.UTF_8)) }
                }
            }
            say("Exported ${route.name}")
        } catch (_: IOException) {
            say("The file could not be saved")
        } catch (_: SecurityException) {
            say("The file could not be saved")
        } catch (_: IllegalArgumentException) {
            say("The file could not be saved")
        } catch (_: IllegalStateException) {
            say("The file could not be saved")
        }
    }

    /** For a file that was picked, but has nothing to go into it any more. */
    fun abandonExport(uri: Uri) = viewModelScope.launch {
        withContext(Dispatchers.IO) { graph.contentResolver.discardIfEmpty(uri) }
        say("The file could not be saved. Try again.")
    }

    // Backup & Restore

    fun exportBackup(uri: Uri, selection: BackupSelection) = viewModelScope.launch {
        if (backupBusy) {
            abandonExport(uri)
            return@launch
        }
        backupBusy = true
        try {
            val doc = PinpointBackup.create(
                library = store.library.value,
                settings = settings,
                appVersion = BuildConfig.VERSION_NAME,
                selection = selection,
            )
            withContext(Dispatchers.IO) {
                graph.contentResolver.fillDocument(uri) { open -> PinpointBackup.write(doc, open) }
            }
            say("Backup exported (${PinpointBackup.documentSummary(doc)})")
        } catch (e: BackupException) {
            say(e.message ?: "The backup file could not be saved")
        } catch (_: IOException) {
            say("The backup file could not be saved")
        } catch (_: SecurityException) {
            say("The backup file could not be saved")
        } catch (_: IllegalArgumentException) {
            say("The backup file could not be saved")
        } catch (_: IllegalStateException) {
            say("The backup file could not be saved")
        } finally {
            backupBusy = false
        }
    }

    fun loadBackup(uri: Uri) = viewModelScope.launch {
        if (isSelfFileProviderUri(uri.authority, graph.packageName)) {
            say("This file cannot be opened")
            return@launch
        }
        if (backupBusy) return@launch
        backupBusy = true
        try {
            val doc = withContext(Dispatchers.IO) {
                graph.contentResolver.openInputStream(uri)?.use(PinpointBackup::parse) ?: throw IOException()
            }
            pendingBackup = doc
        } catch (e: BackupException) {
            say(e.message ?: "This file is not a valid Pinpoint backup")
        } catch (_: IOException) {
            say("This file could not be read")
        } catch (_: SecurityException) {
            say("This file could not be read")
        } catch (_: IllegalArgumentException) {
            say("This file could not be read")
        } catch (_: IllegalStateException) {
            say("This file could not be read")
        } finally {
            backupBusy = false
        }
    }

    fun dismissPendingBackup() {
        pendingBackup = null
    }

    fun applyPendingBackup(selection: BackupSelection, mode: BackupMode) {
        val doc = pendingBackup ?: return
        pendingBackup = null
        val prevLinger = store.prefs.value.settings.linger
        val prevCacheLimit = store.prefs.value.settings.mapCacheLimitMb
        val (plan, snapshot) = store.applyBackup(doc, selection, mode)
        syncStateAfterLibraryOrSettingsChange(
            favorites = plan.library.favorites,
            routines = plan.library.routines,
            previousLinger = prevLinger,
            previousCacheLimitMb = prevCacheLimit,
        )
        if (plan.hasChanges) {
            say(plan.appliedNotice(), "Undo") {
                val beforeUndoLinger = store.prefs.value.settings.linger
                val beforeUndoCacheLimit = store.prefs.value.settings.mapCacheLimitMb
                store.restoreSnapshot(snapshot)
                syncStateAfterLibraryOrSettingsChange(
                    favorites = store.library.value.favorites,
                    routines = store.library.value.routines,
                    previousLinger = beforeUndoLinger,
                    previousCacheLimitMb = beforeUndoCacheLimit,
                )
                say("Restore undone")
            }
        } else {
            say(plan.appliedNotice())
        }
    }

    private fun syncStateAfterLibraryOrSettingsChange(
        favorites: List<Place>,
        routines: List<Routine>,
        previousLinger: LingerConfig,
        previousCacheLimitMb: Int,
    ) {
        mapFavoriteTag = reconcileMapFavoriteTag(favorites, mapFavoriteTag)
        val editId = editingFavoriteId
        if (editId != null && favorites.none { it.id == editId }) {
            editingFavoriteId = null
        }
        val activeRoutineId = runner.status.value?.routine?.id
        if (activeRoutineId != null && routines.none { it.id == activeRoutineId }) {
            runner.cancel()
        }
        val currentSettings = store.prefs.value.settings
        if (currentSettings.linger != previousLinger) {
            lingerRadiusPreviewM = null
            session.updateLinger(currentSettings.linger)
        }
        if (currentSettings.mapCacheLimitMb != previousCacheLimitMb) {
            val bytes = OfflineMapCache.limitBytes(currentSettings.mapCacheLimitMb)
            val removal = flushPendingRemoval()
            viewModelScope.launch {
                removal?.join()
                graph.cacheOpMutex.withLock {
                    val statsGen = ++cacheStatsGen
                    val currentStats = withContext(Dispatchers.IO) { graph.tileCache.stats() }
                    // The areas saved on this phone need more than the backup allows.
                    if (currentStats.savedBytes > bytes && currentSettings.mapCacheLimitMb < previousCacheLimitMb) {
                        updateSettings { it.copy(mapCacheLimitMb = previousCacheLimitMb) }
                        if (cacheStatsGen == statsGen) cacheStats = currentStats
                    } else {
                        val stats = withContext(Dispatchers.IO) {
                            graph.tileCache.setMaxBytes(bytes)
                            graph.tileCache.stats()
                        }
                        if (cacheStatsGen == statsGen) cacheStats = stats
                    }
                }
            }
        }
    }

    // Search

    fun onQuery(text: String) = lookUp(text, submitted = false)

    /** For the search key, which also looks for names too short to be searched while typing. */
    fun submitQuery() = lookUp(query, submitted = true)

    private fun lookUp(text: String, submitted: Boolean) {
        query = text
        if (!restoring) UiStateBundle.saveQuery(savedState, text)
        val gen = ++searchGen
        searchJob?.cancel()
        val trimmed = text.trim()
        typedLocation = parseTypedQuery(trimmed)
        if (typedLocation != null || !isWorthSearching(trimmed, submitted) || CoordinateParser.firstUrl(trimmed) != null) {
            search = SearchState.Idle
            return
        }
        search = SearchState.Loading
        searchJob = viewModelScope.launch {
            if (!submitted) delay(350)
            val result = try {
                SearchState.Found(graph.geocoder.search(trimmed))
            } catch (_: SearchBusyException) {
                SearchState.Busy
            } catch (_: IOException) {
                SearchState.Offline
            }
            if (searchGen == gen) search = result
        }
    }

    fun retrySearch() = submitQuery()

    fun refreshCacheStats() {
        val statsGen = ++cacheStatsGen
        viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) { graph.tileCache.stats() }
            if (cacheStatsGen == statsGen) cacheStats = stats
        }
    }

    fun updateMapCacheLimit(limitMb: Int) {
        val clamped = OfflineMapCache.clampCacheLimitMb(limitMb)
        val removal = flushPendingRemoval()
        viewModelScope.launch {
            removal?.join()
            graph.cacheOpMutex.withLock {
                val saved = withContext(Dispatchers.IO) { graph.tileCache.stats() }.savedBytes
                if (clamped < settings.mapCacheLimitMb && saved > OfflineMapCache.limitBytes(clamped)) {
                    return@withLock say("Your saved areas take up ${Format.bytes(saved)}. Remove one first.")
                }
                updateSettings { it.copy(mapCacheLimitMb = clamped) }
                val statsGen = ++cacheStatsGen
                val stats = withContext(Dispatchers.IO) {
                    graph.tileCache.setMaxBytes(OfflineMapCache.limitBytes(clamped))
                    graph.tileCache.stats()
                }
                if (cacheStatsGen == statsGen) cacheStats = stats
            }
        }
    }

    /** Jumps to the map and opens the Layers & Offline download sheet. */
    fun openOfflineDownload() {
        screen = Screen.MAP
        layersSheetOpen = true
        refreshCacheStats()
    }

    suspend fun planOfflineArea(layer: MapLayer, detail: OfflineDetail): OfflineRegionPlan? {
        val bounds = map.visibleBounds() ?: return null
        return withContext(Dispatchers.IO) {
            OfflineRegionPlanner.plan(bounds, layer, detail, graph.tileCache)
        }
    }

    suspend fun isAreaSaved(plan: OfflineRegionPlan, regions: List<OfflineRegion>): Boolean =
        withContext(Dispatchers.Default) { OfflineRegionPlanner.isSaved(plan, regions) }

    suspend fun hasRoomFor(plan: OfflineRegionPlan, regions: List<OfflineRegion>): Boolean =
        withContext(Dispatchers.Default) { OfflineRegionPlanner.hasRoom(plan, regions) }

    fun startOfflineDownload(layer: MapLayer, detail: OfflineDetail) {
        downloadArea(map.visibleBounds() ?: return, layer, detail, of = null)
    }

    /** Downloads what is missing from a saved area or too old. */
    fun updateOfflineRegion(region: OfflineRegion) = downloadArea(region.bounds, region.layer, region.detail, of = region)

    private fun downloadArea(bounds: OfflineBounds, layer: MapLayer, detail: OfflineDetail, of: OfflineRegion?) {
        if (offlineJob?.isActive == true) return
        val removal = flushPendingRemoval()
        offlineCancelSilent = false
        val gen = ++offlineGen
        activeOfflineLayer = layer
        updatingRegion = of?.id
        offlineJob = viewModelScope.launch {
            fun stop() {
                activeOfflineLayer = null
                updatingRegion = null
                activeOfflinePaths = emptySet()
            }
            // Wait for any pending region removal so its tiles are already cleared before planning.
            removal?.join()
            // An area being removed is gone before this counts what is there, or leaves alone what this needs.
            val plan = graph.cacheOpMutex.withLock {
                withContext(Dispatchers.IO) { OfflineRegionPlanner.plan(bounds, layer, detail, graph.tileCache) }.also {
                    if (offlineGen == gen) activeOfflinePaths = it.tiles.mapTo(HashSet(it.tiles.size)) { tile -> tile.path }
                }
            }
            if (offlineGen != gen) return@launch
            if (plan.exceedsLimit) {
                stop()
                say("This area is too large. Zoom in or choose less detail.")
                return@launch
            }
            if (of != null && plan.toDownload == 0) {
                if (of.missing > 0) {
                    val bytes = withContext(Dispatchers.IO) { graph.tileCache.bytesOf(plan.tiles.map { it.path }) }
                    updateRecord(of.copy(missing = 0, bytes = bytes))
                }
                stop()
                say("${of.name} is up to date")
                return@launch
            }
            if (plan.tiles.isEmpty() || of == null && !hasRoomFor(plan, store.prefs.value.offlineRegions)) {
                stop()
                return@launch
            }
            val fallbackName = Format.coordinates(bounds.center, digits = 3)
            val initialName = of?.name ?: store.favoriteAt(bounds.center)?.name ?: fallbackName
            var foundName: String? = null
            val resolvedNameJob = viewModelScope.launch {
                if (of != null) return@launch
                val geoName = try {
                    graph.geocoder.nameOf(bounds.center)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!geoName.isNullOrBlank() && offlineGen == gen) {
                    foundName = geoName
                    offlineDownload = offlineDownload?.copy(regionName = geoName)
                }
            }
            try {
                var noticeText: String? = null
                var updatedStats: CacheStats? = null
                var statsGen = 0
                graph.tileCache.keepingArriving(activeOfflinePaths) {
                    val result = graph.offlineDownloader.download(plan, initialName) { progress ->
                        viewModelScope.launch(Dispatchers.Main.immediate) {
                            if (offlineGen == gen) {
                                offlineDownload = progress.copy(regionName = foundName ?: progress.regionName)
                            }
                        }
                    }
                    withTimeoutOrNull(1_500L) { resolvedNameJob.join() }
                    if (offlineGen != gen) return@keepingArriving
                    val finalName = foundName ?: initialName
                    val regionBytes = withContext(Dispatchers.IO) {
                        graph.tileCache.bytesOf(plan.tiles.map { it.path })
                    }
                    // A part that was not missing before is one that the server does not have.
                    val missing = if (of != null) minOf(of.missing, result.missing) else result.missing
                    if (result.offlineAbort && result.downloaded == 0) {
                        noticeText = "No connection, so nothing was downloaded"
                    } else if (result.downloaded > 0 || result.skipped > 0 && (of != null || missing == 0)) {
                        val savedBytes = regionBytes.takeIf { it > 0L } ?: result.bytesDownloaded
                        val whole = result.failed == 0 && !result.offlineAbort
                        graph.cacheOpMutex.withLock {
                            if (offlineGen != gen) return@withLock
                            val recorded = recordOfflineRegion(
                                OfflineRegion(
                                    id = of?.id ?: java.util.UUID.randomUUID().toString(),
                                    name = finalName,
                                    layer = layer,
                                    detail = detail,
                                    bounds = bounds,
                                    minZoom = plan.minZoom,
                                    maxZoom = plan.maxZoom,
                                    tileCount = plan.totalTiles,
                                    bytes = savedBytes,
                                    savedAt = if (of != null && (!whole || result.downloaded == 0)) of.savedAt else System.currentTimeMillis(),
                                    missing = missing,
                                ),
                                update = of != null,
                            )
                            // Protect the saved tiles before releasing arriving protection so concurrent pans or removals cannot drop them.
                            val regions = store.prefs.value.offlineRegions
                            withContext(Dispatchers.IO) {
                                graph.tileCache.keepSaved(OfflineRegionPlanner.tilePaths(regions))
                            }
                            noticeText = downloadNotice(finalName, result, missing, recorded, update = of != null)
                        }
                    } else {
                        noticeText = "The map could not be downloaded"
                    }
                    statsGen = ++cacheStatsGen
                    updatedStats = withContext(Dispatchers.IO) { graph.tileCache.stats() }
                }
                if (offlineGen != gen) return@launch
                tiles.onDiskUpdated(evictMemory = of != null)
                updatedStats?.let { if (cacheStatsGen == statsGen) cacheStats = it }
                noticeText?.let { say(it) }
            } catch (e: CancellationException) {
                if (viewModelScope.isActive && !offlineCancelSilent) {
                    tiles.onDiskUpdated()
                    refreshCacheStats()
                    say("Offline download cancelled")
                }
                throw e
            } finally {
                resolvedNameJob.cancel()
                if (offlineGen == gen) {
                    offlineGen++
                    activeOfflineLayer = null
                    activeOfflinePaths = emptySet()
                    offlineDownload = null
                    updatingRegion = null
                    offlineJob = null
                }
            }
        }
    }

    fun cancelOfflineDownload() = cancelOfflineDownload(silent = false)

    private fun cancelOfflineDownload(silent: Boolean): Job? {
        val job = offlineJob
        offlineCancelSilent = silent
        offlineGen++
        activeOfflineLayer = null
        activeOfflinePaths = emptySet()
        job?.cancel()
        offlineJob = null
        offlineDownload = null
        updatingRegion = null
        return job
    }

    private suspend fun cancelAndAwaitOfflineDownload(silent: Boolean) {
        cancelOfflineDownload(silent)?.join()
    }

    /** Whether [region] is among the saved areas now. */
    private suspend fun recordOfflineRegion(region: OfflineRegion, update: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (update) updateRecord(region)
            else store.updatePrefs { it.copy(offlineRegions = OfflineRegionPlanner.withRegion(it.offlineRegions, region)) }
            store.prefs.value.offlineRegions.any { it.id == region.id }
        }

    private fun updateRecord(region: OfflineRegion) =
        store.updatePrefs { it.copy(offlineRegions = OfflineRegionPlanner.withUpdated(it.offlineRegions, region)) }

    fun focusOfflineRegion(region: OfflineRegion) {
        screen = Screen.MAP
        directionsOpen = false
        following = false
        if (region.layer == MapLayer.SATELLITE || region.layer == MapLayer.TERRAIN) {
            updateSettings { it.copy(layer = region.layer) }
        } else if (settings.layer == MapLayer.SATELLITE || settings.layer == MapLayer.TERRAIN) {
            // Saved for both light and dark, so the map can go back to following the app.
            updateSettings { it.copy(layer = null) }
        }
        map.flyTo(region.bounds.center, region.bounds.zoom)
    }

    /** Where the settings page should scroll to once it is on screen. */
    var settingsTarget by mutableStateOf<SettingsSection?>(null)

    fun openSettings(section: SettingsSection) {
        settingsTarget = section
        screen = Screen.SETTINGS
    }

    /** The [saved] areas without the one being removed, which stays complete on the phone for as long as that can be undone. */
    fun shownRegions(saved: List<OfflineRegion>): List<OfflineRegion> =
        removingRegion?.let { id -> saved.filterNot { it.id == id } } ?: saved

    fun deleteOfflineRegion(id: String) {
        val target = store.prefs.value.offlineRegions.firstOrNull { it.id == id } ?: return
        removingRegion?.let(::finishRemoval)
        removingRegion = id
        say("Removed ${target.name}", "Undo", onGone = { finishRemoval(id) }) {
            if (removingRegion == id) removingRegion = null
        }
    }

    private fun flushPendingRemoval(): Job? {
        removingRegion?.let(::finishRemoval)
        return graph.pendingRemovalJob
    }

    private fun finishRemoval(id: String): Job? {
        if (removingRegion != id) return graph.pendingRemovalJob
        removingRegion = null
        val target = store.prefs.value.offlineRegions.firstOrNull { it.id == id } ?: return graph.pendingRemovalJob
        store.updatePrefs { it.copy(offlineRegions = it.offlineRegions.filterNot { region -> region.id == id }) }
        val previous = graph.pendingRemovalJob
        // Run tile deletion on the app scope so backing out of the activity during Undo never strands tiles on disk.
        val job = graph.launchInBackground {
            previous?.join()
            graph.cacheOpMutex.withLock {
                val statsGen = withContext(Dispatchers.Main.immediate) { ++cacheStatsGen }
                val liveRemaining = store.prefs.value.offlineRegions
                val protected = activeOfflinePaths
                graph.tileCache.keepSaved(OfflineRegionPlanner.tilePaths(liveRemaining))
                graph.tileCache.removeUnsaved(OfflineRegionPlanner.deletableTilePaths(target, liveRemaining, protected))
                val stats = graph.tileCache.stats()
                withContext(Dispatchers.Main.immediate) {
                    tiles.clearCache()
                    tiles.refill()
                    if (viewModelScope.isActive && cacheStatsGen == statsGen) cacheStats = stats
                }
            }
        }
        graph.pendingRemovalJob = job
        return job
    }

    suspend fun clearCacheBucket(bucket: CacheBucket) {
        flushPendingRemoval()?.join()
        graph.cacheOpMutex.withLock {
            val downloadingLayer = activeOfflineLayer ?: offlineDownload?.layer
            if (offlineJob?.isActive == true && downloadingLayer != null && OfflineMapCache.bucketFor(downloadingLayer) == bucket) {
                cancelAndAwaitOfflineDownload(silent = true)
            }
            val statsGen = ++cacheStatsGen
            val stats = withContext(Dispatchers.IO) {
                graph.tileCache.clearPrefixes(bucket.prefixes)
                graph.tileCache.stats()
            }
            if (bucket == CacheBucket.ELEVATION) graph.elevation.clearMemory()
            tiles.clearCache()
            tiles.refill()
            if (cacheStatsGen == statsGen) cacheStats = stats
        }
        say(clearedNotice(shownRegions(store.prefs.value.offlineRegions).any { it.layer in bucket.layers }))
    }

    suspend fun clearMapCache() {
        flushPendingRemoval()?.join()
        graph.cacheOpMutex.withLock {
            cancelAndAwaitOfflineDownload(silent = true)
            val statsGen = ++cacheStatsGen
            val stats = withContext(Dispatchers.IO) {
                graph.tileCache.clear()
                graph.tileCache.stats()
            }
            graph.elevation.clearMemory()
            tiles.clearCache()
            tiles.refill()
            if (cacheStatsGen == statsGen) cacheStats = stats
        }
        say(clearedNotice(shownRegions(store.prefs.value.offlineRegions).isNotEmpty()))
    }

    private fun clearedNotice(savedLeft: Boolean) =
        if (savedLeft) "Map cache cleared. Saved areas are still here." else "Map cache cleared"

    // Updates

    val updates = AppUpdates(
        object : UpdateHost {
            private val prefs by lazy { graph.getSharedPreferences("pinpoint_updates", android.content.Context.MODE_PRIVATE) }
            override var lastCheck: Long
                get() = prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L)
                set(value) = prefs.edit { putLong(KEY_LAST_UPDATE_CHECK, value) }
            override val mocking get() = session.state.value.active
            override fun now() = System.currentTimeMillis()
            override suspend fun fetchLatest() = AppUpdater.fetchLatest()
            override suspend fun download(update: ReleaseUpdate, onProgress: (Long, Long) -> Unit) =
                AppUpdater.downloadApk(graph, update, onProgress)
            override fun canInstall() = graph.packageManager.canRequestPackageInstalls()
            override fun install(apk: File) = AppUpdater.installApk(graph, apk)
            override fun say(text: String, action: String?, onAction: () -> Unit) = this@MainViewModel.say(text, action, onAction = onAction)
            override fun openSettings(section: SettingsSection) = this@MainViewModel.openSettings(section)
        },
        viewModelScope,
    )

    private companion object {
        const val NO_ACCESS = "Choose Pinpoint as the mock location app first"
        const val KEY_LAST_UPDATE_CHECK = "last_check_ms"
        const val MAX_SHARED_TEXT_CHARS = 8_192
        const val JSON_PEEK_BYTES = 2_048
    }
}

/** What to say about a finished download of the area [name]. [missing] parts of it are not on the phone, and it is [recorded] as saved or not. */
internal fun downloadNotice(name: String, result: OfflineDownloadProgress, missing: Int, recorded: Boolean, update: Boolean): String = when {
    !recorded && result.offlineAbort -> "Connection lost. What was downloaded is kept."
    !recorded && missing > 0 -> "Some parts of $name could not be downloaded"
    result.offlineAbort && missing > 0 && update -> "Connection lost. Some parts of $name are still missing."
    result.offlineAbort && missing > 0 -> "Connection lost. Saved $name, but some parts are missing."
    result.offlineAbort -> "Connection lost. Some parts of $name are not up to date."
    update && missing > 0 && result.downloaded == 0 -> "The missing parts of $name could not be downloaded"
    update && missing > 0 -> "Some parts of $name are still missing"
    result.failed > 0 && missing == 0 -> "Some parts of $name could not be updated"
    result.failed > 0 -> "Saved $name, but some parts are missing"
    update && result.downloaded == 0 -> "$name is up to date"
    update -> "Updated $name (${Format.bytes(result.bytesDownloaded)})"
    result.downloaded == 0 -> "Saved $name offline"
    else -> "Saved $name offline (${Format.bytes(result.bytesDownloaded)})"
}

internal data class SavedUiState(
    val screen: Screen = Screen.MAP,
    val tab: PanelTab = PanelTab.PIN,
    val shelf: Shelf = Shelf.FAVORITES,
    val mapFavoriteTag: String? = null,
    val query: String = "",
    val pin: Pin? = null,
    val draftId: String = "",
    val draftName: String? = null,
    val draftStops: List<RoutePoint> = emptyList(),
    val draftHasTrack: Boolean = false,
    /** Finds the recorded track in its own file. */
    val draftTrackToken: String? = null,
    val draftSnap: Boolean = true,
    val draftLoop: LoopMode = LoopMode.ONCE,
    val draftSpeedKmh: Double = Pace.WALK.kmh,
    val draftRealistic: Boolean = true,
    val draftLinger: Boolean = false,
    val directionsOpen: Boolean = false,
    val directionsMode: DirectionsMode = DirectionsMode.WALK,
    val waypoints: List<Endpoint?> = DirectionsStops.default(),
    val routine: Routine? = null,
    val routineEdited: Boolean = false,
    val editingFavoriteId: String? = null,
    val layersSheetOpen: Boolean = false,
    val offlineDetail: OfflineDetail = OfflineDetail.STREETS,
)

/**
 * Compact, strictly bounded process-death persistence for UI state via [SavedStateHandle].
 * Never writes large snapped route polylines or tracks to the Binder transaction bundle.
 */
internal object UiStateBundle {
    const val MAX_SAVED_DRAFT_STOPS = 50
    const val MAX_SAVED_QUERY_CHARS = 512
    const val MAX_SAVED_ROUTINE_CHARS = 16_384
    const val MAX_SAVED_ROUTINE_STEPS = 40
    private const val MAX_LABEL_CHARS = 120
    private const val MAX_TAG_CHARS = 64

    private val routineJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private const val KEY_PRESENT = "ui_state_v1"
    private const val KEY_SCREEN = "ui_screen"
    private const val KEY_TAB = "ui_tab"
    private const val KEY_SHELF = "ui_shelf"
    private const val KEY_FAV_TAG = "ui_fav_tag"
    private const val KEY_QUERY = "ui_query"
    private const val KEY_PIN_LAT = "ui_pin_lat"
    private const val KEY_PIN_LNG = "ui_pin_lng"
    private const val KEY_PIN_NAME = "ui_pin_name"
    private const val KEY_PIN_FAV_ID = "ui_pin_fav_id"
    private const val KEY_DRAFT_ID = "ui_draft_id"
    private const val KEY_DRAFT_NAME = "ui_draft_name"
    private const val KEY_DRAFT_HAS_TRACK = "ui_draft_has_track"
    private const val KEY_DRAFT_TRACK_TOKEN = "ui_draft_track_token"
    private const val KEY_DRAFT_STOPS_LAT = "ui_draft_stops_lat"
    private const val KEY_DRAFT_STOPS_LNG = "ui_draft_stops_lng"
    private const val KEY_DRAFT_SNAP = "ui_draft_snap"
    private const val KEY_DRAFT_LOOP = "ui_draft_loop"
    private const val KEY_DRAFT_SPEED = "ui_draft_speed"
    private const val KEY_DRAFT_REALISTIC = "ui_draft_realistic"
    private const val KEY_DRAFT_LINGER = "ui_draft_linger"
    private const val KEY_DIR_OPEN = "ui_dir_open"
    private const val KEY_DIR_MODE = "ui_dir_mode"
    private const val KEY_DIR_PRESENT = "ui_dir_present"
    private const val KEY_DIR_LAT = "ui_dir_lat"
    private const val KEY_DIR_LNG = "ui_dir_lng"
    private const val KEY_DIR_NAMES = "ui_dir_names"
    private const val KEY_ROUTINE_JSON = "ui_routine_json"
    private const val KEY_ROUTINE_EDITED = "ui_routine_edited"
    private const val KEY_EDIT_FAV_ID = "ui_edit_fav_id"
    private const val KEY_LAYERS_OPEN = "ui_layers_open"
    private const val KEY_OFFLINE_DETAIL = "ui_offline_detail"

    fun saveQuery(handle: SavedStateHandle, query: String) {
        handle[KEY_PRESENT] = true
        handle[KEY_QUERY] = query.take(MAX_SAVED_QUERY_CHARS)
    }

    fun save(handle: SavedStateHandle, state: SavedUiState) {
        handle[KEY_PRESENT] = true
        val encodedRoutine = state.routine?.let(::encodeCompactRoutine)
        // Only persist Screen.ROUTINE when a valid compact Routine draft is also persisted.
        val safeScreen = if (state.screen == Screen.ROUTINE && encodedRoutine == null) Screen.MAP else state.screen
        handle[KEY_SCREEN] = safeScreen.name
        handle[KEY_TAB] = state.tab.name
        handle[KEY_SHELF] = state.shelf.name
        handle[KEY_FAV_TAG] = state.mapFavoriteTag?.trim()?.take(MAX_TAG_CHARS)?.ifEmpty { null }
        handle[KEY_QUERY] = state.query.take(MAX_SAVED_QUERY_CHARS)
        handle[KEY_ROUTINE_JSON] = encodedRoutine
        handle[KEY_ROUTINE_EDITED] = state.routineEdited
        handle[KEY_EDIT_FAV_ID] = state.editingFavoriteId?.trim()?.take(MAX_TAG_CHARS)?.ifEmpty { null }
        handle[KEY_LAYERS_OPEN] = state.layersSheetOpen
        handle[KEY_OFFLINE_DETAIL] = state.offlineDetail.name

        val validPin = state.pin?.takeIf { Geo.isValid(it.at.lat, it.at.lng) }
        handle[KEY_PIN_LAT] = validPin?.at?.lat
        handle[KEY_PIN_LNG] = validPin?.at?.lng
        handle[KEY_PIN_NAME] = validPin?.name?.take(MAX_LABEL_CHARS)
        handle[KEY_PIN_FAV_ID] = validPin?.favoriteId?.trim()?.take(MAX_TAG_CHARS)?.ifEmpty { null }

        val allValidStops = state.draftStops.filter { Geo.isValid(it.lat, it.lng) }
        val truncatedStops = allValidStops.size > MAX_SAVED_DRAFT_STOPS
        val validStops = if (truncatedStops) allValidStops.take(MAX_SAVED_DRAFT_STOPS) else allValidStops
        // Never persist an orphaned or partial saved-route identity that could clobber a Library route on restore:
        // - empty draft (no stops and no track),
        // - hybrid track + appended stops (track polyline is omitted from Bundle), or
        // - stops truncated at MAX_SAVED_DRAFT_STOPS.
        val keepIdentity = !truncatedStops &&
            ((!state.draftHasTrack && validStops.isNotEmpty()) || (state.draftHasTrack && validStops.isEmpty()))
        handle[KEY_DRAFT_ID] = if (keepIdentity) state.draftId.take(MAX_TAG_CHARS) else ""
        handle[KEY_DRAFT_NAME] = if (keepIdentity) state.draftName?.take(MAX_LABEL_CHARS) else null
        handle[KEY_DRAFT_HAS_TRACK] = state.draftHasTrack
        handle[KEY_DRAFT_TRACK_TOKEN] = state.draftTrackToken
        handle[KEY_DRAFT_STOPS_LAT] = DoubleArray(validStops.size) { validStops[it].lat }
        handle[KEY_DRAFT_STOPS_LNG] = DoubleArray(validStops.size) { validStops[it].lng }
        handle[KEY_DRAFT_SNAP] = state.draftSnap
        handle[KEY_DRAFT_LOOP] = state.draftLoop.name
        handle[KEY_DRAFT_SPEED] = state.draftSpeedKmh.takeIf { it.isFinite() }?.coerceIn(1.0, 300.0) ?: Pace.WALK.kmh
        handle[KEY_DRAFT_REALISTIC] = state.draftRealistic
        handle[KEY_DRAFT_LINGER] = state.draftLinger

        val normalizedWaypoints = DirectionsStops.normalize(state.waypoints)
        handle[KEY_DIR_OPEN] = state.directionsOpen
        handle[KEY_DIR_MODE] = state.directionsMode.name
        handle[KEY_DIR_PRESENT] = BooleanArray(normalizedWaypoints.size) { i ->
            normalizedWaypoints[i]?.let { Geo.isValid(it.at.lat, it.at.lng) } == true
        }
        handle[KEY_DIR_LAT] = DoubleArray(normalizedWaypoints.size) { i ->
            normalizedWaypoints[i]?.takeIf { Geo.isValid(it.at.lat, it.at.lng) }?.at?.lat ?: Double.NaN
        }
        handle[KEY_DIR_LNG] = DoubleArray(normalizedWaypoints.size) { i ->
            normalizedWaypoints[i]?.takeIf { Geo.isValid(it.at.lat, it.at.lng) }?.at?.lng ?: Double.NaN
        }
        handle[KEY_DIR_NAMES] = ArrayList<String>(normalizedWaypoints.size).apply {
            for (end in normalizedWaypoints) {
                add(end?.name?.take(MAX_LABEL_CHARS) ?: "")
            }
        }
    }

    fun restore(handle: SavedStateHandle): SavedUiState? {
        if (handle.get<Boolean>(KEY_PRESENT) != true) return null
        val routine = handle.get<String>(KEY_ROUTINE_JSON)?.let(::decodeCompactRoutine)
        val screen = enumOrDefault(handle.get<String>(KEY_SCREEN), Screen.MAP)
            .let { if (it == Screen.ROUTINE && routine == null) Screen.MAP else it }
        val tab = enumOrDefault(handle.get<String>(KEY_TAB), PanelTab.PIN)
        val shelf = enumOrDefault(handle.get<String>(KEY_SHELF), Shelf.FAVORITES)
        val favTag = handle.get<String>(KEY_FAV_TAG)?.trim()?.take(MAX_TAG_CHARS)?.ifEmpty { null }
        val query = (handle.get<String>(KEY_QUERY) ?: "").take(MAX_SAVED_QUERY_CHARS)
        val editingFavoriteId = handle.get<String>(KEY_EDIT_FAV_ID)?.trim()?.take(MAX_TAG_CHARS)?.ifEmpty { null }
        val layersSheetOpen = handle.get<Boolean>(KEY_LAYERS_OPEN) ?: false
        val offlineDetail = enumOrDefault(handle.get<String>(KEY_OFFLINE_DETAIL), OfflineDetail.STREETS)

        val pinLat = handle.get<Double>(KEY_PIN_LAT)
        val pinLng = handle.get<Double>(KEY_PIN_LNG)
        val pin = if (pinLat != null && pinLng != null && Geo.isValid(pinLat, pinLng)) {
            Pin(
                at = LatLng(pinLat, pinLng),
                name = handle.get<String>(KEY_PIN_NAME)?.take(MAX_LABEL_CHARS),
                favoriteId = handle.get<String>(KEY_PIN_FAV_ID)?.trim()?.take(MAX_TAG_CHARS)?.ifEmpty { null },
            )
        } else {
            null
        }

        val stopLats = handle.get<DoubleArray>(KEY_DRAFT_STOPS_LAT)
        val stopLngs = handle.get<DoubleArray>(KEY_DRAFT_STOPS_LNG)
        val stopCount = if (stopLats != null && stopLngs != null) {
            minOf(stopLats.size, stopLngs.size, MAX_SAVED_DRAFT_STOPS)
        } else {
            0
        }
        val draftStops = ArrayList<RoutePoint>(stopCount)
        for (i in 0 until stopCount) {
            val lat = stopLats?.get(i) ?: continue
            val lng = stopLngs?.get(i) ?: continue
            if (Geo.isValid(lat, lng)) draftStops += LatLng(lat, lng).toRoutePoint()
        }

        val draftId = (handle.get<String>(KEY_DRAFT_ID) ?: "").take(MAX_TAG_CHARS)
        val draftName = handle.get<String>(KEY_DRAFT_NAME)?.take(MAX_LABEL_CHARS)
        val draftHasTrack = handle.get<Boolean>(KEY_DRAFT_HAS_TRACK) ?: false
        val draftSnap = handle.get<Boolean>(KEY_DRAFT_SNAP) ?: true
        val draftLoop = enumOrDefault(handle.get<String>(KEY_DRAFT_LOOP), LoopMode.ONCE)
        val draftSpeed = handle.get<Double>(KEY_DRAFT_SPEED)
            ?.takeIf { it.isFinite() }
            ?.coerceIn(1.0, 300.0)
            ?: Pace.WALK.kmh
        val draftRealistic = handle.get<Boolean>(KEY_DRAFT_REALISTIC) ?: true
        val draftLinger = handle.get<Boolean>(KEY_DRAFT_LINGER) ?: false

        val dirOpen = handle.get<Boolean>(KEY_DIR_OPEN) ?: false
        val dirMode = enumOrDefault(handle.get<String>(KEY_DIR_MODE), DirectionsMode.WALK)
        val dirPresent = handle.get<BooleanArray>(KEY_DIR_PRESENT)
        val dirLats = handle.get<DoubleArray>(KEY_DIR_LAT)
        val dirLngs = handle.get<DoubleArray>(KEY_DIR_LNG)
        val dirNames = handle.get<List<String>>(KEY_DIR_NAMES)
        val waypoints = if (dirPresent != null && dirLats != null && dirLngs != null) {
            val count = minOf(dirPresent.size, dirLats.size, dirLngs.size, DirectionsStops.MAX_STOPS)
            val raw = List(count) { i ->
                if (!dirPresent[i]) {
                    null
                } else {
                    val lat = dirLats[i]
                    val lng = dirLngs[i]
                    if (Geo.isValid(lat, lng)) {
                        val name = dirNames?.getOrNull(i)?.take(MAX_LABEL_CHARS)?.ifEmpty { null }
                        Endpoint(name, LatLng(lat, lng))
                    } else {
                        null
                    }
                }
            }
            DirectionsStops.normalize(raw)
        } else {
            DirectionsStops.default()
        }

        return SavedUiState(
            screen = screen,
            tab = tab,
            shelf = shelf,
            mapFavoriteTag = favTag,
            query = query,
            pin = pin,
            draftId = draftId,
            draftName = draftName,
            draftStops = draftStops,
            draftHasTrack = draftHasTrack,
            draftTrackToken = handle.get<String>(KEY_DRAFT_TRACK_TOKEN),
            draftSnap = draftSnap,
            draftLoop = draftLoop,
            draftSpeedKmh = draftSpeed,
            draftRealistic = draftRealistic,
            draftLinger = draftLinger,
            directionsOpen = dirOpen,
            directionsMode = dirMode,
            waypoints = waypoints,
            routine = routine,
            routineEdited = handle.get<Boolean>(KEY_ROUTINE_EDITED) == true,
            editingFavoriteId = editingFavoriteId,
            layersSheetOpen = layersSheetOpen,
            offlineDetail = offlineDetail,
        )
    }

    /**
     * Rehydrates any saved-route stubs inside a restored [Routine] draft from [savedRoutes] by ID,
     * clearing a step's route cleanly if that saved route was removed from Library.
     */
    fun rehydrateRoutine(restored: Routine, savedRoutes: List<SavedRoute>): Routine {
        if (restored.steps.none { it.route != null }) return restored
        val byId = savedRoutes.associateBy { it.id }
        return restored.copy(
            steps = restored.steps.map { step ->
                val stub = step.route ?: return@map step
                val full = stub.id.takeIf { it.isNotBlank() }?.let(byId::get)
                step.copy(route = full)
            },
        )
    }

    private fun encodeCompactRoutine(routine: Routine): String? {
        // Saving a shortened draft would overwrite the whole routine.
        if (routine.steps.size > MAX_SAVED_ROUTINE_STEPS) return null
        val compact = sanitizeCompactRoutine(routine)
        return try {
            val encoded = routineJson.encodeToString(compact)
            encoded.takeIf { it.length <= MAX_SAVED_ROUTINE_CHARS }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeCompactRoutine(raw: String): Routine? {
        if (raw.isEmpty() || raw.length > MAX_SAVED_ROUTINE_CHARS) return null
        return try {
            sanitizeCompactRoutine(routineJson.decodeFromString<Routine>(raw))
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeCompactRoutine(routine: Routine): Routine = routine.copy(
        id = routine.id.take(MAX_TAG_CHARS),
        name = routine.name.take(MAX_LABEL_CHARS),
        steps = routine.steps.take(MAX_SAVED_ROUTINE_STEPS).map { step ->
            val cleanPlace = step.place?.takeIf { Geo.isValid(it.at.lat, it.at.lng) }?.let { p ->
                Place(
                    id = p.id.take(MAX_TAG_CHARS),
                    name = p.name.take(MAX_LABEL_CHARS),
                    at = p.at,
                    tags = p.tags.take(8).map { it.take(MAX_TAG_CHARS) },
                )
            }
            val routeStub = step.route?.takeIf { it.id.isNotBlank() }?.let { r ->
                SavedRoute(
                    id = r.id.take(MAX_TAG_CHARS),
                    name = r.name.take(MAX_LABEL_CHARS),
                    path = emptyList(),
                )
            }
            step.copy(
                place = cleanPlace,
                route = routeStub,
                minutes = step.minutes.coerceIn(0, Step.MAX_STAY_MINUTES),
                hint = step.hint?.take(MAX_LABEL_CHARS),
            )
        },
    )

    /**
     * Reconstructs [RouteDraft] from [restored] without ever carrying an orphaned saved-route ID
     * into an empty or partial draft:
     * - If [SavedUiState.draftStops] is empty and [SavedUiState.draftId] matches a route in [savedRoutes],
     *   rehydrates that full [SavedRoute] (including its track/path/trip) at zero Binder cost.
     * - Otherwise, clears `id` and `name` whenever the draft is empty or had an unpersisted hybrid track.
     */
    fun buildRestoredDraft(restored: SavedUiState, savedRoutes: List<SavedRoute>): RouteDraft {
        if (restored.draftStops.isEmpty()) {
            val saved = restored.draftId.takeIf { it.isNotBlank() }?.let { id ->
                savedRoutes.firstOrNull { it.id == id }
            }
            if (saved != null) {
                return RouteDraft(
                    id = saved.id,
                    name = saved.name,
                    stops = saved.stops,
                    track = saved.track,
                    snap = restored.draftSnap,
                    loop = restored.draftLoop,
                    speedKmh = restored.draftSpeedKmh,
                    path = saved.path,
                    snapped = restored.draftSnap && saved.toDraft().snapped,
                    suggested = saved.trip,
                    realistic = restored.draftRealistic,
                    linger = restored.draftLinger,
                )
            }
            return RouteDraft(
                snap = restored.draftSnap,
                loop = restored.draftLoop,
                speedKmh = restored.draftSpeedKmh,
                realistic = restored.draftRealistic,
                linger = restored.draftLinger,
            )
        }
        val keepIdentity = !restored.draftHasTrack
        val draft = RouteDraft(
            id = if (keepIdentity) restored.draftId else "",
            name = if (keepIdentity) restored.draftName else null,
            stops = restored.draftStops,
            snap = restored.draftSnap,
            loop = restored.draftLoop,
            speedKmh = restored.draftSpeedKmh,
            realistic = restored.draftRealistic,
            linger = restored.draftLinger,
        )
        // The way along roads was saved with the route. Offline it could not be found again.
        val saved = savedRoutes.firstOrNull { draft.id.isNotBlank() && it.id == draft.id }?.toDraft()?.takeIf { sameWay(it, draft) }
        return if (saved != null) {
            draft.copy(stops = saved.stops, path = saved.path, snapped = saved.snapped, suggested = saved.suggested)
        } else {
            draft.copy(path = if (draft.stops.size >= 2) straightPath(draft) else emptyList())
        }
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(raw: String?, fallback: E): E {
        if (raw == null) return fallback
        return enumValues<E>().firstOrNull { it.name == raw } ?: fallback
    }
}

internal enum class SharedUriKind { BACKUP_JSON, ROUTE_FILE, INSPECT_JSON }

private val GEOJSON_TYPE_REGEX = Regex(
    "\"type\"\\s*:\\s*\"(FeatureCollection|Feature|LineString|MultiLineString|Point|MultiPoint|GeometryCollection)\"",
)

/**
 * Classifies a shared or opened content URI:
 * - Explicit GPX/KML/GeoJSON files route straight to [SharedUriKind.ROUTE_FILE].
 * - Generic `.json` / `application/json` / opaque URIs return [SharedUriKind.INSPECT_JSON]
 *   so the caller peeks the first 2 KB off-main to distinguish Pinpoint backups from GeoJSON routes.
 */
internal fun classifySharedUri(uriString: String, mimeType: String?, displayName: String? = null): SharedUriKind {
    val cleanUri = uriString.substringBefore('?').substringBefore('#')
    val cleanName = displayName?.trim()
    if (mimeType?.contains("geo+json", ignoreCase = true) == true) return SharedUriKind.ROUTE_FILE
    if (cleanName?.endsWith(".geojson", ignoreCase = true) == true || cleanUri.endsWith(".geojson", ignoreCase = true)) {
        return SharedUriKind.ROUTE_FILE
    }
    if (mimeType != null && (
            mimeType.contains("gpx", ignoreCase = true) ||
                mimeType.contains("kml", ignoreCase = true) ||
                mimeType.contains("xml", ignoreCase = true)
            )
    ) {
        return SharedUriKind.ROUTE_FILE
    }
    if (cleanName?.endsWith(".gpx", ignoreCase = true) == true ||
        cleanName?.endsWith(".kml", ignoreCase = true) == true ||
        cleanUri.endsWith(".gpx", ignoreCase = true) ||
        cleanUri.endsWith(".kml", ignoreCase = true)
    ) {
        return SharedUriKind.ROUTE_FILE
    }
    if (mimeType?.contains("json", ignoreCase = true) == true ||
        cleanName?.endsWith(".json", ignoreCase = true) == true ||
        cleanUri.endsWith(".json", ignoreCase = true)
    ) {
        return SharedUriKind.INSPECT_JSON
    }
    return SharedUriKind.INSPECT_JSON
}

/** Decodes a small file-header buffer into text, honoring UTF-8, UTF-16LE, and UTF-16BE BOMs. */
internal fun decodePrefixBytes(bytes: ByteArray, length: Int = bytes.size): String {
    val n = length.coerceIn(0, bytes.size)
    if (n == 0) return ""
    if (n >= 2) {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        if (b0 == 0xFF && b1 == 0xFE) {
            val evenLen = (n - 2) and 1.inv()
            return if (evenLen > 0) String(bytes, 2, evenLen, Charsets.UTF_16LE) else ""
        }
        if (b0 == 0xFE && b1 == 0xFF) {
            val evenLen = (n - 2) and 1.inv()
            return if (evenLen > 0) String(bytes, 2, evenLen, Charsets.UTF_16BE) else ""
        }
    }
    val offset = if (n >= 3 &&
        (bytes[0].toInt() and 0xFF) == 0xEF &&
        (bytes[1].toInt() and 0xFF) == 0xBB &&
        (bytes[2].toInt() and 0xFF) == 0xBF
    ) 3 else 0
    return String(bytes, offset, n - offset, Charsets.UTF_8)
}

/**
 * Distinguishes Pinpoint backup JSON from GeoJSON or GPX/KML XML using the first 2 KB of a file.
 */
internal fun classifyJsonPrefix(head: String): SharedUriKind {
    val trimmed = head.removePrefix("\uFEFF").trimStart()
    if (trimmed.isEmpty()) return SharedUriKind.ROUTE_FILE
    if (trimmed.startsWith('<')) return SharedUriKind.ROUTE_FILE
    if (!trimmed.startsWith('{') && !trimmed.startsWith('[')) return SharedUriKind.ROUTE_FILE
    if (trimmed.contains("\"${PinpointBackup.FORMAT}\"")) return SharedUriKind.BACKUP_JSON
    if (GEOJSON_TYPE_REGEX.containsMatchIn(trimmed) ||
        trimmed.contains("\"features\"") ||
        trimmed.contains("\"coordinates\"")
    ) {
        return SharedUriKind.ROUTE_FILE
    }
    if (trimmed.contains("\"favorites\"") ||
        trimmed.contains("\"routines\"") ||
        trimmed.contains("\"settings\"") ||
        trimmed.contains("\"history\"")
    ) {
        return SharedUriKind.BACKUP_JSON
    }
    return if (trimmed.startsWith('[')) SharedUriKind.ROUTE_FILE else SharedUriKind.BACKUP_JSON
}

/** Rejects self-owned FileProvider authorities so external intents cannot loop back into internal cache files. */
internal fun isSelfFileProviderUri(authority: String?, packageName: String): Boolean =
    authority != null && authority.equals("$packageName.fileprovider", ignoreCase = true)

/** Filters local recent history for active search, deduplicating spots already shown under matching favorites. */
internal fun filterSearchRecent(
    history: List<HistoryEntry>,
    query: String,
    matchingFavorites: List<Place>,
    picking: Boolean,
): List<HistoryEntry> {
    if (query.isBlank() || history.isEmpty()) return emptyList()
    return LibraryFilter.filterHistory(history, query)
        .asSequence()
        .filter { !picking || it.route == null }
        .filter { entry ->
            entry.route != null || matchingFavorites.none { fav -> Geo.distance(fav.at, entry.at) <= 5.0 }
        }
        .take(8)
        .toList()
}

/** Reconciles an active map favorite tag filter against [favorites], clearing stale tags after delete/restore. */
internal fun reconcileMapFavoriteTag(favorites: List<Place>, activeTag: String?): String? {
    val current = activeTag ?: return null
    val reconciled = LibraryFilter.reconcileFilter(favorites, FavoriteTagFilter.Tag(current))
    return (reconciled as? FavoriteTagFilter.Tag)?.name
}

/** Parses direct coordinates, map URLs with coordinates, or prose containing embedded coordinates. */
/** Whether [draft] holds something drawn or changed by hand that is neither in [saved] nor how it was [opened]. */
internal fun isUnsaved(draft: RouteDraft, saved: List<SavedRoute>, opened: RouteDraft?): Boolean {
    fun same(stops: List<RoutePoint>, track: List<RoutePoint>) =
        samePlaces(stops, draft.stops) && samePlaces(track, draft.track)
    return !draft.isEmpty && !(opened != null && same(opened.stops, opened.track)) &&
        saved.none { it.id == draft.id && same(it.stops, it.track) }
}

/** Three letters are enough to look for while typing, and two in scripts that write a syllable or a word in each. */
internal fun isWorthSearching(text: String, submitted: Boolean): Boolean = when {
    submitted -> text.isNotEmpty()
    text.length >= 3 -> true
    else -> text.length == 2 && text.any { Character.UnicodeScript.of(it.code) in DENSE_SCRIPTS }
}

private val DENSE_SCRIPTS = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
)

internal fun parseTypedQuery(text: String): ParsedLocation? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    return CoordinateParser.parse(trimmed) ?: CoordinateParser.find(trimmed)
}

private val GEO_ZOOM_REGEX = Regex("""geo:[^\r\n]*?[?&]z=([+-]?\d+(?:\.\d+)?)(?=[&#\s]|$)""", RegexOption.IGNORE_CASE)

/** Extracts an optional `?z=<zoom>` parameter from a `geo:` URI, clamped to usable map zoom levels. */
internal fun extractGeoZoom(text: String): Double? {
    val raw = GEO_ZOOM_REGEX.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
    if (!raw.isFinite()) return null
    return raw.coerceIn(3.0, 19.0)
}

/**
 * Prefers `EXTRA_TEXT` over an attached preview thumbnail in `EXTRA_STREAM` for `ACTION_SEND`
 * shares carrying `text/plain` or image MIME types, without overriding real GPX/XML/JSON files.
 */
internal fun shouldPreferSharedText(mimeType: String?, hasStream: Boolean, text: String?): Boolean {
    if (!hasStream || text.isNullOrBlank()) return false
    val mime = mimeType?.trim()?.lowercase(Locale.ROOT) ?: return false
    return mime == "text/plain" || mime.startsWith("image/")
}
