package io.github.brunoalumn.pinpoint.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.core.location.LocationCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Immutable
data class RealFix(val at: LatLng, val accuracyM: Double)

/**
 * Where the phone really is, for the blue dot. Listens only while the app is on screen, and keeps
 * nothing on disk. Android marks mock fixes, so the ones Pinpoint sends out itself are left out
 * and the last real one stays.
 */
class RealLocation(private val context: Context) {
    private val manager: LocationManager? = context.getSystemService(LocationManager::class.java)
    private val _fix = MutableStateFlow<RealFix?>(null)
    val fix: StateFlow<RealFix?> = _fix.asStateFlow()

    private var listening = false
    private var listeningFine = false
    private val listener = LocationListenerCompat(::take)

    internal val hasFine: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private val hasCoarse: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    val allowed: Boolean
        get() = hasFine || hasCoarse

    /** Does nothing without the permission, or when already listening. */
    @SuppressLint("MissingPermission")
    fun start() {
        if (!allowed) {
            stop()
            _fix.value = null
            return
        }
        val fine = hasFine
        if (listening) {
            if (listeningFine == fine) return
            stop()
        }
        val mgr = manager ?: return
        val all = try {
            mgr.allProviders
        } catch (_: SecurityException) {
            return
        }
        val now = System.currentTimeMillis()
        val lastKnownProviders = if (fine) {
            all
        } else {
            all.filter {
                it == LocationManager.NETWORK_PROVIDER ||
                    (Build.VERSION.SDK_INT >= 31 && it == LocationManager.FUSED_PROVIDER)
            }
        }
        lastKnownProviders.mapNotNull { provider ->
            try {
                mgr.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
            .filter { !LocationCompat.isMock(it) && Geo.isValid(it.latitude, it.longitude) && it.time > 0 && now - it.time <= MAX_LAST_KNOWN_AGE_MS }
            .maxByOrNull { it.time }
            ?.let(::take)

        val providers = when {
            Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in all -> listOf(LocationManager.FUSED_PROVIDER)
            fine -> listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in all }
            else -> listOf(LocationManager.NETWORK_PROVIDER).filter { it in all }
        }
        val request = LocationRequestCompat.Builder(UPDATE_INTERVAL_MS)
            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
            .setMinUpdateDistanceMeters(MIN_UPDATE_DISTANCE_M)
            .setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
            .build()
        var started = false
        val executor = ContextCompat.getMainExecutor(context)
        for (p in providers) {
            try {
                LocationManagerCompat.requestLocationUpdates(mgr, p, request, executor, listener)
                started = true
            } catch (_: SecurityException) {
                // Provider requires fine permission or permission was just revoked.
            } catch (_: IllegalArgumentException) {
                // Provider unavailable on this device.
            }
        }
        listening = started
        listeningFine = started && fine
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        if (!listening) return
        listening = false
        listeningFine = false
        val mgr = manager ?: return
        try {
            LocationManagerCompat.removeUpdates(mgr, listener)
        } catch (_: SecurityException) {
            // Permission may have been revoked while listening.
        }
    }

    fun take(l: Location) {
        if (!LocationCompat.isMock(l) && Geo.isValid(l.latitude, l.longitude)) {
            val acc = l.accuracy.toDouble().takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            _fix.value = RealFix(LatLng(l.latitude, l.longitude), acc)
        }
    }

    private companion object {
        const val UPDATE_INTERVAL_MS = 5_000L
        const val MIN_UPDATE_INTERVAL_MS = 3_000L
        const val MIN_UPDATE_DISTANCE_M = 5f
        const val MAX_LAST_KNOWN_AGE_MS = 60 * 60_000L
    }
}
