package io.github.brunoalumn.pinpoint.mock

import android.app.Activity
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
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

    fun canPostNotifications(): Boolean =
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != false

    fun canScheduleExactAlarms(): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun isBatteryUnrestricted(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    companion object {
        fun openDeveloperOptions(from: Context) = open(from, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)

        fun openAboutPhone(from: Context) = open(from, Settings.ACTION_DEVICE_INFO_SETTINGS)

        fun openOverlaySettings(from: Context) =
            open(from, Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${from.packageName}")

        fun openAppSettings(from: Context) =
            open(from, Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${from.packageName}")

        fun openNotificationSettings(from: Context) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, from.packageName)
                if (from !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (!tryStart(from, intent)) openAppSettings(from)
        }

        fun openExactAlarmSettings(from: Context) {
            if (Build.VERSION.SDK_INT >= 31) {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = "package:${from.packageName}".toUri()
                    if (from !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (tryStart(from, intent)) return
            }
            openAppSettings(from)
        }

        private fun open(from: Context, action: String, data: String? = null) {
            val intent = Intent(action).apply {
                if (data != null) this.data = data.toUri()
                if (from !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (!tryStart(from, intent)) {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                    if (from !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                tryStart(from, fallback)
            }
        }

        private fun tryStart(from: Context, intent: Intent): Boolean = try {
            from.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
