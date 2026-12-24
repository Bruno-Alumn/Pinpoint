package io.github.brunoalumn.pinpoint.mock

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.SystemClock
import io.github.brunoalumn.pinpoint.core.LatLng

/** The fully dressed fix that goes to Android. */
class OutgoingFix(
    val position: LatLng,
    val accuracyM: Double,
    /** Null while the ground height is still being looked up, like a receiver without a 3D fix. */
    val altitudeM: Double?,
    val bearing: Double,
    val speedMps: Double,
)

/** Stands in for the system's location providers while a session runs. */
class MockProviders(context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val active = mutableSetOf<String>()
    private var closed = false

    /** Throws [SecurityException] when Pinpoint is not the selected mock location app. */
    @Synchronized
    fun push(fix: OutgoingFix) {
        if (closed) return
        if (active.isEmpty()) install()
        val time = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        var failed: MutableList<String>? = null
        for (provider in active) {
            val location = location(provider, fix, time, elapsed)
            try {
                manager.setTestProviderLocation(provider, location)
            } catch (_: IllegalArgumentException) {
                // Something else removed the test provider; re-install after iterating.
                (failed ?: ArrayList<String>(1).also { failed = it }).add(provider)
            }
        }
        failed?.forEach { provider ->
            val location = location(provider, fix, time, elapsed)
            try {
                add(provider)
                manager.setTestProviderLocation(provider, location)
            } catch (e: SecurityException) {
                throw e
            } catch (_: RuntimeException) {
                // This provider is no longer mockable on this build; keep feeding the rest.
                active -= provider
            }
        }
    }

    /** Hands the providers back, so real fixes flow again. */
    @Synchronized
    fun remove() {
        if (active.isEmpty()) return
        active.forEach(::removeQuietly)
        active.clear()
    }

    /** Removes the providers for good. A push still in flight can no longer bring them back. */
    @Synchronized
    fun close() {
        closed = true
        remove()
    }

    /**
     * Android keeps test providers alive when the app that made them dies, which would leave the
     * phone stuck at the last mock position. Every process start clears them.
     */
    @Synchronized
    fun clearLeftovers() {
        removeQuietly(LocationManager.GPS_PROVIDER)
        removeQuietly(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) removeQuietly(LocationManager.FUSED_PROVIDER)
    }

    private fun install() {
        val candidates = buildList {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
        }
        var lastError: RuntimeException? = null
        for (provider in candidates) {
            try {
                add(provider)
            } catch (e: SecurityException) {
                throw e
            } catch (e: RuntimeException) {
                // Some builds refuse to mock fused or network providers; keep whichever succeed.
                active -= provider
                lastError = e
            }
        }
        if (active.isEmpty() && lastError != null) throw lastError
    }

    private fun add(provider: String) {
        // A killed process can leave its test provider behind.
        removeQuietly(provider)
        val satellite = provider == LocationManager.GPS_PROVIDER
        if (Build.VERSION.SDK_INT >= 31) {
            manager.addTestProvider(
                provider,
                ProviderProperties.Builder()
                    .setHasSatelliteRequirement(satellite)
                    .setHasNetworkRequirement(!satellite)
                    .setHasAltitudeSupport(true)
                    .setHasSpeedSupport(true)
                    .setHasBearingSupport(true)
                    .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                    .setAccuracy(ProviderProperties.ACCURACY_FINE)
                    .build(),
            )
        } else {
            // Criteria.POWER_LOW and Criteria.ACCURACY_FINE are both 1.
            @Suppress("DEPRECATION", "WrongConstant")
            manager.addTestProvider(provider, !satellite, satellite, false, false, true, true, true, 1, 1)
        }
        manager.setTestProviderEnabled(provider, true)
        active += provider
    }

    private fun removeQuietly(provider: String) {
        try {
            manager.removeTestProvider(provider)
        } catch (_: IllegalArgumentException) {
            // Was not installed.
        } catch (_: SecurityException) {
            // Mock access was revoked; Android has already dropped the provider's fixes.
        }
    }

    private fun location(provider: String, fix: OutgoingFix, time: Long, elapsed: Long) = Location(provider).apply {
        latitude = fix.position.lat
        longitude = fix.position.lng
        accuracy = fix.accuracyM.toFloat()
        fix.altitudeM?.let {
            altitude = it
            verticalAccuracyMeters = (fix.accuracyM * 1.5).toFloat()
        }
        bearing = fix.bearing.toFloat()
        speed = fix.speedMps.toFloat()
        speedAccuracyMetersPerSecond = 0.5f
        bearingAccuracyDegrees = if (fix.speedMps > 0) 8f else 45f
        this.time = time
        elapsedRealtimeNanos = elapsed
    }
}
