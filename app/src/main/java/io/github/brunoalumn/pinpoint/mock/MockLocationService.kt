package io.github.brunoalumn.pinpoint.mock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.brunoalumn.pinpoint.MainActivity
import io.github.brunoalumn.pinpoint.R
import io.github.brunoalumn.pinpoint.app
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.Format
import io.github.brunoalumn.pinpoint.ui.theme.pinpointExtraColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.math.abs

/** Runs the clock: asks the session where to be, and tells Android. */
class MockLocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val providers by lazy { MockProviders(this) }
    private val fuzz = LocationFuzz()
    private val session get() = app.session
    private val overlay by lazy { JoystickOverlay(this, app.session, app.store) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val wakeLock by lazy {
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pinpoint:movement")
            .apply { setReferenceCounted(false) }
    }
    private val wakeLockLock = Any()
    private var wakeLockAcquiredAt = 0L
    private var destroyed = false
    private var inForeground = false
    @Volatile private var lastNotified: NotificationText? = null
    private var loop: Job? = null

    // Written by the lookup, read by the clock.
    @Volatile private var ground: Ground? = null
    @Volatile private var altitudeAt: LatLng? = null
    private var altitude: Double? = null
    @Volatile private var altitudeLookup: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // After a restart by the system the session is gone; bring back the last place.
        if (intent == null && !session.state.value.active) {
            val prefs = app.store.prefs.value
            if (prefs.run != null) {
                app.automation.resume(prefs.run)
            } else {
                prefs.lastPlace?.let { session.teleport(it.name, it.at, prefs.lastLinger, prefs.settings.linger) }
            }
        }
        when (intent?.action) {
            ACTION_PAUSE -> session.pause()
            ACTION_RESUME -> session.resume()
            ACTION_STOP -> {
                session.stop()
                if (inForeground) {
                    shutDown()
                    return START_NOT_STICKY
                }
            }
        }
        if (!inForeground && !enterForeground()) {
            session.stop()
            shutDown()
            return START_NOT_STICKY
        }
        if (!session.state.value.active) {
            shutDown()
            return START_NOT_STICKY
        }
        if (loop == null) begin()
        return START_STICKY
    }

    private fun enterForeground(): Boolean = try {
        createChannel()
        val state = session.state.value
        val text = NotificationText.of(state, app.store.prefs.value.settings.units, app.runner.status.value?.text)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(state, text), type)
        inForeground = true
        lastNotified = text
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun begin() {
        loop = scope.launch(Dispatchers.Default) { run() }
        scope.launch {
            session.state.map { it.active }.distinctUntilChanged().collect { if (!it) shutDown() }
        }
        scope.launch {
            session.state.map { it.active && it.joystick.visible }.distinctUntilChanged().collect { visible ->
                if (visible && app.access.canDrawOverlays()) overlay.show() else overlay.hide()
            }
        }
        scope.launch {
            // Only query Overpass when lingering in Building mode without a known outline yet.
            session.state.map { s ->
                when {
                    s.lingerConfig.mode != LingerMode.BUILDING -> null
                    s.lingerAt != null -> s.lingerAt
                    s.mode == MoveMode.LINGER && s.lingerRadiusM == null && s.building == null -> s.origin
                    else -> null
                }
            }.distinctUntilChanged().collectLatest { at ->
                if (at == null) return@collectLatest
                for (wait in listOf(0L, 15_000L, 60_000L, 300_000L)) {
                    delay(wait)
                    val (answered, building) = try {
                        true to app.buildings.at(at)
                    } catch (_: IOException) {
                        false to null
                    }
                    session.linger(at, building)
                    if (wait == 0L) {
                        val name = session.state.value.name
                        app.store.updatePrefs { it.copy(lastPlace = Place("last", name, at), lastLinger = true) }
                    }
                    if (answered) break
                }
            }
        }
        scope.launch(Dispatchers.Default) {
            val manager = getSystemService(NotificationManager::class.java)
            var lastPushAt = SystemClock.elapsedRealtime()
            combine(session.state, app.store.prefs, app.runner.status) { s, p, r -> NotificationText.of(s, p.settings.units, r?.text) to s }
                .distinctUntilChanged { a, b -> a.first == b.first }
                .conflate()
                .collect { (text, s) ->
                    if (!s.active) return@collect
                    val previous = lastNotified
                    if (text == previous) return@collect
                    val structural = previous == null || text.structuralKey != previous.structuralKey
                    val minGapMs = notificationMinGapMs(structural, powerManager.isInteractive)
                    val elapsed = SystemClock.elapsedRealtime() - lastPushAt
                    if (elapsed < minGapMs) delay(minGapMs - elapsed)
                    val latest = session.state.value
                    if (!latest.active) return@collect
                    val latestText = NotificationText.of(latest, app.store.prefs.value.settings.units, app.runner.status.value?.text)
                    if (latestText == lastNotified) return@collect
                    manager.notify(NOTIFICATION_ID, notification(latest, latestText))
                    lastNotified = latestText
                    lastPushAt = SystemClock.elapsedRealtime()
                }
        }
    }

    private suspend fun run() {
        var last = SystemClock.elapsedRealtimeNanos()
        var providersRemoved = false
        while (scope.isActive) {
            val now = SystemClock.elapsedRealtimeNanos()
            val dt = clampTickDt((now - last) / 1e9, session.state.value.mode)
            last = now
            val settings = app.store.prefs.value.settings
            val fix = session.tick(dt)
            if (fix == null) {
                if (!providersRemoved) {
                    providers.remove()
                    providersRemoved = true
                }
                holdCpu(false)
                // Nothing is being injected (e.g. paused pin): park with zero timer wakeups until state changes.
                session.wake.receive()
                last = SystemClock.elapsedRealtimeNanos()
                continue
            }
            providersRemoved = false
            fuzz.advance(dt, fix.indoors)
            val alt = altitude(fix, settings.autoAltitude, settings.altitudeM, dt)
            val out = OutgoingFix(
                position = if (settings.jitter) fuzz.position(fix.position) else fix.position,
                accuracyM = if (settings.jitter) fuzz.accuracy(settings.accuracyM) else LocationFuzz.clampAccuracy(settings.accuracyM),
                altitudeM = alt?.let { if (settings.jitter) fuzz.altitude(it) else LocationFuzz.clampAltitude(it) },
                bearing = fix.bearing,
                speedMps = if (settings.jitter) fuzz.speed(fix.speedMps) else fix.speedMps,
            )
            try {
                providers.push(out)
            } catch (_: SecurityException) {
                // Another app was picked as the mock location app. The setup card takes it from here.
                app.access.refresh()
                session.stop()
                return
            } catch (_: RuntimeException) {
                // No mockable location provider available on this build; stop cleanly rather than crashing.
                session.stop()
                return
            }
            // Waiting for a bus is part of the journey: the clock has to keep running.
            val moving = fix.speedMps > 0 || session.state.value.route?.playing == true
            holdCpu(moving)
            val interval = if (moving) settings.movingIntervalMs else settings.stillIntervalMs
            withTimeoutOrNull(interval) { session.wake.receive() }
        }
    }

    /** A route's own elevation wins, then the terrain. Null until the first lookup is back. */
    private fun altitude(fix: MockFix, auto: Boolean, manual: Double, dt: Double): Double? {
        if (!auto) {
            altitude = null
            altitudeAt = null
            return manual
        }
        val looked = altitudeAt
        val jumped = looked == null || Geo.distance(looked, fix.position) > 2_000
        if (jumped) {
            ground = null
            altitude = null
        }
        val needTerrain = fix.elevation == null
        val needsLookup = shouldLookupAltitude(
            looked = looked,
            position = fix.position,
            hasGround = ground != null,
            needTerrain = needTerrain,
            jumped = jumped,
        )
        if (altitudeLookup?.isActive != true && needsLookup) {
            altitudeLookup = scope.launch(Dispatchers.IO) {
                val offset = if (jumped) app.elevation.geoidOffset(fix.position) else ground?.geoidOffset ?: 0.0
                val found = if (needTerrain) app.elevation.at(fix.position) else null
                if (!needTerrain || found != null) {
                    ground = Ground(found ?: ground?.height ?: 0.0, offset)
                    altitudeAt = fix.position
                    session.wake.trySend(Unit)
                } else {
                    // Offline: keep altitudeAt unset so coming back online fetches real ground height,
                    // while backing off to avoid hammering S3 every tick.
                    delay(OFFLINE_ALTITUDE_BACKOFF_MS)
                }
            }
        }
        val here = ground ?: return null
        val target = (fix.elevation ?: here.height) + here.geoidOffset
        val current = altitude
        val next = if (current == null || abs(target - current) > 200) target else current + (target - current) * (dt * 0.5).coerceAtMost(1.0)
        altitude = next
        return next
    }

    private class Ground(val height: Double, val geoidOffset: Double)

    /** Movement has to go on with the screen off. Standing still does not need the CPU awake. */
    private fun holdCpu(moving: Boolean) {
        synchronized(wakeLockLock) {
            if (destroyed) return
            if (moving) {
                val now = SystemClock.elapsedRealtime()
                if (!wakeLock.isHeld || now - wakeLockAcquiredAt >= WAKELOCK_REFRESH_MS) {
                    wakeLock.acquire(WAKELOCK_TIMEOUT_MS)
                    wakeLockAcquiredAt = now
                }
            } else if (wakeLock.isHeld) {
                try {
                    wakeLock.release()
                } catch (_: RuntimeException) {
                    // Already timed out.
                }
                wakeLockAcquiredAt = 0L
            }
        }
    }

    private fun shutDown() {
        inForeground = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay.onConfigurationChanged(newConfig)
    }

    override fun onDestroy() {
        scope.cancel()
        overlay.hide()
        providers.close()
        synchronized(wakeLockLock) {
            destroyed = true
            if (wakeLock.isHeld) {
                try {
                    wakeLock.release()
                } catch (_: RuntimeException) {
                    // Already timed out.
                }
            }
            wakeLockAcquiredAt = 0L
        }
        super.onDestroy()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Active mock location", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while Pinpoint is setting your location"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(state: MockState, text: NotificationText): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val semantic = pinpointExtraColors(dark = false)
        val accentColor = (if (state.run == RunState.PAUSED) semantic.paused else semantic.simulated).toArgb()
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pin)
            .setColor(accentColor)
            .setContentTitle(text.title)
            .setContentText(text.body)
            .setSubText(text.mode)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (state.run == RunState.PAUSED) {
            builder.addAction(0, "Resume", command(ACTION_RESUME, REQ_RESUME, foreground = true))
        } else {
            builder.addAction(0, "Pause", command(ACTION_PAUSE, REQ_PAUSE, foreground = true))
        }
        builder.addAction(0, "Stop", command(ACTION_STOP, REQ_STOP, foreground = false))
        return builder.build()
    }

    private fun command(action: String, requestCode: Int, foreground: Boolean): PendingIntent {
        val intent = Intent(this, MockLocationService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (foreground) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    internal data class NotificationText(val title: String, val body: String, val mode: String, val run: RunState, val routine: String?) {
        val structuralKey: String get() = "$run|$mode|$title|${routine.orEmpty()}"

        companion object {
            fun of(s: MockState, units: Units, routine: String?): NotificationText {
                val body = buildList {
                    routine?.let(::add)
                    s.position?.let { add(Format.coordinates(it, 5)) }
                    val route = s.route
                    when {
                        s.run == RunState.PAUSED && s.mode != MoveMode.ROUTE -> add("real location in use")
                        s.mode == MoveMode.ROUTE && route != null && !route.finished ->
                            add("${Format.distance(route.remaining, units)} left")
                        s.mode == MoveMode.LINGER && s.lingerRadiusM != null -> {
                            add(Format.radius(s.lingerRadiusM, units))
                            if (s.speedMps > 0) add(Format.speed(s.speedMps * 3.6, units))
                        }
                        s.speedMps > 0 -> add(if (s.mode == MoveMode.JOYSTICK) Format.speedFine(s.speedMps * 3.6, units) else Format.speed(s.speedMps * 3.6, units))
                    }
                }.joinToString("  ·  ")
                return NotificationText(s.name.ifEmpty { "Mock location" }, body, s.modeLabel, s.run, routine)
            }
        }
    }

    internal companion object {
        const val CHANNEL_ID = "mock"
        const val NOTIFICATION_ID = 1
        const val ACTION_PAUSE = "io.github.brunoalumn.pinpoint.PAUSE"
        const val ACTION_RESUME = "io.github.brunoalumn.pinpoint.RESUME"
        const val ACTION_STOP = "io.github.brunoalumn.pinpoint.STOP"
        private const val REQ_PAUSE = 1
        private const val REQ_RESUME = 2
        private const val REQ_STOP = 3
        private const val WAKELOCK_TIMEOUT_MS = 60_000L
        private const val WAKELOCK_REFRESH_MS = 30_000L
        private const val OFFLINE_ALTITUDE_BACKOFF_MS = 30_000L
        private const val MAX_LOCAL_STEP_SECONDS = 2.0

        internal fun clampTickDt(dtSeconds: Double, mode: MoveMode): Double {
            if (!dtSeconds.isFinite() || dtSeconds <= 0.0) return 0.0
            return if (mode == MoveMode.ROUTE) dtSeconds else dtSeconds.coerceAtMost(MAX_LOCAL_STEP_SECONDS)
        }

        internal fun notificationMinGapMs(structural: Boolean, screenOn: Boolean): Long = when {
            structural -> 500L
            screenOn -> 3_000L
            else -> 15_000L
        }

        internal fun shouldLookupAltitude(
            looked: LatLng?,
            position: LatLng,
            hasGround: Boolean,
            needTerrain: Boolean,
            jumped: Boolean,
        ): Boolean {
            if (looked == null || jumped || !hasGround) return true
            // When the route carries its own elevation and geoid offset is cached, skip 25 m terrain polls.
            return needTerrain && Geo.distance(looked, position) > 25.0
        }
    }
}
