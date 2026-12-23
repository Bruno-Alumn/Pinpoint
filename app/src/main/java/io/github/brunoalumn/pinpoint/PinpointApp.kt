package io.github.brunoalumn.pinpoint

import android.app.Application
import android.content.Context
import io.github.brunoalumn.pinpoint.data.DiskTileCache
import io.github.brunoalumn.pinpoint.data.PinpointStore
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
import java.io.File
import java.util.concurrent.Executors

class PinpointApp : Application() {
    val store by lazy {
        PinpointStore(File(filesDir, "store"), Executors.newSingleThreadExecutor { Thread(it, "store") })
    }
    val session = MockSession()

    // Losing access mid-session leaves the last fix behind, and only an app with access may remove it.
    val access by lazy {
        MockAccess(this) { if (!session.state.value.active) MockProviders(this).clearLeftovers() }
    }
    val controller by lazy { MockController(this, session, store, access) }
    val tileCache by lazy { DiskTileCache(File(cacheDir, "tiles")) }
    val tiles by lazy { TileLoader(tileCache) }
    val elevation by lazy { Elevation(this, tileCache) }
    val geocoder by lazy { Geocoder() }
    val planner by lazy { RoutePlanner() }
    val directions by lazy { Directions() }
    val buildings by lazy { Buildings() }
    val shares by lazy { SharedLocationResolver(geocoder) }

    override fun onCreate() {
        super.onCreate()
        MockProviders(this).clearLeftovers()
    }
}

val Context.app: PinpointApp get() = applicationContext as PinpointApp
