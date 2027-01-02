package io.github.brunoalumn.pinpoint

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.PowerManager
import android.os.SystemClock
import io.github.brunoalumn.pinpoint.auto.Automation
import io.github.brunoalumn.pinpoint.auto.RoutineRunner
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.DraftTrackFile
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.RealLocation
import io.github.brunoalumn.pinpoint.map.OfflineMapCache
import io.github.brunoalumn.pinpoint.map.OfflineRegionPlanner
import io.github.brunoalumn.pinpoint.map.OfflineTileDownloader
import io.github.brunoalumn.pinpoint.map.TileLoader
import io.github.brunoalumn.pinpoint.mock.MockAccess
import io.github.brunoalumn.pinpoint.mock.MockController
import io.github.brunoalumn.pinpoint.mock.MockProviders
import io.github.brunoalumn.pinpoint.mock.MockSession
import io.github.brunoalumn.pinpoint.mock.PinpointTileService
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.net.Buildings
import io.github.brunoalumn.pinpoint.net.Directions
import io.github.brunoalumn.pinpoint.net.Elevation
import io.github.brunoalumn.pinpoint.net.Geocoder
import io.github.brunoalumn.pinpoint.net.RoutePlanner
import io.github.brunoalumn.pinpoint.net.SharedLocationResolver
import io.github.brunoalumn.pinpoint.widget.PinpointWidget
import io.github.brunoalumn.pinpoint.widget.WidgetState
import io.github.brunoalumn.pinpoint.widget.WidgetSyncKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.Executors

class PinpointApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store by lazy {
        PinpointStore(File(filesDir, "store"), Executors.newSingleThreadExecutor { Thread(it, "store") })
    }
    val draftTrack by lazy { DraftTrackFile(File(noBackupFilesDir, "draft-track.json")) }
    val session = MockSession()

    // Losing access mid-session leaves the last fix behind, and only an app with access may remove it.
    val access by lazy {
        MockAccess(this) { MockProviders(this).clearLeftovers { !session.state.value.active } }
    }
    val realLocation by lazy { RealLocation(this) }
    val controller by lazy { MockController(this, session, store, access) { runner.cancel() } }
    val automation by lazy { Automation(this) }
    val runner by lazy { RoutineRunner(automation, scope) }
    val tileCache by lazy {
        DiskTileCache(
            tileFolder(),
            maxBytes = OfflineMapCache.limitBytes(store.prefs.value.settings.mapCacheLimitMb),
            initiallySaved = { OfflineRegionPlanner.tilePaths(store.prefs.value.offlineRegions) },
        )
    }

    /** Out of reach of Android, which empties the cache folder when storage runs low, saved areas included. */
    private fun tileFolder(): File {
        val folder = File(noBackupFilesDir, "tiles")
        val before = File(cacheDir, "tiles")
        return if (folder.exists() || !before.exists() || before.renameTo(folder)) folder else before
    }

    private val tilesDelegate = lazy { TileLoader(tileCache) }
    val tiles by tilesDelegate
    val offlineDownloader by lazy { OfflineTileDownloader(tileCache) }
    private val elevationDelegate = lazy { Elevation(this, tileCache) }
    val elevation by elevationDelegate
    val geocoder by lazy { Geocoder() }
    val planner by lazy { RoutePlanner() }
    val directions by lazy { Directions() }
    val buildings by lazy { Buildings() }
    val shares by lazy { SharedLocationResolver(geocoder) }

    /** Serializes offline region writes, deletions, cache clears, and limit changes across ViewModels. */
    internal val cacheOpMutex = Mutex()
    @Volatile internal var pendingRemovalJob: Job? = null

    private data class TileSyncKey(
        val active: Boolean,
        val paused: Boolean,
        val name: String,
        val modeLabel: String,
        val lastPlace: String?,
        val firstFav: String?,
    )

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            // A service that Android restarts takes the providers over at once, with no real fix in between.
            if (store.prefs.value.injecting) delay(RESTART_GRACE_MS)
            MockProviders(this@PinpointApp).clearLeftovers { !session.state.value.active }
            controller.settle()
        }
        scope.launch {
            store.library.map { it.routines }.distinctUntilChanged().collect(automation::schedule)
        }
        scope.launch(Dispatchers.IO) {
            // tileCache already initializes with the current limit; only react to subsequent changes so cold start stays lazy.
            store.prefs.map { it.settings.mapCacheLimitMb }.distinctUntilChanged().drop(1).collect {
                cacheOpMutex.withLock {
                    val bytes = OfflineMapCache.limitBytes(store.prefs.value.settings.mapCacheLimitMb)
                    if (bytes >= tileCache.maxBytes || tileCache.stats().savedBytes <= bytes) {
                        tileCache.setMaxBytes(bytes)
                    }
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            store.prefs.map { it.offlineRegions }.distinctUntilChanged().drop(1).collect {
                cacheOpMutex.withLock {
                    tileCache.keepSaved(OfflineRegionPlanner.tilePaths(store.prefs.value.offlineRegions))
                }
            }
        }
        scope.launch(Dispatchers.Default) {
            PinpointWidget.activeWidgets(this@PinpointApp).collectLatest { hasWidgets ->
                if (!hasWidgets) return@collectLatest
                combine(session.state, store.prefs, store.library, runner.status) { state, prefs, library, routine ->
                    WidgetState.syncKey(state, prefs, library.favorites, routine?.text, resources.configuration.fontScale)
                }.distinctUntilChanged().let { keys ->
                    val power = getSystemService(PowerManager::class.java)
                    var shown: WidgetSyncKey? = null
                    var shownAt = 0L
                    keys.collectLatest { key ->
                        delay(shownAt + WidgetState.refreshGapMs(shown, key, power.isInteractive) - SystemClock.elapsedRealtime())
                        PinpointWidget.updateAll(this@PinpointApp, force = false)
                        shown = key
                        shownAt = SystemClock.elapsedRealtime()
                    }
                }
            }
        }
        scope.launch(Dispatchers.Default) {
            combine(
                session.state.map { s ->
                    TileSyncKey(s.active, s.run == RunState.PAUSED, s.name, s.modeLabel, null, null)
                }.distinctUntilChanged(),
                store.prefs.map { p -> p.lastPlace?.name }.distinctUntilChanged(),
                store.library.map { l -> l.favorites.firstOrNull()?.name }.distinctUntilChanged(),
            ) { s, last, firstFav ->
                s.copy(lastPlace = last, firstFav = firstFav)
            }.distinctUntilChanged().collect {
                PinpointTileService.requestSync(this@PinpointApp)
            }
        }
    }

    /** Runs short broadcast/widget work off the main thread so cold-start store I/O never blocks UI. */
    internal fun runInBackground(block: () -> Unit) {
        scope.launch(Dispatchers.IO) { block() }
    }

    /** Runs cleanup work that must outlive a finishing screen (e.g. removing deleted offline map tiles). */
    internal fun launchInBackground(block: suspend CoroutineScope.() -> Unit) =
        scope.launch(Dispatchers.IO, block = block)

    /** One at a time and in order, so an older draft can never overwrite a newer one. */
    internal val draftDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** Outlives the screen, which is stopping when the draft is written. */
    internal fun updateDraftTrack(block: DraftTrackFile.() -> Unit) {
        scope.launch(draftDispatcher) { draftTrack.block() }
    }

    /** Refreshes pinned widgets off the main thread, deduplicated against the last pushed snapshot. */
    fun requestWidgetRefresh(force: Boolean = false) {
        scope.launch(Dispatchers.Default) {
            PinpointWidget.updateAll(this@PinpointApp, force = force)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (PinpointWidget.hasActiveWidgetsCached()) requestWidgetRefresh(force = true)
        PinpointTileService.requestSync(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (trimActionForLevel(level)) {
            TrimAction.NONE -> Unit
            TrimAction.TILES_ONLY -> if (tilesDelegate.isInitialized()) tiles.clearCache()
            TrimAction.TILES_AND_ELEVATION -> {
                if (tilesDelegate.isInitialized()) tiles.clearCache()
                if (elevationDelegate.isInitialized()) elevation.clearMemory()
            }
        }
    }

    internal enum class TrimAction { NONE, TILES_ONLY, TILES_AND_ELEVATION }

    internal companion object {
        /** Starting up can be slow on a phone that has just run out of memory. */
        private const val RESTART_GRACE_MS = 5_000L
        internal fun trimActionForLevel(level: Int): TrimAction = when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> TrimAction.TILES_AND_ELEVATION
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> TrimAction.TILES_ONLY
            else -> TrimAction.NONE
        }
    }
}

val Context.app: PinpointApp get() = applicationContext as PinpointApp
