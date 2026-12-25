package io.github.brunoalumn.pinpoint.auto

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import io.github.brunoalumn.pinpoint.MainActivity
import io.github.brunoalumn.pinpoint.PinpointApp
import io.github.brunoalumn.pinpoint.R
import io.github.brunoalumn.pinpoint.app
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.Suggestion
import io.github.brunoalumn.pinpoint.ui.theme.Accent
import io.github.brunoalumn.pinpoint.widget.PinpointWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Connects routines to the app, and to Android's alarms so they run on a sleeping phone. */
class Automation(private val app: PinpointApp) : Stage {
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val wakeLock = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pinpoint:routine").apply { setReferenceCounted(false) }

    override val state: StateFlow<MockState> get() = app.session.state
    override val zone: ZoneId get() = ZoneId.systemDefault()
    override fun now(): Long = System.currentTimeMillis()
    override fun teleport(place: Place, linger: Boolean) = app.controller.teleport(place.name, place.at, linger, byRoutine = true)
    override fun play(route: SavedRoute) = app.controller.playRoute(route, byRoutine = true)
    override fun stop() = app.session.stop()
    override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> =
        app.directions.suggest(from, to, mode, departAt)

    override fun remember(run: RoutineRun?) = app.store.updatePrefs { it.copy(run = run) }
    override fun wakeAt(time: Long?) = alarm(ACTION_WAKE, time)

    override fun failed(routine: Routine) {
        val text = if (app.access.refresh()) "Android would not let it start. Open Pinpoint to run it." else "Choose Pinpoint as the mock location app first."
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Routine problems", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(app, 2, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_pin).setColor(Accent.toArgb())
                .setContentTitle("${routine.name} did not run").setContentText(text)
                .setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    /** Picks a routine up again after Android restarted the app. */
    fun resume(run: RoutineRun) {
        if (run.step !in run.routine.steps.indices) {
            remember(null)
            return
        }
        if (run.until == null) app.store.prefs.value.lastPlace?.let { app.session.teleport(it.name, it.at) }
        app.runner.start(run.routine, run.step, run.until)
    }

    /** Sets the alarm for whichever routine is due next. */
    fun schedule(routines: List<Routine>) = schedule(routines, ZonedDateTime.now())

    /** Sets the alarm for whichever routine is due next after [from]. */
    fun schedule(routines: List<Routine>, from: ZonedDateTime) {
        val next = routines.asSequence()
            .filter { it.isReady }
            .mapNotNull { it.schedule?.next(from) }
            .minOrNull()
        alarm(ACTION_START, next?.toInstant()?.toEpochMilli())
    }

    /** Runs whatever was due at [time]. */
    fun startDue(time: Long) {
        val routines = app.store.library.value.routines
        if (time > 0L) {
            val before = ZonedDateTime.ofInstant(Instant.ofEpochMilli(time - 1), zone)
            routines.firstOrNull { it.isReady && it.schedule?.next(before)?.toInstant()?.toEpochMilli() == time }
                ?.let(app.runner::start)
        }
        val now = ZonedDateTime.now()
        val afterDue = if (time > 0L) {
            val due = ZonedDateTime.ofInstant(Instant.ofEpochMilli(time), zone)
            if (due.isAfter(now)) due else now
        } else {
            now
        }
        schedule(routines, from = afterDue)
    }

    /** Keeps the phone awake long enough to get going. */
    fun stayAwake(timeoutMs: Long = 30_000) {
        synchronized(wakeLock) {
            wakeLock.acquire(timeoutMs)
        }
    }

    /** Releases the short handoff wake lock once the service or routine step is under way. */
    fun releaseWakeLock() {
        synchronized(wakeLock) {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun alarm(action: String, time: Long?) {
        val intent = Intent(app, AlarmReceiver::class.java).setAction(action).putExtra(EXTRA_TIME, time ?: 0)
        if (time == null) {
            val existing = PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
            if (existing != null) {
                alarms.cancel(existing)
                existing.cancel()
            }
            return
        }
        val pending = PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        if (exact) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
                return
            } catch (_: SecurityException) {
                // Exact alarm permission may be revoked or quota-restricted on Android 12+.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
    }

    companion object {
        const val ACTION_WAKE = "io.github.brunoalumn.pinpoint.WAKE"
        const val ACTION_START = "io.github.brunoalumn.pinpoint.START_DUE"
        const val EXTRA_TIME = "time"
        private const val CHANNEL = "routines"
        private const val NOTIFICATION_ID = 2
    }
}

/** Pinpoint's own alarms, and the system events after which they have to be set again. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.app
        when (intent.action) {
            Automation.ACTION_WAKE -> {
                app.automation.stayAwake(10_000)
                val before = app.runner.status.value
                app.runner.wake()
                holdBriefly(app, 5_000) {
                    app.runner.status.first { it != before }
                }
            }
            Automation.ACTION_START -> {
                app.automation.stayAwake(20_000)
                app.automation.startDue(intent.getLongExtra(Automation.EXTRA_TIME, 0))
                if (app.session.state.value.active || app.runner.status.value == null) {
                    app.automation.releaseWakeLock()
                } else {
                    holdBriefly(app, 8_000) {
                        app.session.state.first { it.active }
                    }
                }
            }
            else -> {
                app.automation.schedule(app.store.library.value.routines)
                PinpointWidget.updateAll(context)
            }
        }
    }

    private fun holdBriefly(app: PinpointApp, maxMs: Long, waitUntilReady: suspend () -> Unit) {
        val pending = goAsync() ?: return
        receiverScope.launch {
            try {
                withTimeoutOrNull(maxMs) { waitUntilReady() }
            } finally {
                app.automation.releaseWakeLock()
                pending.finish()
            }
        }
    }

    private companion object {
        val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

/** Commands from other apps. Ignored until the user turns them on in Settings. */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.app
        val answer = if (!app.store.prefs.value.settings.commands) {
            "Turn on \"Commands from other apps\" in Pinpoint's settings first"
        } else {
            run(app, intent)
        }
        if (isOrderedBroadcast) resultData = answer
    }

    private fun run(app: PinpointApp, intent: Intent): String {
        val command = Command.parse(intent.action, app.store.library.value) { key ->
            @Suppress("DEPRECATION")
            try {
                intent.extras?.get(key)?.toString()
            } catch (_: RuntimeException) {
                // Extras of a type only the sender knows.
                null
            }
        }
        when (command) {
            is Command.Invalid -> return command.reason
            Command.Pause -> app.session.pause()
            Command.Resume -> app.session.resume()
            Command.Stop -> app.session.stop()
            is Command.Run -> {
                if (!app.access.refresh()) return "Choose Pinpoint as the mock location app first"
                app.automation.stayAwake(20_000)
                app.runner.start(command.routine)
                val started = app.session.state.value.active
                val pending = app.runner.status.value != null
                if (started || !pending) app.automation.releaseWakeLock()
                if (!started && !pending) return "Android would not let Pinpoint start from the background"
            }
        }
        return "OK"
    }
}
