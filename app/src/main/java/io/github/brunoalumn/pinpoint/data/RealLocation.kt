package io.github.brunoalumn.pinpoint.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import io.github.brunoalumn.pinpoint.core.LatLng
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RealFix(val at: LatLng, val accuracyM: Double)

/**
 * Where the phone really is, for the blue dot. Listens only while the app is on screen, and keeps
 * nothing on disk. Android marks mock fixes, so the ones Pinpoint sends out itself are left out
 * and the last real one stays.
 */
class RealLocation(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val _fix = MutableStateFlow<RealFix?>(null)
    val fix: StateFlow<RealFix?> = _fix.asStateFlow()

    private var listening = false
    private val listener = LocationListenerCompat(::take)

    val allowed: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Does nothing without the permission, or when already listening. */
    @SuppressLint("MissingPermission")
    fun start() {
        if (listening || !allowed) return
        listening = true
        val all = manager.allProviders
        all.mapNotNull { manager.getLastKnownLocation(it) }.filterNot(LocationCompat::isMock).maxByOrNull { it.time }?.let(::take)
        val providers = if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in all) {
            listOf(LocationManager.FUSED_PROVIDER)
        } else {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in all }
        }
        val request = LocationRequestCompat.Builder(2_000).setMinUpdateDistanceMeters(1f)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY).build()
        for (p in providers) LocationManagerCompat.requestLocationUpdates(manager, p, request, ContextCompat.getMainExecutor(context), listener)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        if (!listening) return
        listening = false
        LocationManagerCompat.removeUpdates(manager, listener)
    }

    fun take(l: Location) {
        if (!LocationCompat.isMock(l)) _fix.value = RealFix(LatLng(l.latitude, l.longitude), l.accuracy.toDouble())
    }
}
