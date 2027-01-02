package io.github.brunoalumn.pinpoint.mock

import android.content.Context
import androidx.core.content.ContextCompat
import android.content.Intent
import io.github.brunoalumn.pinpoint.auto.RoutineRun
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Prefs
import io.github.brunoalumn.pinpoint.data.SavedRoute

/** Starts mock sessions. Every start returns false when Pinpoint is not the mock location app. */
class MockController(
    private val context: Context,
    private val session: MockSession,
    private val store: PinpointStore,
    private val access: MockAccess,
    /** Called when the user takes over from a running routine. */
    private val onManual: () -> Unit,
) {
    /** Serializes multi-thread start/stop/switch calls across UI, Widget, Tile, CommandReceiver, and Routines. */
    private val controlLock = Any()

    fun teleport(
        name: String,
        at: LatLng,
        linger: Boolean = false,
        byRoutine: Boolean = false,
        lingerConfig: LingerConfig = store.prefs.value.settings.linger,
    ): Boolean = synchronized(controlLock) {
        if (!Geo.isValid(at.lat, at.lng) || !access.refresh()) return@synchronized false
        if (!byRoutine) onManual()
        session.teleport(name, at, linger, lingerConfig, byHand = !byRoutine)
        store.recordPlace(name, at)
        store.updatePrefs { it.copy(lastPlace = Place("last", name, at), lastLinger = linger, held = null, heldAlong = null) }
        startService()
    }

    /** [along] is how much of the route is already behind, when it goes on after a restart. */
    fun playRoute(
        route: SavedRoute,
        byRoutine: Boolean = false,
        listed: Boolean = true,
        along: RouteProgress? = null,
    ): Boolean = synchronized(controlLock) {
        if (!access.refresh()) return@synchronized false
        val firstValid = route.path.firstOrNull { Geo.isValid(it.lat, it.lng) } ?: return@synchronized false
        if (route.path.count { Geo.isValid(it.lat, it.lng) } < 2) return@synchronized false
        if (!byRoutine) onManual()
        session.startRoute(route, store.prefs.value.settings.linger, along)
        if (listed) store.recordRoute(route)
        // Being cut off again right away must not lose what was already behind.
        val held = if (along != null) MockLocationService.heldPlace(session.state.value) else null
        store.updatePrefs {
            it.copy(
                lastPlace = Place("last", route.name, firstValid.latLng),
                lastLinger = false,
                held = held,
                heldAlong = along.takeIf { held != null },
            )
        }
        startService()
    }

    internal data class RestoredSession(val active: Boolean, val resumeRoutine: (() -> Unit)? = null)

    /**
     * Brings back what was mocked when the app was cut off without starting a foreground service yet.
     * Callers inside [MockLocationService] must invoke [RestoredSession.resumeRoutine] only after
     * entering the foreground so Android 12+ does not reject background FGS starts.
     */
    internal fun prepareRestore(resume: (RoutineRun, Prefs) -> Unit): RestoredSession = synchronized(controlLock) {
        if (session.state.value.active) return@synchronized RestoredSession(active = true)
        if (!access.refresh()) return@synchronized RestoredSession(active = false)
        val prefs = store.prefs.value
        session.setJoystickSpeed(prefs.joystick.speedKmh)
        val held = prefs.held?.takeIf { Geo.isValid(it.at.lat, it.at.lng) && MockLocationService.outlivesRestart(prefs) }
        if (held != null) {
            // The route itself is gone, but the position it had got to has to stay mocked.
            store.updatePrefs { it.copy(lastPlace = held, lastLinger = false, run = null, held = null, heldAlong = null, lastPaused = false) }
            session.teleport(held.name, held.at, lingerConfig = prefs.settings.linger)
            return@synchronized RestoredSession(active = session.state.value.active)
        }
        val run = prefs.run
        if (run != null) {
            if (prefs.lastPaused) return@synchronized RestoredSession(active = false)
            if (run.step !in run.routine.steps.indices || !run.routine.isReady) {
                store.updatePrefs { it.copy(run = null) }
                return@synchronized RestoredSession(active = false)
            }
            // On the way somewhere, it goes on from where it had got to.
            val anchor = prefs.held?.takeIf { run.until == null && Geo.isValid(it.at.lat, it.at.lng) }
                ?: MockLocationService.stickyRoutineAnchor(run, prefs.lastPlace)
            anchor?.let {
                val anchorName = if (run.until == null) run.origin else it.name
                session.teleport(anchorName, it.at, lingerConfig = prefs.settings.linger)
            }
            return@synchronized RestoredSession(
                active = session.state.value.active,
                resumeRoutine = { resume(run, prefs) },
            )
        }
        if (MockLocationService.shouldRestoreStickyPlace(prefs.lastPlace, prefs.lastPaused)) {
            prefs.lastPlace?.let { session.teleport(it.name, it.at, prefs.lastLinger, prefs.settings.linger) }
        }
        RestoredSession(active = session.state.value.active)
    }

    /** Brings back what was mocked when the app was cut off. False if there is nothing to bring back, or it is not allowed. */
    fun restoreSession(resume: (RoutineRun, Prefs) -> Unit): Boolean = synchronized(controlLock) {
        val restored = prepareRestore(resume)
        restored.resumeRoutine?.invoke()
        session.state.value.active
    }

    /**
     * Carries on after an update of the app, which ends the process without Android restarting the service.
     * Android allows a start from the background for this. Otherwise forgets what was going on.
     * [cutOff] is whether the update ended the process, and not the user or a reboot some time before.
     */
    fun restoreAfterUpdate(cutOff: Boolean, resume: (RoutineRun, Prefs) -> Unit) = synchronized(controlLock) {
        if (session.state.value.active) return@synchronized
        if (cutOff && store.prefs.value.injecting) {
            val restored = prepareRestore(resume)
            if (restored.active && startService()) {
                restored.resumeRoutine?.invoke()
                return@synchronized
            }
            onManual()
        }
        forgetSession()
    }

    /** So that no later restart brings back what a reboot has ended. The news of one can arrive late, when mocking goes on again. */
    fun forgetSession() = synchronized(controlLock) {
        if (!session.state.value.active) store.updatePrefs { it.copy(run = null, held = null, heldAlong = null, injecting = false) }
    }

    /** Notes that nothing is mocked, once Pinpoint has started and there was no session to bring back. */
    fun settle() = synchronized(controlLock) {
        if (!session.state.value.active) store.updatePrefs { if (it.injecting) it.copy(injecting = false) else it }
    }

    /** Used by the Quick Settings tile. */
    fun startLast(): Boolean = synchronized(controlLock) {
        val last = store.prefs.value.lastPlace ?: return@synchronized false
        teleport(last.name, last.at, store.prefs.value.lastLinger)
    }

    fun showJoystick(name: String, at: LatLng): Boolean = synchronized(controlLock) {
        if (!access.refresh()) return@synchronized false
        val wasActive = session.state.value.active
        if (!wasActive && !Geo.isValid(at.lat, at.lng)) return@synchronized false
        session.setJoystickSpeed(store.prefs.value.joystick.speedKmh)
        session.showJoystick(true)
        val started = if (wasActive) startService() else teleport(name, at)
        if (!started) session.showJoystick(false)
        started
    }

    /** Leaves the active route without letting the real location through, which only a deliberate stop may do. */
    fun leaveRoute() = synchronized(controlLock) {
        onManual()
        if (!session.holdHere()) {
            // It may have arrived and begun to wander just now, which is still mocked.
            if (!session.state.value.injecting) session.stop()
            return@synchronized
        }
        val now = session.state.value
        now.position?.let { at -> store.updatePrefs { it.copy(lastPlace = Place("last", now.name, at), lastLinger = false, held = null, heldAlong = null) } }
    }

    /** Stops mocking and synchronously cancels any active or pending routine. */
    fun stop() {
        synchronized(controlLock) {
            onManual()
            session.stop()
        }
    }

    private fun startService(): Boolean = try {
        ContextCompat.startForegroundService(context, Intent(context, MockLocationService::class.java))
        true
    } catch (_: IllegalStateException) {
        // Android refused a start from the background.
        session.stop()
        false
    } catch (_: SecurityException) {
        // Android 14+ refused foreground-service start.
        session.stop()
        false
    }
}
