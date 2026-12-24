package io.github.brunoalumn.pinpoint.mock

import android.app.Activity
import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.net.toUri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** Whether Android will accept mock fixes from Pinpoint, and the way to the screens that decide it. */
class MockAccess(private val context: Context, private val onGranted: () -> Unit) {
    private val ops = context.getSystemService(AppOpsManager::class.java)
    private val _allowed = MutableStateFlow(check())
    val allowed: StateFlow<Boolean> = _allowed.asStateFlow()

    init {
        ops.startWatchingMode(AppOpsManager.OPSTR_MOCK_LOCATION, context.packageName) { _, _ -> refresh() }
    }

    fun refresh(): Boolean {
        val now = check()
        val before = _allowed.getAndUpdate { now }
        if (now && !before) onGranted()
        return now
    }

    private fun check(): Boolean {
        val op = AppOpsManager.OPSTR_MOCK_LOCATION
        val mode = when {
            Build.VERSION.SDK_INT >= 36 ->
                ops.checkOpNoThrow(op, Process.myUid(), context.packageName, context.attributionTag)
            Build.VERSION.SDK_INT >= 29 -> {
                @Suppress("DEPRECATION")
                ops.unsafeCheckOpNoThrow(op, Process.myUid(), context.packageName)
            }
            else -> {
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(op, Process.myUid(), context.packageName)
            }
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun developerOptionsEnabled(): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    companion object {
        fun openDeveloperOptions(from: Context) = open(from, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)

        fun openAboutPhone(from: Context) = open(from, Settings.ACTION_DEVICE_INFO_SETTINGS)

        fun openOverlaySettings(from: Context) =
            open(from, Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${from.packageName}")

        fun openAppSettings(from: Context) =
            open(from, Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${from.packageName}")

        private fun open(from: Context, action: String, data: String? = null) {
            val intent = Intent(action).apply {
                if (data != null) this.data = data.toUri()
                if (from !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                from.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                    if (from !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    from.startActivity(fallback)
                } catch (_: ActivityNotFoundException) {
                    // Device has no Settings activity (e.g. restricted kiosk profile).
                }
            }
        }
    }
}
