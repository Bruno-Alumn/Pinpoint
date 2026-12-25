package io.github.brunoalumn.pinpoint

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import io.github.brunoalumn.pinpoint.auto.Automation
import io.github.brunoalumn.pinpoint.auto.RoutineRunner
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.RealLocation
import io.github.brunoalumn.pinpoint.map.OfflineMapCache
import io.github.brunoalumn.pinpoint.map.OfflineTileDownloader
import io.github.brunoalumn.pinpoint.map.TileLoader
import io.github.brunoalumn.pinpoint.mock.MockAccess
import io.github.brunoalumn.pinpoint.mock.MockController
import io.github.brunoalumn.pinpoint.mock.MockProviders
import io.github.brunoalumn.pinpoint.mock.MockSession
import io.github.brunoalumn.pinpoint.net.Buildings
import io.github.brunoalumn.pinpoint.net.Directions
import io.github.brunoalumn.pinpoint.net.Elevation
import io.github.brunoalumn.pinpoint.net.Geocoder
import io.github.brunoalumn.pinpoint.net.RoutePlanner
import io.github.brunoalumn.pinpoint.net.SharedLocationResolver
import io.github.brunoalumn.pinpoint.widget.PinpointWidget
import io.github.brunoalumn.pinpoint.widget.WidgetState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

class PinpointApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store by lazy {
        PinpointStore(File(filesDir, "store"), Executors.newSingleThreadExecutor { Thread(it, "store") })
    }
    val session = MockSession()

    // Losing access mid-session leaves the last fix behind, and only an app with access may remove it.
    val access by lazy {
        MockAccess(this) { if (!session.state.value.active) MockProviders(this).clearLeftovers() }
    }
    val realLocation by lazy { RealLocation(this) }
    val controller by lazy { MockController(this, session, store, access) { runner.cancel() } }
    val automation by lazy { Automation(this) }
    val runner by lazy { RoutineRunner(automation, scope) }
    val tileCache by lazy {
        DiskTileCache(File(cacheDir, "tiles"), maxBytes = OfflineMapCache.limitBytes(store.prefs.value.settings.mapCacheLimitMb))
    }
    val tiles by lazy { TileLoader(tileCache) }
    val offlineDownloader by lazy { OfflineTileDownloader(tileCache) }
    val elevation by lazy { Elevation(this, tileCache) }
    val geocoder by lazy { Geocoder() }
    val planner by lazy { RoutePlanner() }
    val directions by lazy { Directions() }
    val buildings by lazy { Buildings() }
    val shares by lazy { SharedLocationResolver(geocoder) }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            if (!session.state.value.active) MockProviders(this@PinpointApp).clearLeftovers()
        }
        scope.launch {
            store.library.map { it.routines }.distinctUntilChanged().collect(automation::schedule)
        }
        scope.launch(Dispatchers.IO) {
            // tileCache already initializes with the current limit; only react to subsequent changes so cold start stays lazy.
            store.prefs.map { it.settings.mapCacheLimitMb }.distinctUntilChanged().drop(1).collect { limitMb ->
                tileCache.setMaxBytes(OfflineMapCache.limitBytes(limitMb))
            }
        }
        scope.launch(Dispatchers.Default) {
            PinpointWidget.activeWidgets(this@PinpointApp).collectLatest { hasWidgets ->
                if (!hasWidgets) return@collectLatest
                combine(session.state, store.prefs, store.library, runner.status) { state, prefs, library, routine ->
                    WidgetState.syncKey(state, prefs, library.favorites, routine?.text)
                }.distinctUntilChanged().collect {
                    PinpointWidget.updateAll(this@PinpointApp)
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (PinpointWidget.hasActiveWidgetsCached()) PinpointWidget.updateAll(this)
    }
}

val Context.app: PinpointApp get() = applicationContext as PinpointApp
