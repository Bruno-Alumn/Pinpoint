package io.github.brunoalumn.pinpoint.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import io.github.brunoalumn.pinpoint.MainActivity
import io.github.brunoalumn.pinpoint.R
import io.github.brunoalumn.pinpoint.app
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Home-screen widget for one-tap teleporting to the last or favorite places and live session
 * Pause / Resume / Stop control.
 */
class PinpointWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        PinpointWidget.setActive(true)
    }

    override fun onDisabled(context: Context) {
        PinpointWidget.setActive(false)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val pending = goAsync()
        val work: () -> Unit = {
            try {
                PinpointWidget.activeCount(context)
            } finally {
                pending?.finish()
            }
        }
        if (pending != null) context.app.runInBackground(work) else work()
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        if (newWidgetIds.isEmpty()) return
        PinpointWidget.setActive(true)
        context.app.requestWidgetRefresh(force = true)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        PinpointWidget.setActive(true)
        val pending = goAsync()
        val ids = appWidgetIds.copyOf()
        val work = {
            try {
                for (id in ids) {
                    val options = try {
                        appWidgetManager.getAppWidgetOptions(id)
                    } catch (_: RuntimeException) {
                        Bundle.EMPTY
                    }
                    PinpointWidget.updateWidget(context, appWidgetManager, id, options)
                }
            } finally {
                pending?.finish()
            }
        }
        if (pending != null) context.app.runInBackground(work) else work()
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        PinpointWidget.setActive(true)
        val pending = goAsync()
        val optionsCopy = Bundle(newOptions)
        val work = {
            try {
                PinpointWidget.updateWidget(context, appWidgetManager, appWidgetId, optionsCopy)
            } finally {
                pending?.finish()
            }
        }
        if (pending != null) context.app.runInBackground(work) else work()
    }
}

/**
 * Non-exported receiver for widget click PendingIntents so third-party apps cannot forge
 * teleport, pause, resume, or stop broadcasts when external commands are turned off.
 */
class PinpointWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val favId = intent.getStringExtra(PinpointWidget.EXTRA_FAVORITE_ID)
        val app = context.app
        val pending = goAsync()
        val work = {
            try {
                val outcome = WidgetState.executeAction(
                    action = action,
                    favoriteId = favId,
                    sessionActive = app.session.state.value.active,
                    hasMockAccess = { app.access.refresh() },
                    startLast = { app.controller.startLast() },
                    firstFavorite = { app.store.library.value.favorites.firstOrNull() },
                    findFavorite = { id -> app.store.library.value.favorites.firstOrNull { it.id == id } },
                    teleportPlace = { place -> app.controller.teleport(place.name, place.at) },
                    pauseSession = { app.session.pause() },
                    resumeSession = { app.session.resume() },
                    stopSession = { app.controller.stop() },
                )
                if (outcome == WidgetActionOutcome.OPEN_APP) {
                    openApp(context)
                }
                if (outcome != WidgetActionOutcome.IGNORED) {
                    // Force refresh on explicit widget taps so a dropped prior launcher update self-heals.
                    app.requestWidgetRefresh(force = true)
                }
            } finally {
                pending?.finish()
            }
        }
        if (pending != null) app.runInBackground(work) else work()
    }

    private fun openApp(context: Context) {
        val launch = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        try {
            context.startActivity(launch)
        } catch (_: RuntimeException) {
            // Activity launch blocked in unusual background/lockscreen context.
        }
    }
}

object PinpointWidget {
    const val ACTION_TELEPORT_LAST = "io.github.brunoalumn.pinpoint.widget.TELEPORT_LAST"
    const val ACTION_TELEPORT_FAVORITE = "io.github.brunoalumn.pinpoint.widget.TELEPORT_FAVORITE"
    const val ACTION_PAUSE = "io.github.brunoalumn.pinpoint.widget.PAUSE"
    const val ACTION_RESUME = "io.github.brunoalumn.pinpoint.widget.RESUME"
    const val ACTION_STOP = "io.github.brunoalumn.pinpoint.widget.STOP"
    const val EXTRA_FAVORITE_ID = "favorite_id"

    private const val DEFAULT_WIDTH_DP = 280
    private const val DEFAULT_HEIGHT_DP = 120
    private const val REQ_OPEN_APP = 100
    private const val REQ_TELEPORT_LAST = 101
    private const val REQ_PAUSE = 102
    private const val REQ_RESUME = 103
    private const val REQ_STOP = 104
    private const val REQ_FAV_BASE = 110

    private val FAV_CONTAINERS = intArrayOf(R.id.widget_fav_0, R.id.widget_fav_1, R.id.widget_fav_2, R.id.widget_fav_3)
    private val FAV_ICONS = intArrayOf(R.id.widget_fav_icon_0, R.id.widget_fav_icon_1, R.id.widget_fav_icon_2, R.id.widget_fav_icon_3)
    private val FAV_NAMES = intArrayOf(R.id.widget_fav_name_0, R.id.widget_fav_name_1, R.id.widget_fav_name_2, R.id.widget_fav_name_3)
    private val FAV_TAGS = intArrayOf(R.id.widget_fav_tag_0, R.id.widget_fav_tag_1, R.id.widget_fav_tag_2, R.id.widget_fav_tag_3)

    private val activeWidgetsFlow = MutableStateFlow(false)
    private val activeInitialized = AtomicBoolean(false)
    private val updateLock = Any()
    @Volatile private var lastPushedKey: WidgetSyncKey? = null

    internal fun setActive(active: Boolean) {
        activeInitialized.set(true)
        activeWidgetsFlow.value = active
        if (!active) lastPushedKey = null
    }

    fun activeWidgets(context: Context): StateFlow<Boolean> {
        if (activeInitialized.compareAndSet(false, true)) {
            activeWidgetsFlow.value = activeCount(context) > 0
        }
        return activeWidgetsFlow.asStateFlow()
    }

    fun hasActiveWidgetsCached(): Boolean = activeWidgetsFlow.value

    private fun component(context: Context) = ComponentName(context, PinpointWidgetProvider::class.java)

    fun activeCount(context: Context): Int = try {
        val manager = AppWidgetManager.getInstance(context) ?: return 0
        val count = manager.getAppWidgetIds(component(context)).size
        setActive(count > 0)
        count
    } catch (_: RuntimeException) {
        0
    }

    fun isPinSupported(context: Context): Boolean = try {
        AppWidgetManager.getInstance(context)?.isRequestPinAppWidgetSupported == true
    } catch (_: RuntimeException) {
        false
    }

    fun requestPin(context: Context): Boolean = try {
        val manager = AppWidgetManager.getInstance(context) ?: return false
        if (!manager.isRequestPinAppWidgetSupported) return false
        manager.requestPinAppWidget(component(context), null, null)
    } catch (_: RuntimeException) {
        false
    }

    fun updateAll(context: Context, force: Boolean = true) {
        synchronized(updateLock) {
            val manager = try {
                AppWidgetManager.getInstance(context)
            } catch (_: RuntimeException) {
                null
            } ?: return@synchronized
            val ids = try {
                manager.getAppWidgetIds(component(context))
            } catch (_: RuntimeException) {
                return@synchronized
            }
            if (ids.isEmpty()) {
                setActive(false)
                return@synchronized
            }
            setActive(true)
            val app = context.app
            val state = app.session.state.value
            val prefs = app.store.prefs.value
            val favorites = app.store.library.value.favorites
            val routineStatus = app.runner.status.value?.text
            val fontScale = context.resources.configuration.fontScale
            val key = WidgetState.syncKey(state, prefs, favorites, routineStatus, fontScale)
            if (!force && key == lastPushedKey) return@synchronized
            val snapshot = WidgetState.snapshot(state, prefs, favorites, routineStatus)
            var allUpdated = true
            for (id in ids) {
                val options = try {
                    manager.getAppWidgetOptions(id)
                } catch (_: RuntimeException) {
                    Bundle.EMPTY
                }
                if (!push(context, manager, id, snapshot, options)) allUpdated = false
            }
            if (allUpdated) lastPushedKey = key
        }
    }

    internal fun updateWidget(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        options: Bundle?,
    ) {
        synchronized(updateLock) {
            val app = context.app
            val state = app.session.state.value
            val prefs = app.store.prefs.value
            val favorites = app.store.library.value.favorites
            val routineStatus = app.runner.status.value?.text
            // Never overwrite lastPushedKey here so sibling widgets of different sizes still refresh on updateAll().
            push(
                context,
                manager,
                appWidgetId,
                WidgetState.snapshot(state, prefs, favorites, routineStatus),
                options ?: Bundle.EMPTY,
            )
        }
    }

    private fun push(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        snapshot: WidgetSnapshot,
        options: Bundle,
    ): Boolean {
        val config = context.resources.configuration
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (widthDp, heightDp) = WidgetState.resolveSizeDp(
            minWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0),
            minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0),
            maxWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0),
            maxHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0),
            landscape = landscape,
            defaultWidthDp = DEFAULT_WIDTH_DP,
            defaultHeightDp = DEFAULT_HEIGHT_DP,
        )
        val views = buildRemoteViews(context, snapshot, widthDp, heightDp, config.fontScale)
        return try {
            manager.updateAppWidget(appWidgetId, views)
            true
        } catch (_: RuntimeException) {
            // Launcher or widget host may be transiently unavailable.
            false
        }
    }

    internal fun buildRemoteViews(
        context: Context,
        snapshot: WidgetSnapshot,
        minWidthDp: Int,
        minHeightDp: Int,
        fontScale: Float = 1f,
    ): RemoteViews {
        val mode = WidgetState.layoutMode(minWidthDp, minHeightDp, fontScale)
        val layoutRes = when (mode) {
            WidgetLayoutMode.COMPACT -> R.layout.widget_pinpoint_compact
            WidgetLayoutMode.MEDIUM -> R.layout.widget_pinpoint_medium
            WidgetLayoutMode.TALL -> R.layout.widget_pinpoint_tall
        }
        val views = RemoteViews(context.packageName, layoutRes)
        val openPending = openAppIntent(context)

        views.setContentDescription(R.id.widget_header, WidgetState.headerContentDescription(snapshot))
        views.setOnClickPendingIntent(R.id.widget_header, openPending)

        // Status badge + pin icon colors follow Pinpoint's semantic palette.
        val (pinTint, badgeBg, badgeTextColor) = when (snapshot.status) {
            WidgetStatus.ACTIVE -> Triple(
                R.color.widget_simulated,
                R.drawable.widget_badge_active,
                R.color.widget_on_simulated_container,
            )
            WidgetStatus.PAUSED -> Triple(
                R.color.widget_paused,
                R.drawable.widget_badge_paused,
                R.color.widget_on_paused_container,
            )
            WidgetStatus.READY -> Triple(
                R.color.widget_primary,
                R.drawable.widget_badge_ready,
                R.color.widget_on_primary_container,
            )
            WidgetStatus.EMPTY -> Triple(
                R.color.widget_on_surface_variant,
                R.drawable.widget_badge_empty,
                R.color.widget_on_surface_variant,
            )
        }

        val chrome = WidgetState.headerChrome(minWidthDp, fontScale)
        views.setViewVisibility(R.id.widget_pin_icon, if (chrome.showPinIcon) View.VISIBLE else View.GONE)
        views.applyIconTint(context, R.id.widget_pin_icon, pinTint)
        views.setViewVisibility(R.id.widget_badge, if (chrome.showBadge) View.VISIBLE else View.GONE)
        views.setTextViewText(R.id.widget_badge, snapshot.badgeLabel)
        views.setInt(R.id.widget_badge, "setBackgroundResource", badgeBg)
        views.applyTextColor(context, R.id.widget_badge, badgeTextColor)
        views.setTextViewText(R.id.widget_title, snapshot.title)
        views.setTextViewText(R.id.widget_subtitle, WidgetState.subtitleForWidth(snapshot, minWidthDp, fontScale))
        views.setViewVisibility(
            R.id.widget_subtitle,
            if (WidgetState.roomForSubtitle(mode, minHeightDp, fontScale)) View.VISIBLE else View.GONE,
        )
        views.setViewVisibility(
            R.id.widget_primary_pill_label,
            if (chrome.showPrimaryPillLabel) View.VISIBLE else View.GONE,
        )

        // Primary action controls
        when (val action = snapshot.primaryAction) {
            WidgetPrimaryAction.Pause -> {
                views.setViewVisibility(R.id.widget_primary_pill, View.GONE)
                views.setViewVisibility(R.id.widget_btn_pause_resume, View.VISIBLE)
                views.setInt(R.id.widget_btn_pause_resume, "setBackgroundResource", R.drawable.widget_btn_pause)
                views.setImageViewResource(R.id.widget_icon_pause_resume, R.drawable.ic_widget_pause)
                views.applyIconTint(context, R.id.widget_icon_pause_resume, R.color.widget_on_simulated_container)
                views.setContentDescription(R.id.widget_btn_pause_resume, context.getString(R.string.widget_pause))
                views.setOnClickPendingIntent(R.id.widget_btn_pause_resume, actionIntent(context, ACTION_PAUSE, REQ_PAUSE))
            }
            WidgetPrimaryAction.Resume -> {
                views.setViewVisibility(R.id.widget_primary_pill, View.GONE)
                views.setViewVisibility(R.id.widget_btn_pause_resume, View.VISIBLE)
                views.setInt(R.id.widget_btn_pause_resume, "setBackgroundResource", R.drawable.widget_btn_resume)
                views.setImageViewResource(R.id.widget_icon_pause_resume, R.drawable.ic_widget_play)
                views.applyIconTint(context, R.id.widget_icon_pause_resume, R.color.widget_on_paused_container)
                views.setContentDescription(R.id.widget_btn_pause_resume, context.getString(R.string.widget_resume))
                views.setOnClickPendingIntent(R.id.widget_btn_pause_resume, actionIntent(context, ACTION_RESUME, REQ_RESUME))
            }
            WidgetPrimaryAction.TeleportLast -> {
                views.setViewVisibility(R.id.widget_btn_pause_resume, View.GONE)
                views.setViewVisibility(R.id.widget_primary_pill, View.VISIBLE)
                views.setImageViewResource(R.id.widget_primary_pill_icon, R.drawable.ic_pin)
                views.applyIconTint(context, R.id.widget_primary_pill_icon, R.color.widget_on_primary)
                views.setTextViewText(R.id.widget_primary_pill_label, context.getString(R.string.widget_teleport))
                views.setContentDescription(R.id.widget_primary_pill, "Teleport to ${snapshot.title}")
                views.setOnClickPendingIntent(R.id.widget_primary_pill, actionIntent(context, ACTION_TELEPORT_LAST, REQ_TELEPORT_LAST))
            }
            is WidgetPrimaryAction.TeleportFavorite -> {
                views.setViewVisibility(R.id.widget_btn_pause_resume, View.GONE)
                views.setViewVisibility(R.id.widget_primary_pill, View.VISIBLE)
                views.setImageViewResource(R.id.widget_primary_pill_icon, R.drawable.ic_pin)
                views.applyIconTint(context, R.id.widget_primary_pill_icon, R.color.widget_on_primary)
                views.setTextViewText(R.id.widget_primary_pill_label, context.getString(R.string.widget_teleport))
                views.setContentDescription(R.id.widget_primary_pill, "Teleport to ${snapshot.title}")
                views.setOnClickPendingIntent(R.id.widget_primary_pill, favoriteIntent(context, action.id, REQ_TELEPORT_LAST))
            }
            WidgetPrimaryAction.OpenApp -> {
                views.setViewVisibility(R.id.widget_btn_pause_resume, View.GONE)
                views.setViewVisibility(R.id.widget_primary_pill, View.VISIBLE)
                views.setImageViewResource(R.id.widget_primary_pill_icon, R.drawable.ic_pin)
                views.applyIconTint(context, R.id.widget_primary_pill_icon, R.color.widget_on_primary)
                views.setTextViewText(R.id.widget_primary_pill_label, context.getString(R.string.widget_open))
                views.setContentDescription(R.id.widget_primary_pill, "Open Pinpoint")
                views.setOnClickPendingIntent(R.id.widget_primary_pill, openPending)
            }
        }

        if (snapshot.showStop) {
            views.setViewVisibility(R.id.widget_btn_stop, View.VISIBLE)
            views.applyIconTint(context, R.id.widget_icon_stop, R.color.widget_on_stop_container)
            views.setContentDescription(R.id.widget_btn_stop, context.getString(R.string.widget_stop))
            views.setOnClickPendingIntent(R.id.widget_btn_stop, actionIntent(context, ACTION_STOP, REQ_STOP))
        } else {
            views.setViewVisibility(R.id.widget_btn_stop, View.GONE)
        }

        if (mode != WidgetLayoutMode.COMPACT) {
            bindRouteProgress(views, snapshot, WidgetState.roomForProgress(mode, minHeightDp, fontScale))
            bindFavorites(context, views, snapshot, mode, WidgetState.favoriteSlots(minWidthDp, mode, fontScale), chrome.showFavoriteTags, openPending)
        }

        return views
    }

    private fun bindRouteProgress(views: RemoteViews, snapshot: WidgetSnapshot, fits: Boolean) {
        val progress = snapshot.routeProgress.takeIf { fits }
        if (progress == null) {
            views.setViewVisibility(R.id.widget_progress_active, View.GONE)
            views.setViewVisibility(R.id.widget_progress_paused, View.GONE)
            return
        }
        val paused = snapshot.status == WidgetStatus.PAUSED
        views.setViewVisibility(R.id.widget_progress_active, if (paused) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.widget_progress_paused, if (paused) View.VISIBLE else View.GONE)
        val barId = if (paused) R.id.widget_progress_paused else R.id.widget_progress_active
        views.setProgressBar(barId, 100, progress.coerceIn(0, 100), false)
    }

    private fun bindFavorites(
        context: Context,
        views: RemoteViews,
        snapshot: WidgetSnapshot,
        mode: WidgetLayoutMode,
        slots: List<Int>,
        showFavoriteTags: Boolean,
        openPending: PendingIntent,
    ) {
        val visibleFavs = snapshot.favorites.take(slots.size)
        if (visibleFavs.isEmpty()) {
            views.setViewVisibility(R.id.widget_favorites_row, View.GONE)
            if (mode == WidgetLayoutMode.TALL) {
                views.setViewVisibility(R.id.widget_favorites_row_2, View.GONE)
            }
            views.setViewVisibility(R.id.widget_favorites_empty, View.VISIBLE)
            views.setOnClickPendingIntent(R.id.widget_favorites_empty, openPending)
            return
        }

        views.setViewVisibility(R.id.widget_favorites_empty, View.GONE)
        views.setViewVisibility(R.id.widget_favorites_row, View.VISIBLE)
        if (mode == WidgetLayoutMode.TALL) {
            views.setViewVisibility(R.id.widget_favorites_row_2, if (slots.take(visibleFavs.size).any { it >= 2 }) View.VISIBLE else View.GONE)
        }

        val slotLimit = if (mode == WidgetLayoutMode.TALL) 4 else 3
        for (i in 0 until slotLimit) {
            val fav = slots.indexOf(i).takeIf { it >= 0 }?.let(visibleFavs::getOrNull)
            val containerId = FAV_CONTAINERS[i]
            if (fav == null) {
                // Keep row symmetry in tall 2x2 when there is an odd number of favorites (1 or 3).
                val invisibleForSymmetry = mode == WidgetLayoutMode.TALL && i in slots && (i == 1 && visibleFavs.size == 1 || i == 3 && visibleFavs.size == 3)
                views.setViewVisibility(containerId, if (invisibleForSymmetry) View.INVISIBLE else View.GONE)
                continue
            }
            views.setViewVisibility(containerId, View.VISIBLE)
            val paused = snapshot.status == WidgetStatus.PAUSED
            val bgRes = when {
                fav.active && paused -> R.drawable.widget_chip_paused_bg
                fav.active -> R.drawable.widget_chip_active_bg
                else -> R.drawable.widget_chip_bg
            }
            val iconTint = when {
                fav.active && paused -> R.color.widget_on_paused_container
                fav.active -> R.color.widget_on_simulated_container
                else -> R.color.widget_primary
            }
            val nameColor = when {
                fav.active && paused -> R.color.widget_on_paused_container
                fav.active -> R.color.widget_on_simulated_container
                else -> R.color.widget_on_surface
            }
            val tagColor = when {
                fav.active && paused -> R.color.widget_on_paused_container
                fav.active -> R.color.widget_on_simulated_container
                else -> R.color.widget_on_surface_variant
            }
            views.setInt(containerId, "setBackgroundResource", bgRes)
            views.applyIconTint(context, FAV_ICONS[i], iconTint)
            views.setTextViewText(FAV_NAMES[i], fav.name)
            views.applyTextColor(context, FAV_NAMES[i], nameColor)
            views.setContentDescription(containerId, WidgetState.favoriteContentDescription(fav))
            views.setOnClickPendingIntent(containerId, favoriteIntent(context, fav.id, REQ_FAV_BASE + i))

            if (mode == WidgetLayoutMode.TALL) {
                val tag = if (showFavoriteTags) fav.tag else null
                if (tag != null) {
                    views.setViewVisibility(FAV_TAGS[i], View.VISIBLE)
                    views.setTextViewText(FAV_TAGS[i], tag)
                    views.applyTextColor(context, FAV_TAGS[i], tagColor)
                } else {
                    views.setViewVisibility(FAV_TAGS[i], View.GONE)
                }
            }
        }
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            REQ_OPEN_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, PinpointWidgetActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun favoriteIntent(context: Context, favoriteId: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, PinpointWidgetActionReceiver::class.java)
            .setAction(ACTION_TELEPORT_FAVORITE)
            .putExtra(EXTRA_FAVORITE_ID, favoriteId)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun RemoteViews.applyTextColor(context: Context, viewId: Int, @ColorRes colorRes: Int) {
        if (Build.VERSION.SDK_INT >= 31) {
            setColor(viewId, "setTextColor", colorRes)
        } else {
            setTextColor(viewId, ContextCompat.getColor(context, colorRes))
        }
    }

    private fun RemoteViews.applyIconTint(context: Context, viewId: Int, @ColorRes colorRes: Int) {
        if (Build.VERSION.SDK_INT >= 31) {
            setColorStateList(viewId, "setImageTintList", colorRes)
        } else {
            setInt(viewId, "setColorFilter", ContextCompat.getColor(context, colorRes))
        }
    }
}
