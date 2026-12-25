package io.github.brunoalumn.pinpoint.ui

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.location.LocationCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.AndroidViewModel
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
import io.github.brunoalumn.pinpoint.data.HistoryEntry
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.data.OfflineRegion
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.PinpointBackup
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
import io.github.brunoalumn.pinpoint.net.RoutePlanner
import io.github.brunoalumn.pinpoint.net.SearchResult
import io.github.brunoalumn.pinpoint.net.Suggestion
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

enum class Screen { MAP, SEARCH, LIBRARY, ROUTINE, SETTINGS }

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
data class Pin(val at: LatLng, val name: String? = null)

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
    val playable: Boolean get() = path.size > 1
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

@Immutable
sealed interface SearchState {
    data object Idle : SearchState
    data object Loading : SearchState
    data object Offline : SearchState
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
    @Immutable
    data class Found(val options: List<Suggestion>) : DirectionsState
}

@Immutable
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val update: ReleaseUpdate) : UpdateState
    data class Downloading(val update: ReleaseUpdate, val downloaded: Long, val total: Long) : UpdateState
    data class ReadyToInstall(val update: ReleaseUpdate, val apk: File) : UpdateState
    data class Error(val message: String) : UpdateState
}

class Notice(val text: String, val action: String? = null, val onAction: () -> Unit = {})

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val graph = application.app
    val store = graph.store
    val session = graph.session
    val access = graph.access
    val tiles = graph.tiles
    private val controller = graph.controller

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

    var screen by mutableStateOf(Screen.MAP)
    var tab by mutableStateOf(PanelTab.PIN)
        private set
    var pin by mutableStateOf<Pin?>(null)
        private set
    var draft by mutableStateOf(RouteDraft())
        private set
    var planning by mutableStateOf(false)
        private set
    var selectedStop by mutableStateOf<Int?>(null)
        private set

    var routeOptionsOpen by mutableStateOf(false)
    var routeProfileOpen by mutableStateOf(false)
    var lingerOptionsOpen by mutableStateOf(false)
    var profileMetric by mutableStateOf(ProfileMetric.ELEVATION)
    var loadingElevation by mutableStateOf(false)
        private set
    var elevationFailed by mutableStateOf(false)
        private set
    /** Enriched elevation copy keyed by active playback route path identity, without mutating MockSession. */
    var activeRouteElevation by mutableStateOf<Pair<List<RoutePoint>, List<RoutePoint>>?>(null)
        private set

    /** Favorite currently open in the edit/tag dialog from the map or library. */
    var editingFavoriteId by mutableStateOf<String?>(null)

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

    var shelf by mutableStateOf(Shelf.FAVORITES)
    val runner = graph.runner

    /** The routine being put together. */
    var routine by mutableStateOf<Routine?>(null)

    var updateState by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set

    /** Parsed backup waiting for confirmation in the Restore dialog. */
    var pendingBackup by mutableStateOf<BackupDocument?>(null)
        private set
    var backupBusy by mutableStateOf(false)
        private set

    /** Controls the Map Layers & Offline Download bottom sheet (also reachable from Settings). */
    var layersSheetOpen by mutableStateOf(false)
    /** Optional tag filter restricting which saved favorite pins appear on the map (null = all). */
    var mapFavoriteTag by mutableStateOf<String?>(null)
    var offlineDetail by mutableStateOf(OfflineDetail.STREETS)
    var offlineDownload by mutableStateOf<OfflineDownloadProgress?>(null)
        private set
    var cacheStats by mutableStateOf(CacheStats.EMPTY)
        private set

    val notices = Channel<Notice>(Channel.BUFFERED)

    private var planJob: Job? = null
    private var elevationJob: Job? = null
    private var searchJob: Job? = null
    private var nameJob: Job? = null
    private var openJob: Job? = null
    private var directionsJob: Job? = null
    private var updateJob: Job? = null
    private var offlineJob: Job? = null
    private var locateJob: Job? = null
    private var locateCancel: CancellationSignal? = null
    private var pendingInstallApk: File? = null
    private val updatePrefs by lazy { graph.getSharedPreferences("pinpoint_updates", android.content.Context.MODE_PRIVATE) }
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

    /** Updates linger config live (persisted in Settings) and optionally reframes the map around an area zone. */
    fun updateLinger(next: LingerConfig, reframe: Boolean = false) {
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

    private fun say(text: String, action: String? = null, onAction: () -> Unit = {}) {
        notices.trySend(Notice(text, action, onAction))
    }

    // Lifecycle

    init {
        viewModelScope.launch {
            val first = real.fix.filterNotNull().first()
            if (homing && pin == null && !session.state.value.active) map.flyTo(first.at, 15.0)
            homing = false
        }
    }

    fun onStop() = real.stop()

    fun onResume() {
        access.refresh()
        real.start()
        if (joystickWaiting) {
            joystickWaiting = false
            if (access.canDrawOverlays()) toggleJoystick()
        }
        val waitingApk = pendingInstallApk
        if (waitingApk != null && waitingApk.exists() && graph.packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            try {
                AppUpdater.installApk(graph, waitingApk)
            } catch (_: Throwable) {
            }
        }
        maybeAutoCheckUpdates()
    }

    fun saveCamera() {
        val camera = map.camera
        store.updatePrefs { it.copy(camera = camera) }
    }

    fun onIntent(intent: Intent) {
        val file = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme == "content" }
        if (file != null) {
            val isJson = intent.type?.contains("json", ignoreCase = true) == true ||
                file.toString().endsWith(".json", ignoreCase = true)
            if (isJson) loadBackup(file) else importGpx(file)
            return
        }
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return
        openText(text)
    }

    /** Opens anything that points at a place: coordinates, a geo URI or a map link. */
    fun openText(text: String) {
        screen = Screen.MAP
        CoordinateParser.find(text)?.let { return show(it.label, it.latLng) }
        openJob?.cancel()
        opening = true
        openJob = viewModelScope.launch {
            try {
                val found = graph.shares.resolve(text)
                if (found != null) show(found.label, found.latLng) else say("No location found in that text")
            } catch (_: IOException) {
                say("Opening this link needs a connection", "Retry") { openText(text) }
            } finally {
                opening = false
            }
        }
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
        cancelScrub()
    }

    fun show(name: String?, at: LatLng) {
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
        map.flyTo(at, map.zoom.coerceAtLeast(15.0))
    }

    fun dropPinAt(at: LatLng) = dropPin(at, null)

    /** Selects a saved favorite tapped directly on the map without moving the camera unexpectedly. */
    fun selectFavoriteOnMap(place: Place) {
        following = false
        dropPin(place.at, place.name)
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

    private fun dropPin(at: LatLng, name: String?) {
        pin = Pin(at, name ?: store.favoriteAt(at)?.name)
        nameJob?.cancel()
        if (pin?.name == null) {
            nameJob = viewModelScope.launch {
                delay(300)
                val found = graph.geocoder.nameOf(at) ?: return@launch
                if (pin?.at == at) pin = Pin(at, found)
            }
        }
    }

    fun clearPin() {
        nameJob?.cancel()
        pin = null
    }

    /** With [linger], wanders around the building or custom area there instead of standing still. */
    fun teleport(name: String? = pin?.name, at: LatLng = target, linger: Boolean = false) {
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
        val existing = store.favoriteAt(at)
        if (existing != null) {
            removeFavorite(existing.id)
        } else {
            val name = pin?.name
            val saved = store.addFavorite(name ?: UNNAMED, at)
            say("Saved to favorites", "Add tags") { editingFavoriteId = saved.id }
            if (name == null) viewModelScope.launch {
                graph.geocoder.nameOf(at)?.let { found ->
                    if (store.library.value.favorites.any { it.id == saved.id && it.name == UNNAMED }) {
                        store.updateFavorite(saved.id, found, at)
                    }
                }
            }
        }
    }

    fun removeFavorite(id: String) {
        val index = store.library.value.favorites.indexOfFirst { it.id == id }
        val place = store.library.value.favorites.getOrNull(index) ?: return
        store.removeFavorite(id)
        say("Removed ${place.name}", "Undo") { store.restoreFavorite(place, index) }
    }

    // Following and finding

    fun onMapMoved() {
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
        val manager = graph.getSystemService(LocationManager::class.java)
        if (!LocationManagerCompat.isLocationEnabled(manager)) return say("Location is turned off on this phone")
        val providers = manager.getProviders(true)
        real.start()
        val recent = real.fix.value
        if (recent != null) centerOnReal()
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in providers -> LocationManager.FUSED_PROVIDER
            LocationManager.GPS_PROVIDER in providers -> LocationManager.GPS_PROVIDER
            else -> providers.firstOrNull { it != LocationManager.PASSIVE_PROVIDER }
        } ?: return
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
        LocationManagerCompat.getCurrentLocation(manager, provider, cancel, ContextCompat.getMainExecutor(graph)) { fix ->
            timeout.cancel()
            if (locateCancel === cancel) {
                locateCancel = null
                locating = false
            }
            if (fix != null && !LocationCompat.isMock(fix)) showMe(fix) else if (recent == null) say("No location fix yet. Try again outdoors.")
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

    private fun showMe(l: Location) {
        real.take(l)
        map.flyTo(LatLng(l.latitude, l.longitude), map.zoom.coerceAtLeast(15.0))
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
        selectedStop = null
        editDraft { it.copy(stops = it.stops.filterIndexed { i, _ -> i != index }) }
    }

    fun moveStop(index: Int, to: LatLng, done: Boolean) {
        val stops = draft.stops.toMutableList()
        if (index !in stops.indices) return
        stops[index] = to.toRoutePoint()
        draft = draft.copy(stops = stops)
        // Straight lines follow the finger; the router is only asked once it lifts.
        if (done) replan() else draft = draft.copy(path = draft.track + RoutePlanner.straight(legs(draft)).drop(if (draft.track.isEmpty()) 0 else 1), snapped = false)
    }

    fun undoStop() {
        val before = draft
        selectedStop = null
        if (before.stops.isNotEmpty()) editDraft { it.copy(stops = it.stops.dropLast(1)) } else clearRoute()
    }

    fun reverseRoute() {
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
        val before = draft
        if (before.isEmpty) return
        planJob?.cancel()
        elevationJob?.cancel()
        loadingElevation = false
        elevationFailed = false
        planning = false
        selectedStop = null
        routeProfileOpen = false
        cancelScrub()
        draft = RouteDraft(snap = before.snap, loop = before.loop, speedKmh = before.speedKmh, linger = before.linger)
        say("Route cleared", "Undo") { draft = before }
    }

    fun setLingerOnArrival(on: Boolean) {
        if (routeActive) session.setLingerOnArrival(on)
        draft = draft.copy(linger = on)
    }

    fun setRealistic(on: Boolean) {
        if (routeActive) session.setRealistic(on)
        draft = draft.copy(realistic = on)
    }

    fun setSnap(on: Boolean) = editDraft { it.copy(snap = on) }

    fun setLoop(loop: LoopMode) {
        if (routeActive) session.setLoop(loop)
        val needsPlan = (loop == LoopMode.LOOP) != (draft.loop == LoopMode.LOOP)
        draft = draft.copy(loop = loop)
        if (needsPlan && !routeActive) replan()
    }

    fun setSpeed(kmh: Double) {
        if (routeActive) session.setRouteSpeed(kmh)
        val before = draft.profile
        draft = draft.copy(speedKmh = kmh)
        if (!routeActive && draft.snap && draft.profile != before) replan()
    }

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
        if (loadingElevation && !force) return
        elevationJob?.cancel()
        loadingElevation = true
        elevationFailed = false
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val enriched = graph.elevation.enrichPath(targetPath)
                if (enriched == null) {
                    elevationFailed = true
                } else if (activePath != null) {
                    if (session.state.value.route?.route?.path === activePath) {
                        activeRouteElevation = activePath to enriched
                    }
                } else if (!routeActive && draft.path === targetPath) {
                    draft = draft.copy(path = enriched)
                }
            } finally {
                if (elevationJob === job) loadingElevation = false
            }
        }
        elevationJob = job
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
        draft = change(draft)
        replan()
    }

    /** The stops the planner has to connect, including the way back when looping. */
    private fun legs(d: RouteDraft): List<RoutePoint> {
        val open = listOfNotNull(d.track.lastOrNull()) + d.stops
        val start = d.track.firstOrNull() ?: d.stops.firstOrNull() ?: return open
        val closes = d.loop == LoopMode.LOOP && d.track.size + d.stops.size > 1 &&
            Geo.distance(open.last().latLng, start.latLng) > 1
        return if (closes) open + start else open
    }

    private fun replan() {
        planJob?.cancel()
        elevationJob?.cancel()
        loadingElevation = false
        elevationFailed = false
        planning = false
        val d = draft
        val legs = legs(d)
        // The first leg starts on the track's last point, which is already in the line.
        val skip = if (d.track.isEmpty()) 0 else 1
        draft = d.copy(path = d.track + RoutePlanner.straight(legs).drop(skip), snapped = false)
        if (!d.snap || legs.size < 2) {
            if (routeProfileOpen && profileMetric == ProfileMetric.ELEVATION) fetchElevationIfNeeded()
            return
        }
        planning = true
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                delay(250)
                val planned = graph.planner.plan(legs, d.profile, snap = true)
                val cur = draft
                if (cur.stops == d.stops && cur.track == d.track && cur.loop == d.loop && cur.snap == d.snap) {
                    draft = cur.copy(path = cur.track + planned.points.drop(skip), snapped = planned.snapped)
                    if (routeProfileOpen && profileMetric == ProfileMetric.ELEVATION) fetchElevationIfNeeded()
                }
            } finally {
                if (planJob === job) planning = false
            }
        }
        planJob = job
    }

    fun play() {
        val route = draft.toRoute(draft.name ?: suggestedName())
        if (!controller.playRoute(route)) return say("Choose Pinpoint as the mock location app first")
        clearPin()
        map.flyTo(route.path.first().latLng, map.zoom.coerceAtLeast(15.0))
        following = true
    }

    fun suggestedName(): String = "Route, ${Format.distance(draft.meters, settings.units)}"

    fun saveRoute(name: String) {
        val saved = store.saveRoute(draft.toRoute(name))
        draft = draft.copy(id = saved.id, name = saved.name)
        say("Route saved")
    }

    /** Loads a saved route onto the map, ready to play or change. */
    fun openRoute(route: SavedRoute, play: Boolean = false) {
        // Going from one route straight to the next must not let the real location through.
        if (routeActive && !play) session.stop()
        planJob?.cancel()
        elevationJob?.cancel()
        loadingElevation = false
        elevationFailed = false
        planning = false
        screen = Screen.MAP
        choose(PanelTab.ROUTE)
        following = false
        draft = RouteDraft(
            route.id, route.name, route.stops, route.track, route.snap, route.loop, route.speedKmh, route.path,
            snapped = route.snap && route.stops.size > 1, suggested = route.trip, realistic = route.realistic, linger = route.linger,
        )
        if (play) play() else map.fit(route.path.map { it.latLng })
    }

    fun removeRoute(id: String) {
        val index = store.library.value.routes.indexOfFirst { it.id == id }
        val route = store.library.value.routes.getOrNull(index) ?: return
        store.removeRoute(id)
        say("Removed ${route.name}", "Undo") { store.restoreRoute(route, index) }
    }

    fun openHistory(entry: HistoryEntry) = entry.route?.let { openRoute(it.copy(id = "")) } ?: show(entry.name, entry.at)

    fun replay(entry: HistoryEntry) =
        entry.route?.let { openRoute(it.copy(id = ""), play = true) } ?: teleportTo(entry.name, entry.at)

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
        if (resolved != waypoints) {
            placeWaypoints(resolved)
            val dest = resolved.lastOrNull()
            if (dest != null && dest.name == null) nameWaypoint(dest.at)
        }
    }

    fun closeDirections() {
        directionsOpen = false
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
            MapBackStep.CLOSE_LINGER_OPTIONS -> lingerOptionsOpen = false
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
        if (end.name == null) nameWaypoint(at)
    }

    private fun setWaypoint(index: Int, end: Endpoint) {
        directionsOpen = true
        placeWaypoints(DirectionsStops.setAt(waypoints, index, end))
        if (end.name == null) nameWaypoint(end.at)
    }

    private fun nameWaypoint(at: LatLng) {
        viewModelScope.launch {
            delay(200)
            val found = graph.geocoder.nameOf(at) ?: return@launch
            waypoints = DirectionsStops.nameMatching(waypoints, at, found)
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
        findDirections()
    }

    fun travelBy(mode: DirectionsMode) {
        directionsMode = mode
        findDirections()
    }

    fun findDirections() {
        directionsJob?.cancel()
        chosen = 0
        val mode = directionsMode
        val coords = DirectionsStops.readyCoords(waypoints)
        if (coords == null) {
            directions = DirectionsState.Idle
            return
        }
        val cacheKey = coords to mode
        if (mode != DirectionsMode.TRANSIT) {
            answered[cacheKey]?.let { return showDirections(it) }
        }
        directions = DirectionsState.Loading
        directionsJob = viewModelScope.launch {
            try {
                val found = graph.directions.suggest(coords, mode)
                // Departures go stale, so public transport is asked for afresh each time.
                if (mode != DirectionsMode.TRANSIT) answered[cacheKey] = found
                showDirections(found)
            } catch (_: IOException) {
                directions = DirectionsState.Offline
            }
        }
    }

    private fun showDirections(found: List<Suggestion>) {
        directions = DirectionsState.Found(found)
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
        routine = existing ?: Routine()
        screen = Screen.ROUTINE
    }

    fun applyRoutineTemplate(template: RoutineTemplate) {
        val draft = RoutineTemplates.instantiate(template, store.library.value.favorites)
        routine = draft.routine
        screen = Screen.ROUTINE
        if (draft.matchedPlaces.isNotEmpty()) {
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
            routine = routine?.let { r -> r.copy(steps = r.steps.map { if (it.place == place) it.copy(place = place.copy(name = found)) else it }) }
        }
    }

    fun saveRoutine() {
        val r = routine ?: return
        if (!r.isReady) return
        store.saveRoutine(r.copy(name = r.name.ifBlank { r.steps.joinToString(", ") { it.name } }))
        shelf = Shelf.ROUTINES
        screen = Screen.LIBRARY
    }

    fun removeRoutine(id: String) {
        val index = store.library.value.routines.indexOfFirst { it.id == id }
        val removed = store.library.value.routines.getOrNull(index) ?: return
        if (runner.status.value?.routine?.id == id) runner.cancel()
        store.removeRoutine(id)
        say("Removed ${removed.name}", "Undo") { store.restoreRoutine(removed, index) }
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

    fun importGpx(uri: Uri) = viewModelScope.launch {
        try {
            val doc = withContext(Dispatchers.IO) {
                graph.contentResolver.openInputStream(uri)?.use(GpxCodec::parse) ?: throw IOException()
            }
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
            )
            if (RouteProfileBuilder.hasElevation(doc.path)) {
                profileMetric = ProfileMetric.ELEVATION
                routeProfileOpen = true
            }
            say("Imported ${doc.path.size} points")
        } catch (e: GpxException) {
            say(e.message ?: "This file is not valid GPX.")
        } catch (_: IOException) {
            say("This file could not be read")
        } catch (_: SecurityException) {
            say("This file could not be read")
        }
    }

    fun exportGpx(uri: Uri, route: SavedRoute) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) {
                graph.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(GpxCodec.write(route.name, route.path, route.stops).toByteArray())
                } ?: throw IOException()
            }
            say("Exported ${route.name}")
        } catch (_: IOException) {
            say("The file could not be saved")
        } catch (_: SecurityException) {
            say("The file could not be saved")
        }
    }

    // Backup & Restore

    fun exportBackup(uri: Uri, selection: BackupSelection) = viewModelScope.launch {
        if (backupBusy) return@launch
        backupBusy = true
        try {
            val doc = PinpointBackup.create(
                library = store.library.value,
                settings = settings,
                appVersion = BuildConfig.VERSION_NAME,
                selection = selection,
            )
            val encoded = PinpointBackup.encode(doc)
            withContext(Dispatchers.IO) {
                graph.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(encoded.toByteArray(Charsets.UTF_8))
                } ?: throw IOException()
            }
            say("Backup exported (${PinpointBackup.documentSummary(doc)})")
        } catch (_: IOException) {
            say("The backup file could not be saved")
        } catch (_: SecurityException) {
            say("The backup file could not be saved")
        } finally {
            backupBusy = false
        }
    }

    fun loadBackup(uri: Uri) = viewModelScope.launch {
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
        val (plan, snapshot) = store.applyBackup(doc, selection, mode)
        val activeRoutineId = runner.status.value?.routine?.id
        if (activeRoutineId != null && plan.library.routines.none { it.id == activeRoutineId }) {
            runner.cancel()
        }
        if (plan.hasChanges) {
            say(plan.appliedNotice(), "Undo") {
                store.restoreSnapshot(snapshot)
                say("Restore undone")
            }
        } else {
            say(plan.appliedNotice())
        }
    }

    // Search

    fun onQuery(text: String) {
        query = text
        searchJob?.cancel()
        val trimmed = text.trim()
        typedLocation = CoordinateParser.parse(trimmed)
        if (typedLocation != null || trimmed.length < 3 || CoordinateParser.firstUrl(trimmed) != null) {
            search = SearchState.Idle
            return
        }
        search = SearchState.Loading
        searchJob = viewModelScope.launch {
            delay(350)
            search = try {
                SearchState.Found(graph.geocoder.search(trimmed))
            } catch (_: IOException) {
                SearchState.Offline
            }
        }
    }

    fun retrySearch() = onQuery(query)

    fun mapCacheBytes(): Long = graph.tileCache.sizeBytes

    fun refreshCacheStats() {
        viewModelScope.launch {
            cacheStats = withContext(Dispatchers.IO) { graph.tileCache.stats() }
        }
    }

    fun updateMapCacheLimit(limitMb: Int) {
        val clamped = OfflineMapCache.clampCacheLimitMb(limitMb)
        updateSettings { it.copy(mapCacheLimitMb = clamped) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { graph.tileCache.setMaxBytes(OfflineMapCache.limitBytes(clamped)) }
            cacheStats = withContext(Dispatchers.IO) { graph.tileCache.stats() }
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

    fun startOfflineDownload(layer: MapLayer, detail: OfflineDetail) {
        if (offlineJob?.isActive == true) return
        val bounds = map.visibleBounds() ?: return
        offlineJob = viewModelScope.launch {
            val plan = withContext(Dispatchers.IO) {
                OfflineRegionPlanner.plan(bounds, layer, detail, graph.tileCache)
            }
            if (plan.exceedsLimit) {
                say("Zoom in closer or choose Overview (${plan.totalTiles} tiles)")
                return@launch
            }
            if (plan.tiles.isEmpty()) return@launch
            val fallbackName = Format.coordinates(bounds.center, digits = 3)
            val initialName = store.favoriteAt(bounds.center)?.name ?: fallbackName
            val resolvedNameJob = viewModelScope.launch {
                val geoName = try {
                    graph.geocoder.nameOf(bounds.center)
                } catch (_: Exception) {
                    null
                }
                if (!geoName.isNullOrBlank()) {
                    offlineDownload = offlineDownload?.copy(regionName = geoName)
                }
            }
            try {
                val result = graph.offlineDownloader.download(plan, initialName) { progress ->
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        val liveName = offlineDownload?.regionName?.takeIf { it.isNotBlank() } ?: progress.regionName
                        offlineDownload = progress.copy(regionName = liveName)
                    }
                }
                resolvedNameJob.join()
                val finalName = offlineDownload?.regionName?.takeIf { it.isNotBlank() } ?: initialName
                tiles.onDiskUpdated()
                val (updatedStats, regionBytes) = withContext(Dispatchers.IO) {
                    graph.tileCache.stats() to graph.tileCache.bytesOf(plan.tiles.map { it.path })
                }
                cacheStats = updatedStats
                if (result.offlineAbort) {
                    say("Offline — could not download tiles")
                } else if (result.downloaded > 0 || result.skipped > 0) {
                    val savedBytes = regionBytes.takeIf { it > 0L } ?: result.bytesDownloaded
                    recordOfflineRegion(
                        OfflineRegion(
                            id = java.util.UUID.randomUUID().toString(),
                            name = finalName,
                            layer = layer,
                            detail = detail,
                            bounds = bounds,
                            minZoom = plan.minZoom,
                            maxZoom = plan.maxZoom,
                            tileCount = plan.totalTiles,
                            bytes = savedBytes,
                            savedAt = System.currentTimeMillis(),
                        ),
                    )
                    when {
                        result.downloaded == 0 && result.failed == 0 ->
                            say("$finalName is already saved offline")
                        result.failed > 0 ->
                            say("Saved ${result.downloaded} tiles for $finalName (${result.failed} skipped)")
                        else ->
                            say("Saved $finalName offline (${Format.bytes(result.bytesDownloaded)})")
                    }
                } else {
                    say("No tiles could be downloaded")
                }
            } catch (_: CancellationException) {
                tiles.onDiskUpdated()
                refreshCacheStats()
                say("Offline download cancelled")
            } finally {
                resolvedNameJob.cancel()
                offlineDownload = null
            }
        }
    }

    fun cancelOfflineDownload() {
        offlineJob?.cancel()
    }

    private fun recordOfflineRegion(region: OfflineRegion) {
        val bucket = OfflineMapCache.bucketFor(region.layer)
        store.updatePrefs { prefs ->
            // Replace any earlier saved region covering almost the same spot & layer bucket.
            val kept = prefs.offlineRegions.filterNot { existing ->
                OfflineMapCache.bucketFor(existing.layer) == bucket &&
                    Geo.distance(existing.bounds.center, region.bounds.center) < 350.0 &&
                    kotlin.math.abs(existing.bounds.zoom - region.bounds.zoom) < 1.2
            }
            prefs.copy(offlineRegions = (listOf(region) + kept).take(OfflineMapCache.MAX_SAVED_REGIONS))
        }
    }

    fun focusOfflineRegion(region: OfflineRegion) {
        screen = Screen.MAP
        directionsOpen = false
        following = false
        if (region.layer == MapLayer.SATELLITE || region.layer == MapLayer.TERRAIN) {
            updateSettings { it.copy(layer = region.layer) }
        }
        map.flyTo(region.bounds.center, region.bounds.zoom)
    }

    fun deleteOfflineRegion(id: String) {
        val regions = store.prefs.value.offlineRegions
        val target = regions.firstOrNull { it.id == id } ?: return
        val remaining = regions.filterNot { it.id == id }
        store.updatePrefs { it.copy(offlineRegions = remaining) }
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                val unique = OfflineRegionPlanner.uniqueTilePaths(target, remaining)
                graph.tileCache.remove(unique)
            }
            tiles.clearCache()
            cacheStats = withContext(Dispatchers.IO) { graph.tileCache.stats() }
            say(if (removed > 0) "Removed ${target.name} ($removed tiles freed)" else "Removed ${target.name}")
        }
    }

    suspend fun clearCacheBucket(bucket: CacheBucket) {
        if (offlineJob?.isActive == true && offlineDownload?.let { OfflineMapCache.bucketFor(it.layer) == bucket } == true) {
            offlineJob?.cancel()
        }
        withContext(Dispatchers.IO) { graph.tileCache.clearPrefixes(bucket.prefixes) }
        if (bucket == CacheBucket.ELEVATION) graph.elevation.clearMemory()
        if (bucket.layers.isNotEmpty()) {
            store.updatePrefs { prefs ->
                prefs.copy(offlineRegions = prefs.offlineRegions.filterNot { it.layer in bucket.layers })
            }
        }
        tiles.clearCache()
        cacheStats = withContext(Dispatchers.IO) { graph.tileCache.stats() }
        say("${bucket.label} cache cleared")
    }

    suspend fun clearMapCache() {
        offlineJob?.cancel()
        withContext(Dispatchers.IO) { graph.tileCache.clear() }
        graph.elevation.clearMemory()
        store.updatePrefs { it.copy(offlineRegions = emptyList()) }
        tiles.clearCache()
        cacheStats = CacheStats.EMPTY
        say("Map cache cleared")
    }

    // Updates

    private fun maybeAutoCheckUpdates() {
        if (!settings.autoCheckUpdates) return
        if (updateJob?.isActive == true) return
        if (updateState !is UpdateState.Idle) return
        val last = updatePrefs.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        if (System.currentTimeMillis() - last < AppUpdater.AUTO_CHECK_INTERVAL_MS) return
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (updateJob?.isActive == true) return
        updateState = UpdateState.Checking
        updateJob = viewModelScope.launch {
            try {
                val found = AppUpdater.fetchLatest()
                updatePrefs.edit { putLong(KEY_LAST_UPDATE_CHECK, System.currentTimeMillis()) }
                if (found != null) {
                    updateState = UpdateState.Available(found)
                    if (!manual) {
                        say("Pinpoint ${found.version} is available", "Update") {
                            screen = Screen.SETTINGS
                        }
                    }
                } else {
                    updateState = UpdateState.UpToDate
                    if (manual) say("Pinpoint is up to date")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateState = if (manual) UpdateState.Error("Could not reach GitHub") else UpdateState.Idle
            }
        }
    }

    fun downloadAndInstallUpdate(update: ReleaseUpdate) {
        if (updateJob?.isActive == true) return
        updateState = UpdateState.Downloading(update, 0L, update.apkSize)
        updateJob = viewModelScope.launch {
            try {
                val apk = AppUpdater.downloadApk(graph, update) { done, total ->
                    updateState = UpdateState.Downloading(update, done, total)
                }
                updateState = UpdateState.ReadyToInstall(update, apk)
                installDownloadedApk(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateState = UpdateState.Error("Download failed")
                say("Could not download the update")
            }
        }
    }

    fun installDownloadedApk(apk: File) {
        if (!apk.exists()) {
            updateState = UpdateState.Idle
            checkForUpdates(manual = true)
            return
        }
        try {
            val started = AppUpdater.installApk(graph, apk)
            if (!started) {
                pendingInstallApk = apk
                say("Allow Pinpoint to install updates, then return")
            }
        } catch (_: Throwable) {
            say("Could not open Android's installer")
        }
    }

    private companion object {
        const val UNNAMED = "Dropped pin"
        const val KEY_LAST_UPDATE_CHECK = "last_check_ms"
    }
}
