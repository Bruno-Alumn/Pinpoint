package io.github.brunoalumn.pinpoint.auto

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.ApplicationExitInfo
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import io.github.brunoalumn.pinpoint.MainActivity
import io.github.brunoalumn.pinpoint.PinpointApp
import io.github.brunoalumn.pinpoint.R
import io.github.brunoalumn.pinpoint.app
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Prefs
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.PinpointTileService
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
import kotlin.math.abs

/** Connects routines to the app, and to Android's alarms so they run on a sleeping phone. */
class Automation(private val app: PinpointApp) : Stage {
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val wakeLock = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pinpoint:routine").apply { setReferenceCounted(false) }
    private val wakeLockGate = WakeLockGate()

    override val state: StateFlow<MockState> get() = app.session.state
    override val zone: ZoneId get() = ZoneId.systemDefault()
    override val is24Hour: Boolean get() = DateFormat.is24HourFormat(app)
    override fun now(): Long = System.currentTimeMillis()
    override fun teleport(place: Place, linger: Boolean) = app.controller.teleport(place.name, place.at, linger, byRoutine = true)
    override fun play(route: SavedRoute, listed: Boolean, along: RouteProgress?) =
        app.controller.playRoute(route, byRoutine = true, listed = listed, along = along)
    override fun stop() = app.session.stop()
    override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> =
        app.directions.suggest(from, to, mode, departAt)

    override fun remember(run: RoutineRun?) = app.store.updatePrefs { it.copy(run = run) }
    override fun wakeAt(time: Long?) = alarm(ACTION_WAKE, time)

    override fun failed(routine: Routine) {
        val text = if (app.access.refresh()) "Android would not let it start. Open Pinpoint to run it." else "Choose Pinpoint as the mock location app first."
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Routine problems", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            app, 2, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_pin).setColor(Accent.toArgb())
                .setContentTitle("${routine.name} did not run").setContentText(text)
                .setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    /** Picks a routine up again after Android restarted the app. [saved] is what was stored before anything was brought back. */
    fun resume(run: RoutineRun, saved: Prefs) {
        if (run.step !in run.routine.steps.indices || !run.routine.isReady) {
            remember(null)
            return
        }
        if (run.until == null) {
            // How far it had got lately, or else where it set out.
            (saved.held?.at ?: run.at ?: saved.lastPlace?.at)?.let {
                app.session.teleport(run.origin, it, lingerConfig = saved.settings.linger)
            }
        }
        app.runner.start(run.routine, run.step, run.until, run.lap, along = saved.heldAlong)
    }

    /** Reconciles any active routine against [routines] and sets the alarm for whichever routine is due next. */
    fun schedule(routines: List<Routine>) {
        app.runner.syncLibrary(routines)
        synchronized(dueLock) {
            val late = app.store.prefs.value.alarmAt?.takeIf { isRunningLate(it, lastDue, now()) }
            // An alarm still to come goes off at once when set again. Setting the next one instead would skip this one.
            // Android drops them when the phone is off or the app was stopped by force, and those are not made up for.
            if (late != null && alarmIntent(ACTION_START, null, spare = false) != null) alarm(ACTION_START, late)
            else schedule(routines, ZonedDateTime.now())
        }
    }

    /** Sets the alarm for whichever routine is due next after [from]. */
    fun schedule(routines: List<Routine>, from: ZonedDateTime) {
        val next = nextScheduledTime(routines, from)?.toInstant()?.toEpochMilli()
        app.store.updatePrefs { if (it.alarmAt == next) it else it.copy(alarmAt = next) }
        alarm(ACTION_START, next)
    }

    /** Both alarms for a time may arrive together after a long sleep. */
    @Volatile private var lastDue = 0L
    private var lastDueElapsed = 0L
    private val dueLock = Any()

    /** Runs whatever was due at [time] unless the alarm arrived outside the valid due window. */
    fun startDue(time: Long, spare: Boolean = false): Unit = synchronized(dueLock) {
        val elapsed = SystemClock.elapsedRealtime()
        // The clock being set back can bring the same time round again. That is not another start, but the next one still has to be set.
        val repeated = lastDue == time && (spare || elapsed - lastDueElapsed < MAX_STALE_ALARM_MS)
        if (!repeated) {
            lastDue = time
            lastDueElapsed = elapsed
        }
        val routines = app.store.library.value.routines
        val nowMs = now()
        if (!repeated) pickDueRoutine(routines, time, nowMs, zone)?.let(app.runner::start)
        val nowZoned = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        val afterDue = if (time > 0L && time - nowMs <= MAX_EARLY_ALARM_MS) {
            val due = ZonedDateTime.ofInstant(Instant.ofEpochMilli(time), zone)
            if (due.isAfter(nowZoned)) due else nowZoned
        } else {
            nowZoned
        }
        schedule(routines, from = afterDue)
    }

    /** Keeps the phone awake long enough to get going. Safe across overlapping broadcasts. */
    fun stayAwake(timeoutMs: Long = 30_000) {
        synchronized(wakeLock) {
            val acquireMs = wakeLockGate.acquire(SystemClock.elapsedRealtime(), timeoutMs)
            wakeLock.acquire(acquireMs)
        }
    }

    /** Releases the short handoff wake lock once all active overlapping holders finish. */
    fun releaseWakeLock() {
        synchronized(wakeLock) {
            if (wakeLockGate.release() && wakeLock.isHeld) {
                try {
                    wakeLock.release()
                } catch (_: RuntimeException) {
                    // Already timed out by PowerManager.
                }
            }
        }
    }

    internal class WakeLockGate(private val maxTimeoutMs: Long = 60_000L) {
        private var holders = 0
        private var untilMs = 0L

        val activeHolders: Int get() = holders

        fun acquire(nowMs: Long, timeoutMs: Long): Long {
            val bounded = timeoutMs.coerceIn(1L, maxTimeoutMs)
            holders++
            val candidateUntil = nowMs + bounded
            if (candidateUntil > untilMs) untilMs = candidateUntil
            return (untilMs - nowMs).coerceIn(bounded, maxTimeoutMs)
        }

        fun release(): Boolean {
            if (holders <= 0) return false
            holders--
            if (holders == 0) {
                untilMs = 0L
                return true
            }
            return false
        }
    }

    private fun alarm(action: String, time: Long?) {
        val exact = time != null && setAlarm(action, time)
        // Taking the permission away on Android 12 deletes the exact alarm without a word, but not this one.
        if (time != null && exact && Build.VERSION.SDK_INT in 31..32) {
            alarmIntent(action, time, spare = true)?.let {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time + SPARE_ALARM_DELAY_MS, it)
            }
        } else {
            cancelAlarm(action, spare = true)
        }
        if (time == null) cancelAlarm(action, spare = false)
    }

    /** Whether the alarm is an exact one. */
    private fun setAlarm(action: String, time: Long): Boolean {
        val pending = alarmIntent(action, time, spare = false) ?: return false
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
                return true
            } catch (_: SecurityException) {
                // Exact alarm permission may be revoked or quota-restricted on Android 12+.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
        return false
    }

    private fun cancelAlarm(action: String, spare: Boolean) {
        val existing = alarmIntent(action, null, spare) ?: return
        alarms.cancel(existing)
        existing.cancel()
    }

    /** The one for [time], or the existing one if that is null. */
    private fun alarmIntent(action: String, time: Long?, spare: Boolean): PendingIntent? = PendingIntent.getBroadcast(
        app,
        if (spare) 1 else 0,
        Intent(app, AlarmReceiver::class.java).setAction(action).putExtra(EXTRA_TIME, time ?: 0).putExtra(EXTRA_SPARE, spare),
        PendingIntent.FLAG_IMMUTABLE or if (time == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val ACTION_WAKE = "io.github.brunoalumn.pinpoint.WAKE"
        const val ACTION_START = "io.github.brunoalumn.pinpoint.START_DUE"
        const val EXTRA_TIME = "time"
        const val EXTRA_SPARE = "spare"
        private const val SPARE_ALARM_DELAY_MS = 60_000L
        internal const val MAX_STALE_ALARM_MS = 30 * 60_000L
        internal const val MAX_EARLY_ALARM_MS = 5 * 60_000L
        private const val CHANNEL = "routines"
        private const val NOTIFICATION_ID = 2

        /** Whether the alarm set for [alarmAt] should have gone off by now, but not so long ago that it no longer counts. */
        internal fun isRunningLate(alarmAt: Long, lastDue: Long, nowMs: Long): Boolean =
            alarmAt != lastDue && nowMs - alarmAt in 0..MAX_STALE_ALARM_MS

        internal fun nextScheduledTime(routines: List<Routine>, from: ZonedDateTime): ZonedDateTime? =
            routines.asSequence()
                .filter { it.isReady }
                .mapNotNull { it.schedule?.next(from) }
                .minOrNull()

        /**
         * Returns the ready routine due at [scheduledTimeMs], or since then if the alarm came late: the last one due,
         * as it would have taken over from the others. Of several at the same time, the first. Null if none
         * was due in the last [MAX_STALE_ALARM_MS], or if the alarm arrived more than [MAX_EARLY_ALARM_MS] early
         * (e.g., after power-off or a manual/NTP clock jump).
         */
        internal fun pickDueRoutine(
            routines: List<Routine>,
            scheduledTimeMs: Long,
            nowMs: Long,
            zone: ZoneId,
        ): Routine? {
            if (scheduledTimeMs <= 0L) return null
            if (scheduledTimeMs - nowMs > MAX_EARLY_ALARM_MS) return null
            val before = ZonedDateTime.ofInstant(Instant.ofEpochMilli(maxOf(scheduledTimeMs, nowMs - MAX_STALE_ALARM_MS) - 1L), zone)
            val latest = maxOf(scheduledTimeMs, nowMs)
            return routines.mapNotNull { routine ->
                val due = routine.takeIf { it.isReady }?.schedule?.next(before)?.toInstant()?.toEpochMilli()
                due?.takeIf { it <= latest }?.let { routine to it }
            }.maxByOrNull { it.second }?.first
        }

        /** The other routine of [routines] that starts at the same time as [routine] on some day, if any. */
        internal fun clashing(routine: Routine, routines: List<Routine>): Routine? {
            val mine = routine.schedule?.takeIf { it.on } ?: return null
            return routines.firstOrNull { other ->
                val theirs = other.schedule
                other.id != routine.id && other.isReady && theirs != null && theirs.on &&
                    theirs.minute == mine.minute && theirs.days.any { it in mine.days }
            }
        }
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
                val scheduledTime = intent.getLongExtra(Automation.EXTRA_TIME, 0)
                val spare = intent.getBooleanExtra(Automation.EXTRA_SPARE, false)
                // Acquire WakeLock synchronously before onReceive() returns so Doze cannot sleep before IO starts.
                app.automation.stayAwake(20_000)
                val pending = goAsync()
                if (pending == null) {
                    try {
                        app.automation.startDue(scheduledTime, spare)
                    } finally {
                        app.automation.releaseWakeLock()
                    }
                    return
                }
                receiverScope.launch {
                    try {
                        app.automation.startDue(scheduledTime, spare)
                        if (!app.session.state.value.active && app.runner.status.value != null) {
                            withTimeoutOrNull(8_000) {
                                app.session.state.first { it.active }
                            }
                        }
                    } finally {
                        app.automation.releaseWakeLock()
                        pending.finish()
                    }
                }
            }
            else -> {
                val event = classifySystemAction(intent.action)
                if (event == SystemEvent.IGNORE) return
                // Acquire WakeLock synchronously before returning from onReceive() so Doze cannot sleep mid-reschedule.
                app.automation.stayAwake(10_000)
                val pending = goAsync()
                val work: () -> Unit = {
                    try {
                        if (event == SystemEvent.RESET_AND_RESCHEDULE) {
                            app.controller.forgetSession()
                        }
                        if (event == SystemEvent.RESTORE_AND_RESCHEDULE) {
                            app.controller.restoreAfterUpdate(endedByUpdate(app), app.automation::resume)
                        }
                        if (event == SystemEvent.WAKE_AND_RESCHEDULE) {
                            // Wake any staying routine so its deadline and alarm re-sync to the new wall clock.
                            app.runner.wake()
                        }
                        app.automation.schedule(app.store.library.value.routines)
                        PinpointWidget.updateAll(context)
                        PinpointTileService.requestSync(context)
                    } finally {
                        app.automation.releaseWakeLock()
                        pending?.finish()
                    }
                }
                if (pending != null) app.runInBackground(work) else work()
            }
        }
    }

    /** Whether the last thing to end Pinpoint was the update itself. Android 10 and older cannot tell. */
    private fun endedByUpdate(app: PinpointApp): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try {
            val exit = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
            val updatedAt = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            exit != null && isUpdateExit(exit.reason, exit.timestamp, updatedAt, Build.VERSION.SDK_INT)
        } catch (_: RuntimeException) {
            false
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun holdBriefly(app: PinpointApp, maxMs: Long, waitUntilReady: suspend () -> Unit) {
        val pending = goAsync()
        if (pending == null) {
            app.automation.releaseWakeLock()
            return
        }
        receiverScope.launch {
            try {
                withTimeoutOrNull(maxMs) { waitUntilReady() }
            } finally {
                app.automation.releaseWakeLock()
                pending.finish()
            }
        }
    }

    internal enum class SystemEvent {
        RESET_AND_RESCHEDULE,
        RESTORE_AND_RESCHEDULE,
        WAKE_AND_RESCHEDULE,
        RESCHEDULE_ONLY,
        IGNORE,
    }

    internal companion object {
        const val ACTION_EXACT_ALARM_CHANGED = "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Android 14 names updates as the reason. Before, they looked like a force stop, but for the time. */
        @SuppressLint("InlinedApi")
        internal fun isUpdateExit(reason: Int, exitAt: Long, updatedAt: Long, sdk: Int): Boolean = when {
            abs(updatedAt - exitAt) > UPDATE_EXIT_WINDOW_MS -> false
            sdk >= 34 -> reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED
            else -> reason == ApplicationExitInfo.REASON_USER_REQUESTED
        }

        private const val UPDATE_EXIT_WINDOW_MS = 20_000L

        internal fun classifySystemAction(action: String?): SystemEvent = when (action) {
            Intent.ACTION_BOOT_COMPLETED -> SystemEvent.RESET_AND_RESCHEDULE
            Intent.ACTION_MY_PACKAGE_REPLACED -> SystemEvent.RESTORE_AND_RESCHEDULE
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> SystemEvent.WAKE_AND_RESCHEDULE
            ACTION_EXACT_ALARM_CHANGED -> SystemEvent.RESCHEDULE_ONLY
            else -> SystemEvent.IGNORE
        }
    }
}

/** Commands from other apps. Ignored until the user turns them on in Settings. */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val app = context.app
        val ordered = isOrderedBroadcast
        val pending = goAsync()
        if (pending == null) {
            val answer = runSync(app, intent)
            if (ordered) resultData = answer
            return
        }
        val shouldHoldWakeLock = action != null && action.startsWith(Command.PREFIX)
        if (shouldHoldWakeLock) app.automation.stayAwake(20_000)
        receiverScope.launch {
            try {
                val answer = if (!app.store.prefs.value.settings.commands) {
                    "Turn on \"Commands from other apps\" in Pinpoint's settings first"
                } else {
                    runAsync(app, intent)
                }
                if (ordered) pending.resultData = answer
            } finally {
                if (shouldHoldWakeLock) app.automation.releaseWakeLock()
                pending.finish()
            }
        }
    }

    private fun runSync(app: PinpointApp, intent: Intent): String {
        if (!app.store.prefs.value.settings.commands) {
            return "Turn on \"Commands from other apps\" in Pinpoint's settings first"
        }
        val command = parseCommand(app, intent)
        dispatchSimpleCommand(
            command = command,
            sessionActive = app.session.state.value.active,
            hasMockAccess = { app.access.refresh() },
            pauseSession = { app.session.pause() },
            resumeSession = { app.session.resume() },
            stopSession = { app.controller.stop() },
        )?.let { return it }
        val run = command as Command.Run
        if (!app.access.refresh()) return "Choose Pinpoint as the mock location app first"
        app.automation.stayAwake(20_000)
        try {
            app.runner.start(run.routine)
            val started = app.session.state.value.active
            val pending = app.runner.status.value != null
            return if (!started && !pending) "Android would not let Pinpoint start from the background" else "OK"
        } finally {
            app.automation.releaseWakeLock()
        }
    }

    private suspend fun runAsync(app: PinpointApp, intent: Intent): String {
        val command = parseCommand(app, intent)
        dispatchSimpleCommand(
            command = command,
            sessionActive = app.session.state.value.active,
            hasMockAccess = { app.access.refresh() },
            pauseSession = { app.session.pause() },
            resumeSession = { app.session.resume() },
            stopSession = { app.controller.stop() },
        )?.let { return it }
        val run = command as Command.Run
        if (!app.access.refresh()) return "Choose Pinpoint as the mock location app first"
        app.runner.start(run.routine)
        if (!app.session.state.value.active && app.runner.status.value != null) {
            withTimeoutOrNull(8_000) {
                app.session.state.first { it.active }
            }
        }
        val started = app.session.state.value.active
        val pending = app.runner.status.value != null
        return if (!started && !pending) "Android would not let Pinpoint start from the background" else "OK"
    }

    private fun parseCommand(app: PinpointApp, intent: Intent): Command =
        Command.parse(intent.action, app.store.library.value) { key ->
            @Suppress("DEPRECATION")
            try {
                intent.extras?.get(key)?.toString()
            } catch (_: RuntimeException) {
                // Extras of a type only the sender knows.
                null
            }
        }

    internal companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun dispatchSimpleCommand(
            command: Command,
            sessionActive: Boolean,
            hasMockAccess: () -> Boolean,
            pauseSession: () -> Unit,
            resumeSession: () -> Unit,
            stopSession: () -> Unit,
        ): String? = when (command) {
            is Command.Invalid -> command.reason
            Command.Pause -> {
                if (sessionActive) pauseSession()
                "OK"
            }
            Command.Resume -> when {
                !hasMockAccess() -> {
                    if (sessionActive) stopSession()
                    "Choose Pinpoint as the mock location app first"
                }
                !sessionActive -> "No active mock location to resume"
                else -> {
                    resumeSession()
                    "OK"
                }
            }
            Command.Stop -> {
                stopSession()
                "OK"
            }
            is Command.Run -> null
        }
    }
}
