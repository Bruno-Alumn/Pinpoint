package io.github.brunoalumn.pinpoint.mock

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** One tap turns the last mock location on, the next turns it off. */
class PinpointTileService : TileService() {
    private var scope: CoroutineScope? = null
    private val clickBusy = AtomicBoolean(false)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var destroyed = false

    private data class TileSnapshot(val active: Boolean, val paused: Boolean, val name: String, val mode: String)

    internal data class TilePresentation(
        val active: Boolean,
        val labelApi29: String,
        val subtitleApi29: String,
        val labelLegacy: String,
        val stateDescription: String,
    ) {
        companion object {
            fun of(active: Boolean, paused: Boolean, name: String?, mode: String): TilePresentation {
                val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
                val detail = cleanName ?: "Choose a place"
                val subtitle = if (active && paused) "Paused · $detail" else detail
                val stateDesc = when {
                    active && paused -> "Paused, $detail"
                    active -> "On, $mode"
                    else -> "Off"
                }
                return TilePresentation(
                    active = active,
                    labelApi29 = "Pinpoint",
                    subtitleApi29 = subtitle,
                    labelLegacy = if (cleanName == null) "Pinpoint" else subtitle,
                    stateDescription = stateDesc,
                )
            }
        }
    }

    override fun onTileAdded() {
        super.onTileAdded()
        requestSync(this)
    }

    override fun onStartListening() {
        destroyed = false
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also {
            it.launch {
                combine(
                    app.session.state.map { s -> TileSnapshot(s.active, s.run == RunState.PAUSED, s.name, s.modeLabel) }.distinctUntilChanged(),
                    app.store.prefs.map { p -> p.lastPlace?.name }.distinctUntilChanged(),
                    app.store.library.map { l -> l.favorites.firstOrNull()?.name }.distinctUntilChanged(),
                ) { snap, last, firstFav ->
                    val displayName = if (snap.active) snap.name.ifBlank { null } else (last ?: firstFav)
                    Triple(snap, displayName, snap.mode)
                }.collect { (snap, displayName, mode) ->
                    withContext(Dispatchers.Main.immediate) {
                        render(snap.active, snap.paused, displayName, mode)
                    }
                }
            }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
    }

    override fun onDestroy() {
        destroyed = true
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    override fun onClick() {
        if (!clickBusy.compareAndSet(false, true)) return
        val application = app
        application.runInBackground {
            try {
                val needsOpen = if (application.session.state.value.active) {
                    application.controller.stop()
                    false
                } else if (!application.access.refresh()) {
                    true
                } else {
                    val started = application.controller.startLast() ||
                        application.store.library.value.favorites.firstOrNull()?.let { application.controller.teleport(it.name, it.at) } == true
                    !started
                }
                if (needsOpen) {
                    mainHandler.post { if (!destroyed) openApp() }
                }
            } finally {
                clickBusy.set(false)
            }
        }
    }

    private fun render(active: Boolean, paused: Boolean, name: String?, mode: String) {
        if (destroyed) return
        val tile = qsTile ?: return
        val presentation = TilePresentation.of(active, paused, name, mode)
        tile.state = if (presentation.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) {
            tile.label = presentation.labelApi29
            tile.subtitle = presentation.subtitleApi29
        } else {
            tile.label = presentation.labelLegacy
        }
        if (Build.VERSION.SDK_INT >= 30) {
            tile.stateDescription = presentation.stateDescription
        }
        try {
            tile.updateTile()
        } catch (_: RuntimeException) {
            // QS tile token can be invalidated concurrently during shade dismissal or SystemUI restart.
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this,
                        1,
                        intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (_: RuntimeException) {
            // Activity launch blocked in restricted lockscreen/QS context.
        }
    }

    companion object {
        /** Asks SystemUI to refresh the Quick Settings tile after process death, reboot, or state changes. */
        fun requestSync(context: Context) {
            val appContext = context.applicationContext
            try {
                requestListeningState(appContext, ComponentName(appContext, PinpointTileService::class.java))
            } catch (_: RuntimeException) {
                // Tile service unavailable on restricted profiles or headless contexts.
            }
        }
    }
}
