package io.github.brunoalumn.pinpoint.mock

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.JoystickPhysics
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Linger
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RouteFix
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.core.RouteSimulator
import io.github.brunoalumn.pinpoint.core.Timeline
import io.github.brunoalumn.pinpoint.data.JoystickSpeedPresets
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.SavedRoute
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.cos
import kotlin.math.sin

enum class RunState { IDLE, RUNNING, PAUSED }

enum class MoveMode { PINNED, ROUTE, JOYSTICK, LINGER }

enum class BuildingLookupState { IDLE, SEARCHING, FOUND, NOT_FOUND, OFFLINE }

@Immutable
data class RouteStatus(
    val route: SavedRoute,
    val travelled: Double,
    val remaining: Double,
    val lap: Int,
    val playing: Boolean,
    val finished: Boolean,
    val etaSeconds: Double = 0.0,
    val activity: String? = null,
)

@Immutable
data class JoystickState(
    val visible: Boolean = false,
    val speedKmh: Double = Pace.WALK.kmh,
    val cruise: Boolean = false,
)

@Immutable
data class MockState(
    val run: RunState = RunState.IDLE,
    val mode: MoveMode = MoveMode.PINNED,
    val name: String = "",
    val position: LatLng? = null,
    val bearing: Double = 0.0,
    val speedMps: Double = 0.0,
    val route: RouteStatus? = null,
    val joystick: JoystickState = JoystickState(),
    /** The spot a pin was set at. */
    val origin: LatLng? = null,
    /** Where to linger once the service has looked up the building there. */
    val lingerAt: LatLng? = null,
    /** The building being lingered in, if there is one. */
    val building: Building? = null,
    /** Linger preferences active for this session (building vs custom area radius & pace). */
    val lingerConfig: LingerConfig = LingerConfig(),
    /** Active circular wander radius in metres while lingering in Area mode; null in Building mode. */
    val lingerRadiusM: Double? = null,
    /** True while lingering outside the active building or shrunk area circle and walking back inside. */
    val lingerReturning: Boolean = false,
    /** Outcome of the Overpass building outline lookup in Building linger mode. */
    val buildingLookup: BuildingLookupState = BuildingLookupState.IDLE,
) {
    val active: Boolean get() = run != RunState.IDLE

    /**
     * Whether other apps should be getting the mock position. Pausing a pin hands the real
     * location back; pausing a route holds still where it stopped.
     */
    val injecting: Boolean get() = run == RunState.RUNNING || (run == RunState.PAUSED && mode == MoveMode.ROUTE)

    val modeLabel: String
        get() = when {
            run == RunState.PAUSED -> "Paused"
            mode == MoveMode.JOYSTICK -> "Joystick"
            mode == MoveMode.LINGER -> when {
                lingerRadiusM != null -> "Wandering area"
                building != null -> "Lingering inside"
                lingerAt != null || buildingLookup == BuildingLookupState.SEARCHING -> "Finding building"
                else -> "Lingering nearby"
            }
            lingerAt != null -> "Finding building"
            mode == MoveMode.ROUTE && route?.finished == true -> "Arrived"
            mode == MoveMode.ROUTE && route?.activity != null -> route.activity
            mode == MoveMode.ROUTE -> when (Pace.nearest(route?.route?.speedKmh ?: 0.0)) {
                Pace.WALK -> "Walking"
                Pace.JOG -> "Jogging"
                Pace.CYCLE -> "Cycling"
                Pace.DRIVE -> "Driving"
            }
            else -> "Pinned"
        }
}

/** One simulated instant, before jitter. */
data class MockFix(val position: LatLng, val bearing: Double, val speedMps: Double, val elevation: Double?, val indoors: Boolean = false)

/**
 * What is being mocked right now. The screen, notification, tile and joystick all act on this
 * one object, and the service asks it where to be on each tick. It has no Android dependencies.
 */
class MockSession {
    private val _state = MutableStateFlow(MockState())
    val state: StateFlow<MockState> = _state.asStateFlow()

    /** Signals the service that waiting for the next tick would feel slow. */
    val wake = Channel<Unit>(Channel.CONFLATED)

    private val physics = JoystickPhysics()
    private var simulator: RouteSimulator? = null
    private var stickHeld = false
    /** Set when moving has just begun, so that the time spent still before it does not count towards it. */
    private var justSetOff = false
    private var lingering: Linger? = null
    /** Monotonic counter invalidated whenever a building lookup is replaced, cancelled, or paused. */
    @Volatile private var lookupGeneration: Long = 0L
    /** Caches the last answered building lookup at an anchor so Building <-> Area toggles are instant & offline-safe. */
    private var cachedBuilding: Pair<LatLng, Building?>? = null

    /** Token identifying the current building-lookup epoch so stale Overpass replies are discarded. */
    fun buildingLookupToken(): Long = lookupGeneration

    /** Re-arms an Overpass building lookup after an offline failure when connectivity returns. */
    @Synchronized
    fun retryOfflineBuildingLookup(): Boolean {
        val now = _state.value
        if (now.run != RunState.RUNNING || now.lingerConfig.mode != LingerMode.BUILDING) return false
        if (now.buildingLookup != BuildingLookupState.OFFLINE || now.lingerRadiusM != null) return false
        val anchor = now.origin ?: now.lingerAt ?: now.position ?: return false
        lookupGeneration++
        publish {
            it.copy(
                lingerAt = anchor,
                buildingLookup = BuildingLookupState.SEARCHING,
            )
        }
        return true
    }

    /** Drops the active route but stays mocked where it had got to. False if the real location is in use already. */
    @Synchronized
    fun holdHere(): Boolean {
        val now = _state.value
        val at = now.position
        if (now.route == null || !now.injecting || at == null) return false
        teleport(now.name, at, lingerConfig = now.lingerConfig)
        return true
    }

    /**
     * With [linger], starts area wandering right away or asks the service for the building outline. A visible
     * joystick is ready to steer from there if [byHand]; a routine only gives way once the stick is moved.
     */
    @Synchronized
    fun teleport(
        name: String,
        at: LatLng,
        linger: Boolean = false,
        lingerConfig: LingerConfig = LingerConfig(),
        byHand: Boolean = true,
    ) {
        if (!Geo.isValid(at.lat, at.lng)) return
        val clean = lingerConfig.sanitized()
        lookupGeneration++
        if (cachedBuilding?.first != at) cachedBuilding = null
        simulator = null
        stickHeld = false
        physics.halt()
        if (linger && clean.mode == LingerMode.AREA) {
            val active = Linger(
                building = null,
                from = at,
                areaRadiusM = clean.radiusM,
                paceProfile = clean.pace,
                center = at,
            )
            lingering = active
            publish {
                it.copy(
                    run = RunState.RUNNING,
                    mode = MoveMode.LINGER,
                    name = name,
                    position = at,
                    bearing = active.bearing,
                    speedMps = active.speedMps,
                    route = null,
                    joystick = it.joystick.copy(cruise = false),
                    origin = at,
                    lingerAt = null,
                    building = null,
                    lingerConfig = clean,
                    lingerRadiusM = clean.radiusM,
                    lingerReturning = active.returning,
                    buildingLookup = BuildingLookupState.IDLE,
                )
            }
            return
        }
        val cached = if (linger) cachedBuilding?.takeIf { it.first == at } else null
        if (linger && cached != null) {
            val b = cached.second
            val active = Linger(b, from = at, paceProfile = clean.pace, center = at)
            lingering = active
            publish {
                it.copy(
                    run = RunState.RUNNING,
                    mode = MoveMode.LINGER,
                    name = name,
                    position = at,
                    bearing = active.bearing,
                    speedMps = active.speedMps,
                    route = null,
                    joystick = it.joystick.copy(cruise = false),
                    origin = at,
                    lingerAt = null,
                    building = b,
                    lingerConfig = clean,
                    lingerRadiusM = null,
                    lingerReturning = active.returning,
                    buildingLookup = if (b != null) BuildingLookupState.FOUND else BuildingLookupState.NOT_FOUND,
                )
            }
            return
        }
        lingering = null
        publish {
            it.copy(
                run = RunState.RUNNING,
                mode = if (byHand && it.joystick.visible) MoveMode.JOYSTICK else MoveMode.PINNED,
                name = name,
                position = at,
                speedMps = 0.0,
                route = null,
                joystick = it.joystick.copy(cruise = false),
                origin = at,
                lingerAt = at.takeIf { linger },
                building = null,
                lingerConfig = clean,
                lingerRadiusM = null,
                lingerReturning = false,
                buildingLookup = if (linger) BuildingLookupState.SEARCHING else BuildingLookupState.IDLE,
            )
        }
    }

    /**
     * Starts wandering around [building], or around the spot itself if there is none. Someone
     * already wandering around the spot goes inside when the building turns up later.
     *
     * When [expectedToken] is supplied, replies from superseded lookup generations (e.g. after
     * Building -> Area -> Building, Pause, Stop, Teleport, or Route start) are strictly discarded.
     */
    @Synchronized
    fun linger(at: LatLng, building: Building?, answered: Boolean = true, expectedToken: Long? = null) {
        if (expectedToken != null && expectedToken != lookupGeneration) return
        val now = _state.value
        val from = now.position
        if (now.run != RunState.RUNNING) return
        if (now.lingerConfig.mode != LingerMode.BUILDING) return
        if (now.lingerRadiusM != null) return
        val late = now.mode == MoveMode.LINGER &&
            now.origin == at &&
            now.building == null &&
            (building != null || answered)
        if (from == null || (now.lingerAt != at && !late)) return
        if (answered) cachedBuilding = at to building
        val lookupState = when {
            building != null -> BuildingLookupState.FOUND
            answered -> BuildingLookupState.NOT_FOUND
            else -> BuildingLookupState.OFFLINE
        }
        simulator = null
        physics.halt()
        val existing = lingering
        val active = if (existing != null && now.mode == MoveMode.LINGER && now.origin == at) {
            existing.reconfigure(building = building, areaRadiusM = null, paceProfile = now.lingerConfig.pace, center = at)
            existing
        } else {
            Linger(building, from, paceProfile = now.lingerConfig.pace, center = at)
        }
        lingering = active
        publish {
            it.copy(
                mode = MoveMode.LINGER,
                name = it.route?.let { r -> r.route.path.lastOrNull()?.name ?: building?.name ?: r.route.name } ?: it.name,
                bearing = active.bearing,
                speedMps = active.speedMps,
                route = null,
                joystick = it.joystick.copy(cruise = false),
                origin = at,
                lingerAt = null,
                building = building,
                lingerRadiusM = null,
                lingerReturning = active.returning,
                buildingLookup = lookupState,
            )
        }
    }

    /** Updates linger mode, area radius, or pace live without interrupting an active session or losing momentum. */
    @Synchronized
    fun updateLinger(config: LingerConfig) {
        val clean = config.sanitized()
        val now = _state.value
        if (!now.active) {
            _state.value = now.copy(lingerConfig = clean)
            return
        }
        if (now.run == RunState.PAUSED && now.mode == MoveMode.ROUTE) {
            // Wandering would give the real location back while paused. Resuming picks the new settings up.
            if (now.lingerAt != null) lookupGeneration++
            _state.value = now.copy(lingerConfig = clean, lingerAt = null, buildingLookup = BuildingLookupState.IDLE)
            return
        }
        val inLinger = now.mode == MoveMode.LINGER || now.lingerAt != null
        if (!inLinger) {
            _state.value = now.copy(lingerConfig = clean)
            return
        }
        val anchor = now.origin ?: now.lingerAt ?: now.position ?: return
        val from = now.position ?: anchor
        if (clean.mode == LingerMode.AREA) {
            lookupGeneration++
            simulator = null
            physics.halt()
            val existing = lingering
            val active = if (existing != null && now.mode == MoveMode.LINGER && now.origin == anchor) {
                existing.reconfigure(building = null, areaRadiusM = clean.radiusM, paceProfile = clean.pace, center = anchor)
                existing
            } else {
                Linger(
                    building = null,
                    from = from,
                    areaRadiusM = clean.radiusM,
                    paceProfile = clean.pace,
                    center = anchor,
                )
            }
            lingering = active
            publish {
                it.copy(
                    mode = MoveMode.LINGER,
                    name = it.route?.let { r -> r.route.path.lastOrNull()?.name ?: r.route.name } ?: it.name,
                    bearing = active.bearing,
                    speedMps = if (it.run == RunState.PAUSED) 0.0 else active.speedMps,
                    route = null,
                    joystick = it.joystick.copy(cruise = false),
                    origin = anchor,
                    lingerAt = null,
                    building = null,
                    lingerConfig = clean,
                    lingerRadiusM = clean.radiusM,
                    lingerReturning = active.returning,
                    buildingLookup = BuildingLookupState.IDLE,
                )
            }
            return
        }
        // Switching to or adjusting Building mode.
        val cached = cachedBuilding?.takeIf { it.first == anchor } ?: now.building?.let { anchor to it }
        if (cached != null) {
            lookupGeneration++
            simulator = null
            physics.halt()
            val b = cached.second
            val existing = lingering
            val active = if (existing != null && now.mode == MoveMode.LINGER && now.origin == anchor) {
                existing.reconfigure(building = b, areaRadiusM = null, paceProfile = clean.pace, center = anchor)
                existing
            } else {
                Linger(b, from = from, paceProfile = clean.pace, center = anchor)
            }
            lingering = active
            publish {
                it.copy(
                    mode = MoveMode.LINGER,
                    name = it.route?.let { r -> r.route.path.lastOrNull()?.name ?: b?.name ?: r.route.name } ?: it.name,
                    bearing = active.bearing,
                    speedMps = if (it.run == RunState.PAUSED) 0.0 else active.speedMps,
                    route = null,
                    joystick = it.joystick.copy(cruise = false),
                    origin = anchor,
                    lingerAt = null,
                    building = b,
                    lingerConfig = clean,
                    lingerRadiusM = null,
                    lingerReturning = active.returning,
                    buildingLookup = if (b != null) BuildingLookupState.FOUND else BuildingLookupState.NOT_FOUND,
                )
            }
            return
        }
        // Uncached Building lookup: stay smoothly in MoveMode.LINGER (open nearby wander) while Overpass fetches.
        // Preserve the in-flight lookup generation if we are only adjusting pace/radius while already searching this exact anchor.
        val continuingSameLookup = now.lingerConfig.mode == LingerMode.BUILDING && now.lingerAt == anchor
        if (!continuingSameLookup) lookupGeneration++
        simulator = null
        physics.halt()
        val existing = lingering
        val active = if (existing != null && now.mode == MoveMode.LINGER && now.origin == anchor) {
            existing.reconfigure(building = null, areaRadiusM = null, paceProfile = clean.pace, center = anchor)
            existing
        } else {
            Linger(building = null, from = from, paceProfile = clean.pace, center = anchor)
        }
        lingering = active
        publish {
            it.copy(
                mode = MoveMode.LINGER,
                name = it.route?.let { r -> r.route.path.lastOrNull()?.name ?: r.route.name } ?: it.name,
                bearing = active.bearing,
                speedMps = if (it.run == RunState.PAUSED) 0.0 else active.speedMps,
                route = null,
                joystick = it.joystick.copy(cruise = false),
                origin = anchor,
                lingerAt = anchor,
                building = null,
                lingerConfig = clean,
                lingerRadiusM = null,
                lingerReturning = active.returning,
                buildingLookup = if (it.run == RunState.PAUSED) BuildingLookupState.IDLE else BuildingLookupState.SEARCHING,
            )
        }
    }

    /** Names a pin after the fact, once the lookup for that spot has come back. */
    @Synchronized
    fun rename(at: LatLng, name: String) {
        val now = _state.value
        val here = now.position == at || (now.origin == at && now.mode == MoveMode.LINGER)
        if (here && now.name != name) _state.value = now.copy(name = name)
    }

    @Synchronized
    fun startRoute(route: SavedRoute, lingerConfig: LingerConfig = LingerConfig(), along: RouteProgress? = null) {
        if (route.path.none { Geo.isValid(it.lat, it.lng) }) return
        val clean = lingerConfig.sanitized()
        val timeline = route.trip?.takeIf { it.fits(route.path) }?.let { Timeline(route.path, it) }
        val sim = RouteSimulator(route.path, route.loop, timeline)
        val first = if (along?.isValid == true) sim.goOn(along, pace(route)) else sim.step(0.0, pace(route))
        val validStart = first.position.takeIf { Geo.isValid(it.lat, it.lng) } ?: return
        lookupGeneration++
        justSetOff = true
        simulator = sim
        lingering = null
        cachedBuilding = null
        stickHeld = false
        physics.halt()
        publish {
            it.copy(
                run = RunState.RUNNING,
                mode = MoveMode.ROUTE,
                name = route.name,
                position = validStart,
                bearing = first.bearing,
                speedMps = first.speedMps,
                route = RouteStatus(route, first.travelled, first.remaining, first.lap, playing = true, finished = false, first.remainingSeconds, first.activity),
                joystick = it.joystick.copy(cruise = false),
                origin = null,
                lingerAt = null,
                building = null,
                lingerConfig = clean,
                lingerRadiusM = null,
                lingerReturning = false,
                buildingLookup = BuildingLookupState.IDLE,
            )
        }
    }

    @Synchronized
    fun pause() {
        if (_state.value.run != RunState.RUNNING) return
        lookupGeneration++
        simulator?.pause()
        stickHeld = false
        physics.halt()
        publish {
            it.copy(
                run = RunState.PAUSED,
                speedMps = 0.0,
                route = it.route?.copy(playing = false),
                joystick = it.joystick.copy(cruise = false),
            )
        }
    }

    /** Picks up where [pause] left off. A finished route stays at its end, see [resumeRoute] to replay it. */
    @Synchronized
    fun resume() {
        if (_state.value.run != RunState.PAUSED) return
        lookupGeneration++
        if (_state.value.mode == MoveMode.ROUTE && simulator?.finished != true) {
            resumeRoute()
        } else {
            simulator?.takeIf { _state.value.mode == MoveMode.ROUTE }?.resume()
            publish {
                it.copy(
                    run = RunState.RUNNING,
                    buildingLookup = if (it.lingerAt != null && it.lingerConfig.mode == LingerMode.BUILDING && it.building == null) {
                        BuildingLookupState.SEARCHING
                    } else {
                        it.buildingLookup
                    },
                )
            }
        }
    }

    /** Continues the route, also after the joystick has led away from it. Replays a finished one. */
    @Synchronized
    fun resumeRoute() {
        val sim = simulator ?: return
        lookupGeneration++
        justSetOff = true
        if (sim.finished) sim.restart()
        sim.resume()
        stickHeld = false
        physics.halt()
        val snap = _state.value.route?.let { sim.step(0.0, pace(it.route)) }
        publish {
            it.copy(
                run = RunState.RUNNING,
                mode = MoveMode.ROUTE,
                name = it.route?.route?.name ?: it.name,
                position = snap?.position ?: it.position,
                bearing = snap?.bearing ?: it.bearing,
                speedMps = snap?.speedMps ?: 0.0,
                route = it.route?.copy(
                    travelled = snap?.travelled ?: it.route.travelled,
                    remaining = snap?.remaining ?: it.route.remaining,
                    lap = snap?.lap ?: it.route.lap,
                    playing = true,
                    finished = false,
                    etaSeconds = snap?.remainingSeconds ?: it.route.etaSeconds,
                    activity = snap?.activity ?: it.route.activity,
                ),
                joystick = it.joystick.copy(cruise = false),
                lingerAt = null,
                lingerReturning = false,
                buildingLookup = BuildingLookupState.IDLE,
            )
        }
    }

    @Synchronized
    fun stop() {
        lookupGeneration++
        simulator = null
        lingering = null
        cachedBuilding = null
        stickHeld = false
        physics.halt()
        publish { MockState(joystick = JoystickState(speedKmh = it.joystick.speedKmh)) }
    }

    /** Null follows the trip's own timeline. */
    private fun pace(route: SavedRoute): Double? = if (route.realisticTrip != null) null else route.speedKmh / 3.6

    /** Non-mutating preview of where [fraction] (0..1) lands on the active route. */
    @Synchronized
    fun previewRoute(fraction: Double): RouteFix? {
        val sim = simulator ?: return null
        val route = _state.value.route?.route ?: return null
        return sim.preview(fraction, pace(route))
    }

    /** See [io.github.brunoalumn.pinpoint.data.Prefs.heldAlong]. */
    @Synchronized
    fun routeProgress(): RouteProgress? {
        val now = _state.value
        if (!now.injecting || now.mode != MoveMode.ROUTE || now.route?.finished != false) return null
        return simulator?.progress()
    }

    /** Jumps along the active route to [fraction] (0..1) of the current lap and wakes injection immediately. */
    @Synchronized
    fun seekRoute(fraction: Double) {
        if (!fraction.isFinite()) return
        val sim = simulator ?: return
        val now = _state.value
        val status = now.route ?: return
        if (now.mode == MoveMode.JOYSTICK) {
            physics.halt()
            if (now.run == RunState.RUNNING) sim.resume()
        }
        val r = sim.seek(fraction, pace(status.route))
        val playing = !sim.paused && !r.finished
        // Only transition into arrival linger when actively playing; while paused, keep the route scrubbable.
        if (!sim.paused && r.finished && status.route.linger && now.lingerConfig.mode == LingerMode.AREA) {
            lookupGeneration++
            val clean = now.lingerConfig.sanitized()
            simulator = null
            cachedBuilding = null
            physics.halt()
            val active = Linger(
                building = null,
                from = r.position,
                areaRadiusM = clean.radiusM,
                paceProfile = clean.pace,
                center = r.position,
            )
            lingering = active
            publish {
                it.copy(
                    run = RunState.RUNNING,
                    mode = MoveMode.LINGER,
                    name = status.route.path.lastOrNull()?.name ?: status.route.name,
                    position = r.position,
                    bearing = active.bearing,
                    speedMps = active.speedMps,
                    route = null,
                    origin = r.position,
                    lingerAt = null,
                    building = null,
                    lingerConfig = clean,
                    lingerRadiusM = clean.radiusM,
                    lingerReturning = active.returning,
                    buildingLookup = BuildingLookupState.IDLE,
                    joystick = it.joystick.copy(cruise = false),
                )
            }
            return
        }
        val triggerBuildingLinger = !sim.paused && r.finished && status.route.linger
        if (triggerBuildingLinger || now.lingerAt != null) lookupGeneration++
        publish {
            it.copy(
                run = if (sim.paused) RunState.PAUSED else RunState.RUNNING,
                mode = MoveMode.ROUTE,
                name = status.route.name,
                position = r.position,
                bearing = r.bearing,
                speedMps = if (playing) r.speedMps else 0.0,
                lingerAt = r.position.takeIf { triggerBuildingLinger },
                buildingLookup = if (triggerBuildingLinger) BuildingLookupState.SEARCHING else BuildingLookupState.IDLE,
                lingerReturning = false,
                joystick = it.joystick.copy(cruise = false),
                route = status.copy(
                    travelled = r.travelled,
                    remaining = r.remaining,
                    lap = r.lap,
                    finished = r.finished,
                    etaSeconds = r.remainingSeconds,
                    activity = r.activity,
                    playing = playing,
                ),
            )
        }
    }

    @Synchronized
    fun setLingerOnArrival(on: Boolean) = updateRoute { it.copy(linger = on) }

    @Synchronized
    fun setRealistic(on: Boolean) = updateRoute { it.copy(realistic = on) }

    @Synchronized
    fun setRouteSpeed(kmh: Double) {
        val clamped = kmh.takeIf { it.isFinite() }?.coerceIn(0.5, 300.0) ?: return
        updateRoute { it.copy(speedKmh = clamped) }
    }

    @Synchronized
    fun setLoop(loop: LoopMode) {
        val sim = simulator ?: return
        sim.loop = loop
        updateRoute { it.copy(loop = loop) }
    }

    private fun updateRoute(change: (SavedRoute) -> SavedRoute) = publish {
        val current = it.route ?: return@publish it
        val updated = change(current.route)
        val sim = simulator
        if (sim == null) {
            it.copy(route = current.copy(route = updated))
        } else {
            val snap = sim.step(0.0, pace(updated))
            val playing = !sim.paused && !snap.finished
            val clearPendingLinger = !snap.finished && (it.lingerAt != null || it.buildingLookup != BuildingLookupState.IDLE)
            if (clearPendingLinger) lookupGeneration++
            it.copy(
                bearing = if (it.mode == MoveMode.ROUTE) snap.bearing else it.bearing,
                speedMps = if (it.mode == MoveMode.ROUTE) (if (playing) snap.speedMps else 0.0) else it.speedMps,
                lingerAt = if (clearPendingLinger) null else it.lingerAt,
                buildingLookup = if (clearPendingLinger) BuildingLookupState.IDLE else it.buildingLookup,
                route = current.copy(
                    route = updated,
                    travelled = snap.travelled,
                    remaining = snap.remaining,
                    lap = snap.lap,
                    finished = snap.finished,
                    etaSeconds = snap.remainingSeconds,
                    activity = snap.activity,
                    playing = playing,
                ),
            )
        }
    }

    @Synchronized
    fun showJoystick(visible: Boolean) {
        if (!visible) {
            stickHeld = false
            physics.halt()
        }
        publish {
            if (!visible && it.mode == MoveMode.JOYSTICK) {
                if (it.route != null && simulator != null) {
                    // Closing the joystick after a mid-route takeover restores clean paused-route state.
                    it.copy(
                        run = RunState.PAUSED,
                        mode = MoveMode.ROUTE,
                        speedMps = 0.0,
                        route = it.route.copy(playing = false),
                        joystick = it.joystick.copy(visible = false, cruise = false),
                    )
                } else {
                    it.copy(
                        mode = MoveMode.PINNED,
                        speedMps = 0.0,
                        joystick = it.joystick.copy(visible = false, cruise = false),
                    )
                }
            } else {
                val mode = when {
                    it.mode == MoveMode.ROUTE || it.mode == MoveMode.LINGER -> it.mode
                    visible -> MoveMode.JOYSTICK
                    else -> MoveMode.PINNED
                }
                it.copy(mode = mode, joystick = it.joystick.copy(visible = visible, cruise = false))
            }
        }
    }

    /** [x] is right and [y] is up, -1..1. Touching the stick takes over from a playing route. */
    @Synchronized
    fun stick(x: Double, y: Double, held: Boolean) {
        val current = _state.value
        if (!current.active) return
        val wasMoving = physics.moving
        stickHeld = held
        physics.stick(x, y)
        if (physics.moving && !wasMoving) takeOver()
    }

    @Synchronized
    fun setCruise(on: Boolean) {
        val current = _state.value
        if (!current.active) return
        if (on && !current.joystick.visible) return
        if (on && !stickHeld && (current.mode == MoveMode.ROUTE || current.mode == MoveMode.LINGER) && current.bearing.isFinite()) {
            val rad = Math.toRadians(current.bearing)
            physics.stick(sin(rad), cos(rad))
        }
        physics.lockCruise(on, stickHeld)
        if (on) {
            lookupGeneration++
            simulator?.pause()
            lingering = null
            publish {
                it.copy(
                    run = RunState.RUNNING,
                    mode = MoveMode.JOYSTICK,
                    bearing = physics.heading,
                    route = it.route?.copy(playing = false),
                    joystick = it.joystick.copy(cruise = true),
                    lingerAt = null,
                    building = null,
                    lingerRadiusM = null,
                    lingerReturning = false,
                    buildingLookup = BuildingLookupState.IDLE,
                )
            }
        } else {
            publish {
                it.copy(
                    speedMps = if (physics.moving) it.speedMps else 0.0,
                    joystick = it.joystick.copy(cruise = false),
                )
            }
        }
    }

    @Synchronized
    fun setJoystickSpeed(kmh: Double) {
        val clamped = JoystickSpeedPresets.clampKmh(kmh)
        publish { it.copy(joystick = it.joystick.copy(speedKmh = clamped)) }
    }

    private fun takeOver() {
        lookupGeneration++
        simulator?.pause()
        lingering = null
        publish {
            it.copy(
                run = RunState.RUNNING,
                mode = MoveMode.JOYSTICK,
                route = it.route?.copy(playing = false),
                lingerAt = null,
                building = null,
                lingerRadiusM = null,
                lingerReturning = false,
                buildingLookup = BuildingLookupState.IDLE,
            )
        }
    }

    /**
     * [tick], for a clock that kept running before the current route set off. A phone may have slept
     * through a stay for half an hour, which is not time spent on the way.
     */
    @Synchronized
    fun tickByClock(sinceLastTick: Double): MockFix? {
        val dt = if (justSetOff) 0.0 else sinceLastTick
        justSetOff = false
        return tick(dt)
    }

    /** Moves the simulation on by [dtSeconds]. Null means nothing should be injected. */
    @Synchronized
    fun tick(dtSeconds: Double): MockFix? {
        val now = _state.value
        val position = now.position
        if (!now.injecting || position == null) return null
        val dt = if (dtSeconds.isFinite() && dtSeconds > 0.0) dtSeconds else 0.0
        val sim = simulator
        val activeLinger = lingering
        var returningNow = now.lingerReturning
        val fix = when {
            now.mode == MoveMode.ROUTE && sim != null -> {
                val stepped = sim.step(dt, now.route?.let { pace(it.route) })
                // A paused route stands still where it is, which after steering away is not on the route.
                val r = if (sim.paused && stepped.position != position) {
                    stepped.copy(position = position, bearing = now.bearing, elevation = null)
                } else {
                    stepped
                }
                val routeStatus = now.route
                val wanders = now.lingerConfig.mode == LingerMode.AREA
                // Paused wandering gives the real location back, so a paused route waits at its end instead.
                if (r.finished && !sim.paused && routeStatus != null && routeStatus.route.linger && wanders) {
                    lookupGeneration++
                    val clean = now.lingerConfig.sanitized()
                    simulator = null
                    cachedBuilding = null
                    val nextLinger = Linger(
                        building = null,
                        from = r.position,
                        areaRadiusM = clean.radiusM,
                        paceProfile = clean.pace,
                        center = r.position,
                    )
                    lingering = nextLinger
                    _state.value = now.copy(
                        mode = MoveMode.LINGER,
                        name = routeStatus.route.path.lastOrNull()?.name ?: routeStatus.route.name,
                        position = r.position,
                        bearing = nextLinger.bearing,
                        speedMps = nextLinger.speedMps,
                        route = null,
                        origin = r.position,
                        lingerAt = null,
                        building = null,
                        lingerConfig = clean,
                        lingerRadiusM = clean.radiusM,
                        lingerReturning = nextLinger.returning,
                        buildingLookup = BuildingLookupState.IDLE,
                    )
                    return MockFix(r.position, nextLinger.bearing, nextLinger.speedMps, r.elevation)
                }
                val triggerBuildingLinger = r.finished && !sim.paused && now.route?.route?.linger == true && !wanders
                if (triggerBuildingLinger && now.lingerAt != r.position) lookupGeneration++
                _state.value = now.copy(
                    position = r.position,
                    bearing = r.bearing,
                    speedMps = r.speedMps,
                    lingerAt = r.position.takeIf { triggerBuildingLinger },
                    buildingLookup = when {
                        triggerBuildingLinger -> BuildingLookupState.SEARCHING
                        now.lingerAt != null -> BuildingLookupState.IDLE
                        else -> now.buildingLookup
                    },
                    route = now.route?.copy(
                        travelled = r.travelled,
                        remaining = r.remaining,
                        lap = r.lap,
                        finished = r.finished,
                        etaSeconds = r.remainingSeconds,
                        activity = r.activity,
                        playing = !sim.paused && !r.finished,
                    ),
                )
                return MockFix(r.position, r.bearing, r.speedMps, r.elevation)
            }
            now.mode == MoveMode.LINGER && activeLinger != null -> activeLinger.run {
                advance(dt)
                returningNow = returning
                MockFix(this.position, bearing, speedMps, null, indoors)
            }
            physics.moving -> {
                returningNow = false
                val max = now.joystick.speedKmh / 3.6
                MockFix(physics.advance(position, max, dt), physics.heading, physics.speed(max), null)
            }
            else -> {
                returningNow = false
                MockFix(position, now.bearing, 0.0, null)
            }
        }
        // Avoid allocating and publishing identical MockState objects while stationary.
        if (fix.position != now.position ||
            fix.bearing != now.bearing ||
            fix.speedMps != now.speedMps ||
            returningNow != now.lingerReturning
        ) {
            _state.value = now.copy(
                position = fix.position,
                bearing = fix.bearing,
                speedMps = fix.speedMps,
                lingerReturning = returningNow,
            )
        }
        return fix
    }

    private fun publish(change: (MockState) -> MockState) {
        _state.value = change(_state.value)
        wake.trySend(Unit)
    }
}
