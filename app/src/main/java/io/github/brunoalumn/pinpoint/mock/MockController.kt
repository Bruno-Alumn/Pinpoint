package io.github.brunoalumn.pinpoint.mock

import android.content.Context
import androidx.core.content.ContextCompat
import android.content.Intent
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.Place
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
        store.updatePrefs { it.copy(lastPlace = Place("last", name, at), lastLinger = linger, held = null) }
        startService()
    }

    fun playRoute(route: SavedRoute, byRoutine: Boolean = false, listed: Boolean = true): Boolean = synchronized(controlLock) {
        if (!access.refresh()) return@synchronized false
        val firstValid = route.path.firstOrNull { Geo.isValid(it.lat, it.lng) } ?: return@synchronized false
        if (route.path.count { Geo.isValid(it.lat, it.lng) } < 2) return@synchronized false
        if (!byRoutine) onManual()
        session.startRoute(route, store.prefs.value.settings.linger)
        if (listed) store.recordRoute(route)
        store.updatePrefs { it.copy(lastPlace = Place("last", route.name, firstValid.latLng), lastLinger = false, held = null) }
        startService()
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
        now.position?.let { at -> store.updatePrefs { it.copy(lastPlace = Place("last", now.name, at), lastLinger = false, held = null) } }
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
