package io.github.brunoalumn.pinpoint.mock

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.JoystickPhysics
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Linger
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RouteFix
import io.github.brunoalumn.pinpoint.core.RouteSimulator
import io.github.brunoalumn.pinpoint.core.Timeline
import io.github.brunoalumn.pinpoint.data.JoystickSpeedPresets
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.SavedRoute
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RunState { IDLE, RUNNING, PAUSED }

enum class MoveMode { PINNED, ROUTE, JOYSTICK, LINGER }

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
                building == null -> "Lingering nearby"
                else -> "Lingering inside"
            }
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
    private var lingering: Linger? = null

    /** With [linger], starts area wandering right away or asks the service for the building outline. */
    @Synchronized
    fun teleport(name: String, at: LatLng, linger: Boolean = false, lingerConfig: LingerConfig = LingerConfig()) {
        val clean = lingerConfig.sanitized()
        simulator = null
        physics.halt()
        if (linger && clean.mode == LingerMode.AREA) {
            lingering = Linger(
                building = null,
                from = at,
                areaRadiusM = clean.radiusM,
                paceProfile = clean.pace,
                center = at,
            )
            publish {
                it.copy(
                    run = RunState.RUNNING,
                    mode = MoveMode.LINGER,
                    name = name,
                    position = at,
                    speedMps = 0.0,
                    route = null,
                    joystick = it.joystick.copy(cruise = false),
                    origin = at,
                    lingerAt = null,
                    building = null,
                    lingerConfig = clean,
                    lingerRadiusM = clean.radiusM,
                )
            }
            return
        }
        lingering = null
        publish {
            it.copy(
                run = RunState.RUNNING,
                mode = if (it.joystick.visible) MoveMode.JOYSTICK else MoveMode.PINNED,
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
            )
        }
    }

    /**
     * Starts wandering around [building], or around the spot itself if there is none. Someone
     * already wandering around the spot goes inside when the building turns up later.
     */
    @Synchronized
    fun linger(at: LatLng, building: Building?) {
        val now = _state.value
        val from = now.position
        if (now.lingerConfig.mode != LingerMode.BUILDING) return
        val late = now.mode == MoveMode.LINGER && now.lingerRadiusM == null && now.origin == at && now.building == null && building != null
        if (!now.active || from == null || (now.lingerAt != at && !late)) return
        simulator = null
        physics.halt()
        lingering = Linger(building, from, paceProfile = now.lingerConfig.pace, center = at)
        publish {
            it.copy(
                mode = MoveMode.LINGER,
                name = it.route?.let { r -> r.route.path.lastOrNull()?.name ?: building?.name ?: r.route.name } ?: it.name,
                route = null,
                joystick = it.joystick.copy(cruise = false),
                origin = at,
                lingerAt = null,
                building = building,
                lingerRadiusM = null,
            )
        }
    }

    /** Updates linger mode, area radius, or pace live without interrupting an active session. */
    @Synchronized
    fun updateLinger(config: LingerConfig) {
        val clean = config.sanitized()
        val now = _state.value
        if (!now.active) {
            _state.value = now.copy(lingerConfig = clean)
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
            simulator = null
            physics.halt()
            lingering = Linger(
                building = null,
                from = from,
                areaRadiusM = clean.radiusM,
                paceProfile = clean.pace,
                center = anchor,
            )
            publish {
                it.copy(
                    mode = MoveMode.LINGER,
                    route = null,
                    joystick = it.joystick.copy(cruise = false),
                    origin = anchor,
                    lingerAt = null,
                    building = null,
                    lingerConfig = clean,
                    lingerRadiusM = clean.radiusM,
                )
            }
            return
        }
        when {
            now.building != null -> {
                lingering = Linger(now.building, from = from, paceProfile = clean.pace, center = anchor)
                publish {
                    it.copy(
                        mode = MoveMode.LINGER,
                        origin = anchor,
                        lingerAt = null,
                        lingerConfig = clean,
                        lingerRadiusM = null,
                    )
                }
            }
            now.mode == MoveMode.LINGER && now.lingerRadiusM == null && lingering != null -> {
                lingering = Linger(null, from = from, paceProfile = clean.pace, center = anchor)
                publish {
                    it.copy(
                        mode = MoveMode.LINGER,
                        origin = anchor,
                        lingerAt = null,
                        building = null,
                        lingerConfig = clean,
                        lingerRadiusM = null,
                    )
                }
            }
            else -> {
                lingering = null
                publish {
                    it.copy(
                        mode = if (it.joystick.visible) MoveMode.JOYSTICK else MoveMode.PINNED,
                        speedMps = 0.0,
                        origin = anchor,
                        lingerAt = anchor,
                        building = null,
                        lingerConfig = clean,
                        lingerRadiusM = null,
                    )
                }
            }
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
    fun startRoute(route: SavedRoute, lingerConfig: LingerConfig = LingerConfig()) {
        if (route.path.isEmpty()) return
        val clean = lingerConfig.sanitized()
        val timeline = route.trip?.takeIf { it.fits(route.path) }?.let { Timeline(route.path, it) }
        val sim = RouteSimulator(route.path, route.loop, timeline)
        val first = sim.step(0.0, pace(route))
        simulator = sim
        lingering = null
        physics.halt()
        publish {
            it.copy(
                run = RunState.RUNNING,
                mode = MoveMode.ROUTE,
                name = route.name,
                position = route.path.first().latLng,
                route = RouteStatus(route, 0.0, sim.lapMeters, 1, playing = true, finished = false, first.remainingSeconds, first.activity),
                joystick = it.joystick.copy(cruise = false),
                origin = null,
                lingerAt = null,
                building = null,
                lingerConfig = clean,
                lingerRadiusM = null,
            )
        }
    }

    @Synchronized
    fun pause() {
        if (_state.value.run != RunState.RUNNING) return
        simulator?.pause()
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

    /** Picks up where [pause] left off. */
    @Synchronized
    fun resume() {
        if (_state.value.run != RunState.PAUSED) return
        if (_state.value.mode == MoveMode.ROUTE) {
            resumeRoute()
        } else {
            publish { it.copy(run = RunState.RUNNING) }
        }
    }

    /** Continues the route, also after the joystick has led away from it. Replays a finished one. */
    @Synchronized
    fun resumeRoute() {
        val sim = simulator ?: return
        if (sim.finished) sim.restart()
        sim.resume()
        physics.halt()
        publish {
            it.copy(
                run = RunState.RUNNING,
                mode = MoveMode.ROUTE,
                name = it.route?.route?.name ?: it.name,
                route = it.route?.copy(playing = true, finished = false),
                joystick = it.joystick.copy(cruise = false),
            )
        }
    }

    @Synchronized
    fun stop() {
        simulator = null
        lingering = null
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
        if (r.finished && status.route.linger && now.lingerConfig.mode == LingerMode.AREA) {
            val clean = now.lingerConfig.sanitized()
            simulator = null
            physics.halt()
            lingering = Linger(
                building = null,
                from = r.position,
                areaRadiusM = clean.radiusM,
                paceProfile = clean.pace,
                center = r.position,
            )
            publish {
                it.copy(
                    run = if (sim.paused) RunState.PAUSED else RunState.RUNNING,
                    mode = MoveMode.LINGER,
                    name = status.route.path.lastOrNull()?.name ?: status.route.name,
                    position = r.position,
                    bearing = r.bearing,
                    speedMps = 0.0,
                    route = null,
                    origin = r.position,
                    lingerAt = null,
                    building = null,
                    lingerConfig = clean,
                    lingerRadiusM = clean.radiusM,
                    joystick = it.joystick.copy(cruise = false),
                )
            }
            return
        }
        publish {
            it.copy(
                run = if (sim.paused) RunState.PAUSED else RunState.RUNNING,
                mode = MoveMode.ROUTE,
                name = status.route.name,
                position = r.position,
                bearing = r.bearing,
                speedMps = if (playing) r.speedMps else 0.0,
                lingerAt = r.position.takeIf { r.finished && status.route.linger },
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
    fun setRouteSpeed(kmh: Double) = updateRoute { it.copy(speedKmh = kmh) }

    @Synchronized
    fun setLoop(loop: LoopMode) {
        val sim = simulator ?: return
        sim.loop = loop
        updateRoute { it.copy(loop = loop) }
    }

    private fun updateRoute(change: (SavedRoute) -> SavedRoute) = publish {
        it.copy(route = it.route?.let { r -> r.copy(route = change(r.route)) })
    }

    @Synchronized
    fun showJoystick(visible: Boolean) {
        if (!visible) {
            stickHeld = false
            physics.halt()
        }
        publish {
            val mode = when {
                it.mode == MoveMode.ROUTE || it.mode == MoveMode.LINGER -> it.mode
                visible -> MoveMode.JOYSTICK
                else -> MoveMode.PINNED
            }
            it.copy(mode = mode, joystick = it.joystick.copy(visible = visible, cruise = false))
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
        physics.lockCruise(on, stickHeld)
        if (on) {
            simulator?.pause()
            lingering = null
            publish {
                it.copy(
                    run = RunState.RUNNING,
                    mode = MoveMode.JOYSTICK,
                    route = it.route?.copy(playing = false),
                    joystick = it.joystick.copy(cruise = true),
                    lingerAt = null,
                    building = null,
                    lingerRadiusM = null,
                )
            }
        } else {
            publish { it.copy(joystick = it.joystick.copy(cruise = false)) }
        }
    }

    @Synchronized
    fun setJoystickSpeed(kmh: Double) {
        val clamped = JoystickSpeedPresets.clampKmh(kmh)
        publish { it.copy(joystick = it.joystick.copy(speedKmh = clamped)) }
    }

    private fun takeOver() {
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
            )
        }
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
        val fix = when {
            now.mode == MoveMode.ROUTE && sim != null -> {
                val r = sim.step(dt, now.route?.let { pace(it.route) })
                val routeStatus = now.route
                if (r.finished && routeStatus != null && routeStatus.route.linger && now.lingerConfig.mode == LingerMode.AREA) {
                    val clean = now.lingerConfig.sanitized()
                    simulator = null
                    lingering = Linger(
                        building = null,
                        from = r.position,
                        areaRadiusM = clean.radiusM,
                        paceProfile = clean.pace,
                        center = r.position,
                    )
                    _state.value = now.copy(
                        mode = MoveMode.LINGER,
                        name = routeStatus.route.path.lastOrNull()?.name ?: routeStatus.route.name,
                        position = r.position,
                        bearing = r.bearing,
                        speedMps = 0.0,
                        route = null,
                        origin = r.position,
                        lingerAt = null,
                        building = null,
                        lingerConfig = clean,
                        lingerRadiusM = clean.radiusM,
                    )
                    return MockFix(r.position, r.bearing, 0.0, r.elevation)
                }
                _state.value = now.copy(
                    position = r.position,
                    bearing = r.bearing,
                    speedMps = r.speedMps,
                    lingerAt = r.position.takeIf { r.finished && now.route?.route?.linger == true },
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
                step(dt)
                MockFix(this.position, bearing, speedMps, null, indoors)
            }
            physics.moving -> {
                val max = now.joystick.speedKmh / 3.6
                MockFix(physics.advance(position, max, dt), physics.heading, physics.speed(max), null)
            }
            else -> MockFix(position, now.bearing, 0.0, null)
        }
        // Avoid allocating and publishing identical MockState objects while stationary.
        if (fix.position != now.position || fix.bearing != now.bearing || fix.speedMps != now.speedMps) {
            _state.value = now.copy(position = fix.position, bearing = fix.bearing, speedMps = fix.speedMps)
        }
        return fix
    }

    private fun publish(change: (MockState) -> MockState) {
        _state.value = change(_state.value)
        wake.trySend(Unit)
    }
}
