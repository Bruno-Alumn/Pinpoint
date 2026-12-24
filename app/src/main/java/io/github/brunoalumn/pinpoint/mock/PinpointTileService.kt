package io.github.brunoalumn.pinpoint.mock

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.brunoalumn.pinpoint.MainActivity
import io.github.brunoalumn.pinpoint.app
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One tap turns the last mock location on, the next turns it off. */
class PinpointTileService : TileService() {
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also {
            it.launch {
                combine(
                    app.session.state.map { s -> Triple(s.active, s.name, s.modeLabel) }.distinctUntilChanged(),
                    app.store.prefs.map { p -> p.lastPlace?.name }.distinctUntilChanged(),
                ) { (active, name, mode), last -> render(active, if (active) name else last, mode) }.collect { }
            }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
    }

    override fun onClick() {
        if (app.session.state.value.active) {
            app.session.stop()
        } else if (!app.controller.startLast()) {
            // Nothing to repeat yet, or Pinpoint still needs setting up.
            openApp()
        }
    }

    private fun render(active: Boolean, name: String?, mode: String) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        val detail = name ?: "Choose a place"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.label = "Pinpoint"
            tile.subtitle = detail
        } else {
            tile.label = if (name == null) "Pinpoint" else detail
        }
        if (Build.VERSION.SDK_INT >= 30) tile.stateDescription = if (active) "On, $mode" else "Off"
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
