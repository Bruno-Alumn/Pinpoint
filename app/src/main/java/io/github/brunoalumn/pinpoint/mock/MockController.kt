package io.github.brunoalumn.pinpoint.mock

import android.content.Context
import androidx.core.content.ContextCompat
import android.content.Intent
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
    fun teleport(
        name: String,
        at: LatLng,
        linger: Boolean = false,
        byRoutine: Boolean = false,
        lingerConfig: LingerConfig = store.prefs.value.settings.linger,
    ): Boolean {
        if (!access.refresh()) return false
        if (!byRoutine) onManual()
        session.teleport(name, at, linger, lingerConfig)
        store.recordPlace(name, at)
        store.updatePrefs { it.copy(lastPlace = Place("last", name, at), lastLinger = linger) }
        return startService()
    }

    fun playRoute(route: SavedRoute, byRoutine: Boolean = false): Boolean {
        if (!access.refresh() || route.path.size < 2) return false
        if (!byRoutine) onManual()
        session.startRoute(route, store.prefs.value.settings.linger)
        store.recordRoute(route)
        store.updatePrefs { it.copy(lastPlace = Place("last", route.name, route.path.first().latLng), lastLinger = false) }
        return startService()
    }

    /** Used by the Quick Settings tile. */
    fun startLast(): Boolean {
        val last = store.prefs.value.lastPlace ?: return false
        return teleport(last.name, last.at, store.prefs.value.lastLinger)
    }

    fun showJoystick(name: String, at: LatLng): Boolean {
        if (!access.refresh()) return false
        session.setJoystickSpeed(store.prefs.value.joystick.speedKmh)
        session.showJoystick(true)
        return if (session.state.value.active) startService() else teleport(name, at)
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
