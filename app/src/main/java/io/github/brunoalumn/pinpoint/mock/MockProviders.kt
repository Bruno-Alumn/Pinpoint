package io.github.brunoalumn.pinpoint.mock

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.SystemClock
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng

/** The fully dressed fix that goes to Android. */
class OutgoingFix(
    val position: LatLng,
    val accuracyM: Double,
    /** Null while the ground height is still being looked up, like a receiver without a 3D fix. */
    val altitudeM: Double?,
    val bearing: Double,
    val speedMps: Double,
    val indoors: Boolean = false,
    val hasBearing: Boolean = speedMps.isFinite() && speedMps > 0.05,
    /** Orthometric height above mean sea level (metres), populated on Android 14+ alongside WGS84 [altitudeM]. */
    val mslAltitudeM: Double? = null,
)

/** Realistic, sanitized GNSS accuracy & motion metadata derived for Android [Location] objects. */
internal data class FixMetadata(
    val accuracyM: Float,
    val altitudeM: Double?,
    val verticalAccuracyM: Float?,
    val bearingDeg: Float,
    val bearingAccuracyDeg: Float,
    val speedMps: Float,
    val speedAccuracyMps: Float,
    val hasBearing: Boolean = true,
    val mslAltitudeM: Double? = null,
    val mslAltitudeAccuracyM: Float? = null,
)

/** Stands in for the system's location providers while a session runs. */
class MockProviders(context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val active = mutableSetOf<String>()
    /** Providers that broke while in use, and when to try them again. */
    private val broken = BrokenProviders()
    private var closed = false

    /** Throws [SecurityException] when Pinpoint is not the selected mock location app. */
    fun push(fix: OutgoingFix) {
        if (!Geo.isValid(fix.position.lat, fix.position.lng)) return
        val meta = computeFixMetadata(fix)
        synchronized(providerLock) {
            if (closed) return
            val fresh = active.isEmpty()
            if (fresh) install()
            val (time, elapsed) = processClock.next(
                rawTimeMs = System.currentTimeMillis(),
                rawElapsedNanos = SystemClock.elapsedRealtimeNanos(),
            )
            if (fresh) (candidates - active).forEach { broken.add(it, elapsed) }
            broken.due(elapsed).forEach { provider ->
                try {
                    add(provider)
                } catch (e: SecurityException) {
                    throw e
                } catch (_: RuntimeException) {
                    broken.add(provider, elapsed)
                }
            }
            var failed: MutableList<String>? = null
            for (provider in active) {
                val location = location(provider, fix, meta, time, elapsed)
                try {
                    manager.setTestProviderLocation(provider, location)
                } catch (e: SecurityException) {
                    active.forEach(::removeQuietly)
                    active.clear()
                    throw e
                } catch (_: IllegalArgumentException) {
                    // Something else removed the test provider; re-install after iterating.
                    (failed ?: ArrayList<String>(1).also { failed = it }).add(provider)
                }
            }
            failed?.forEach { provider ->
                val location = location(provider, fix, meta, time, elapsed)
                try {
                    add(provider)
                    manager.setTestProviderLocation(provider, location)
                } catch (e: SecurityException) {
                    active.forEach(::removeQuietly)
                    active.clear()
                    throw e
                } catch (_: RuntimeException) {
                    // Keep feeding the rest. Apps that use this one see the real location until it is back.
                    active -= provider
                    broken.add(provider, elapsed)
                }
            }
        }
    }

    /** Hands the providers back, so real fixes flow again. */
    fun remove() {
        synchronized(providerLock) {
            broken.clear()
            if (active.isEmpty()) return
            active.forEach(::removeQuietly)
            active.clear()
        }
    }

    /** Removes the providers for good. A push still in flight can no longer bring them back. */
    fun close() {
        synchronized(providerLock) {
            closed = true
            if (active.isEmpty()) return
            active.forEach(::removeQuietly)
            active.clear()
        }
    }

    /**
     * Android keeps test providers alive when the app that made them dies, which would leave the
     * phone stuck at the last mock position. Every process start clears them unless a session has
     * already activated under the shared provider lock.
     */
    fun clearLeftovers(shouldClear: () -> Boolean = { true }) {
        runClearLeftoversIfAllowed(shouldClear) {
            removeQuietly(LocationManager.GPS_PROVIDER)
            removeQuietly(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= 31) removeQuietly(LocationManager.FUSED_PROVIDER)
        }
    }

    private val candidates = buildList {
        add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
    }

    private fun install() {
        broken.clear()
        runInstallProviders(
            candidates = candidates,
            addProvider = { provider ->
                try {
                    add(provider)
                } catch (e: RuntimeException) {
                    active -= provider
                    throw e
                }
            },
            rollbackAll = {
                active.forEach(::removeQuietly)
                active.clear()
            },
        )
    }

    private fun add(provider: String) {
        val satellite = provider == LocationManager.GPS_PROVIDER
        runAddProvider(
            // A killed process can leave its test provider behind.
            removeQuietly = { removeQuietly(provider) },
            addProvider = {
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
            },
            enableProvider = { manager.setTestProviderEnabled(provider, true) },
            onActive = { active += provider },
        )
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

    private fun location(provider: String, fix: OutgoingFix, meta: FixMetadata, time: Long, elapsed: Long): Location {
        return Location(provider).apply {
            latitude = fix.position.lat
            longitude = fix.position.lng
            accuracy = meta.accuracyM
            if (meta.altitudeM != null && meta.verticalAccuracyM != null) {
                altitude = meta.altitudeM
                verticalAccuracyMeters = meta.verticalAccuracyM
                if (Build.VERSION.SDK_INT >= 34 && meta.mslAltitudeM != null && meta.mslAltitudeAccuracyM != null) {
                    mslAltitudeMeters = meta.mslAltitudeM
                    mslAltitudeAccuracyMeters = meta.mslAltitudeAccuracyM
                }
            }
            if (meta.hasBearing) {
                bearing = meta.bearingDeg
                bearingAccuracyDegrees = meta.bearingAccuracyDeg
            }
            speed = meta.speedMps
            speedAccuracyMetersPerSecond = meta.speedAccuracyMps
            this.time = time
            elapsedRealtimeNanos = elapsed
        }
    }

    internal class BrokenProviders {
        private val retryAt = HashMap<String, Long>()

        fun add(provider: String, nowNanos: Long) {
            retryAt[provider] = nowNanos + RETRY_NANOS
        }

        /** Hands out the providers whose time has come. Those that still fail have to be added again. */
        fun due(nowNanos: Long): List<String> {
            if (retryAt.isEmpty()) return emptyList()
            return retryAt.filterValues { it <= nowNanos }.keys.toList().onEach(retryAt::remove)
        }

        fun clear() = retryAt.clear()

        companion object {
            const val RETRY_NANOS = 5_000_000_000L
        }
    }

    internal class MonotonicClock {
        private var lastTimeMs = 0L
        private var lastElapsedNanos = 0L

        fun next(rawTimeMs: Long, rawElapsedNanos: Long): Pair<Long, Long> {
            val pair = monotonicTimestamps(rawTimeMs, rawElapsedNanos, lastTimeMs, lastElapsedNanos)
            lastTimeMs = pair.first
            lastElapsedNanos = pair.second
            return pair
        }
    }

    internal companion object {
        /** Process-wide lock serializing test-provider install/push/remove against startup clearLeftovers(). */
        private val providerLock = Any()

        private const val MAX_CLOCK_STEP_MS = 60_000L

        /** Process-wide monotonic clock shared across service restarts (guarded by [providerLock]). */
        private val processClock = MonotonicClock()

        internal fun runClearLeftoversIfAllowed(shouldClear: () -> Boolean, clear: () -> Unit): Boolean =
            synchronized(providerLock) {
                if (!shouldClear()) return@synchronized false
                clear()
                true
            }

        /** Rolls back a newly registered test provider if enabling it throws, preventing orphan providers. */
        internal fun runAddProvider(
            removeQuietly: () -> Unit,
            addProvider: () -> Unit,
            enableProvider: () -> Unit,
            onActive: () -> Unit,
        ) {
            removeQuietly()
            addProvider()
            try {
                enableProvider()
            } catch (e: RuntimeException) {
                removeQuietly()
                throw e
            }
            onActive()
        }

        /**
         * Installs candidate mock providers, rolling back any already-installed providers atomically
         * if mock-location access is revoked mid-install ([SecurityException]).
         */
        internal fun runInstallProviders(
            candidates: List<String>,
            addProvider: (String) -> Unit,
            rollbackAll: () -> Unit,
        ): Int {
            var installed = 0
            var lastError: RuntimeException? = null
            for (provider in candidates) {
                try {
                    addProvider(provider)
                    installed++
                } catch (e: SecurityException) {
                    rollbackAll()
                    throw e
                } catch (e: RuntimeException) {
                    lastError = e
                }
            }
            if (installed == 0 && lastError != null) throw lastError
            return installed
        }

        /**
         * Ensures injected fix timestamps stay strictly monotonic across rapid mode handoffs,
         * Pause -> Resume cycles, and NTP backward wall-clock steps so Android FLP never drops fixes.
         * A clock that was set back by more is followed, or the time would stand still for as long.
         */
        internal fun monotonicTimestamps(
            rawTimeMs: Long,
            rawElapsedNanos: Long,
            lastTimeMs: Long,
            lastElapsedNanos: Long,
        ): Pair<Long, Long> {
            val time = if (lastTimeMs > 0L && rawTimeMs < lastTimeMs && lastTimeMs - rawTimeMs <= MAX_CLOCK_STEP_MS) lastTimeMs else rawTimeMs
            val elapsed = if (lastElapsedNanos > 0L && rawElapsedNanos <= lastElapsedNanos) {
                lastElapsedNanos + 1L
            } else {
                rawElapsedNanos
            }
            return time to elapsed
        }

        fun computeFixMetadata(fix: OutgoingFix): FixMetadata {
            val acc = if (fix.accuracyM.isFinite()) fix.accuracyM.coerceIn(1.0, 100.0).toFloat() else 5f
            val alt = fix.altitudeM?.takeIf { it.isFinite() }
            val vAcc = alt?.let {
                (acc * if (fix.indoors) 2.2f else 1.4f).coerceIn(1.5f, 150f)
            }
            val msl = if (alt != null) fix.mslAltitudeM?.takeIf { it.isFinite() } else null
            val mslAcc = if (msl != null) vAcc else null
            val spd = if (fix.speedMps.isFinite() && fix.speedMps > 0.0) fix.speedMps.toFloat() else 0f
            val speedAcc = when {
                spd <= 0.05f -> if (fix.indoors) 0.45f else 0.15f
                spd < 2.2f -> if (fix.indoors) 0.85f else 0.35f
                else -> (0.35f + spd * 0.025f).coerceAtMost(1.8f)
            }
            val brg = if (fix.bearing.isFinite()) {
                val norm = ((fix.bearing % 360.0) + 360.0) % 360.0
                if (norm >= 360.0) 0f else norm.toFloat()
            } else {
                0f
            }
            val brgAcc = when {
                spd <= 0.05f -> if (fix.indoors) 120f else 90f
                spd < 2.2f -> if (fix.indoors) 32f else 18f
                spd < 8.0f -> 10f
                else -> 5f
            }
            return FixMetadata(
                accuracyM = acc,
                altitudeM = alt,
                verticalAccuracyM = vAcc,
                bearingDeg = brg,
                bearingAccuracyDeg = brgAcc,
                speedMps = spd,
                speedAccuracyMps = speedAcc,
                hasBearing = fix.hasBearing && fix.bearing.isFinite(),
                mslAltitudeM = msl,
                mslAltitudeAccuracyM = mslAcc,
            )
        }
    }
}
