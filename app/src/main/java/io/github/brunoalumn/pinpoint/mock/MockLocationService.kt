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
import io.github.brunoalumn.pinpoint.auto.routineDetail
import io.github.brunoalumn.pinpoint.MainActivity
import io.github.brunoalumn.pinpoint.R
import io.github.brunoalumn.pinpoint.app
import io.github.brunoalumn.pinpoint.auto.RoutineRun
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Prefs
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.ui.Format
import io.github.brunoalumn.pinpoint.ui.theme.pinpointExtraColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Random
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Runs the clock: asks the session where to be, and tells Android. */
class MockLocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val providers by lazy { MockProviders(this) }
    private var fuzz = LocationFuzz()
    private val bearingRandom = Random()
    private var bearingWave = 0.0
    private val session get() = app.session
    private val overlay by lazy { JoystickOverlay(this, app.session, app.store) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val wakeLock by lazy {
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pinpoint:movement")
            .apply { setReferenceCounted(false) }
    }
    private val wakeLockLock = Any()
    private val notificationLock = Any()
    private var wakeLockAcquiredAt = 0L
    @Volatile private var destroyed = false
    @Volatile private var inForeground = false
    private var collectorsStarted = false
    private var latestStartId = -1
    @Volatile private var lastNotified: NotificationText? = null
    private var loop: Job? = null
    private val loopGen = AtomicLong(0L)

    // Protected by [altitudeLock] across the clock (Dispatchers.Default) and IO lookup coroutines.
    private val altitudeLock = Any()
    private var ground: Ground? = null
    private var altitudeAt: LatLng? = null
    private var altitude: Double? = null
    private var altitudeLookup: Job? = null
    private var altitudeLookupAt: LatLng? = null
    private var altitudeLookupNeedsTerrain = false
    private var altitudeGen = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val isStickyRestart = intent == null
        var pendingResume: (() -> Unit)? = null
        // After a restart by the system the session is gone; seed the anchor first, then resume routines once in foreground.
        if (isStickyRestart && !session.state.value.active) {
            val restored = app.controller.prepareRestore(app.automation::resume)
            if (!restored.active) {
                shutDown(force = true)
                return START_NOT_STICKY
            }
            pendingResume = restored.resumeRoutine
        }
        when (intent?.action) {
            ACTION_PAUSE -> session.pause()
            ACTION_RESUME -> if (!app.access.refresh()) app.controller.stop() else session.resume()
            ACTION_STOP -> app.controller.stop()
        }
        when (resolveStartCommand(intent?.action, inForeground, session.state.value.active, isStickyRestart)) {
            StartCommandOutcome.SHUTDOWN_WITHOUT_FOREGROUND -> {
                shutDown(force = true)
                return START_NOT_STICKY
            }
            StartCommandOutcome.ENTER_FOREGROUND_THEN_SHUTDOWN -> {
                enterForeground()
                shutDown(force = true)
                return START_NOT_STICKY
            }
            StartCommandOutcome.ENTER_FOREGROUND_AND_RUN -> {
                if (!inForeground && !enterForeground()) {
                    app.controller.stop()
                    shutDown(force = true)
                    return START_NOT_STICKY
                }
                pendingResume?.invoke()
                if (!session.state.value.active) {
                    shutDown(force = true)
                    return START_NOT_STICKY
                }
                begin()
                return START_STICKY
            }
        }
    }

    private fun enterForeground(): Boolean = synchronized(notificationLock) {
        if (destroyed) return@synchronized false
        try {
            createChannel()
            val state = session.state.value
            val text = NotificationText.of(state, app.store.prefs.value.settings.units, app.runner.status.value?.text)
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(state, text), type)
            inForeground = true
            lastNotified = text
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun begin() {
        if (loop?.isActive != true) {
            val gen = loopGen.incrementAndGet()
            loop = scope.launch(Dispatchers.Default) { run(gen) }
        }
        if (collectorsStarted) return
        collectorsStarted = true
        scope.launch {
            session.state.map { it.active }.distinctUntilChanged().collect { if (!it) shutDown(force = false) }
        }
        // Persist paused flag on run-state transitions so OS START_STICKY never auto-resumes a paused mock pin.
        scope.launch {
            session.state.map { it.run == RunState.PAUSED }.distinctUntilChanged().collect { paused ->
                app.store.setLastPaused(paused)
            }
        }
        scope.launch {
            session.state.map { it.injecting }.distinctUntilChanged().collect { injecting ->
                app.store.updatePrefs { if (it.injecting == injecting) it else it.copy(injecting = injecting) }
            }
        }
        scope.launch {
            fun remember(held: Place?, along: RouteProgress? = null) = app.store.updatePrefs {
                if (it.held == held && it.heldAlong == along) it else it.copy(held = held, heldAlong = along)
            }
            session.state.map { isTravelling(it) to if (isTravelling(it)) null else heldPlace(it) }.distinctUntilChanged().collectLatest { (travelling, held) ->
                if (!travelling) return@collectLatest remember(held)
                while (true) {
                    remember(heldPlace(session.state.value), session.routeProgress())
                    delay(TRAVEL_SAVE_MS)
                }
            }
        }
        // Stop cleanly if mock-location permission is revoked while a pin is paused and parked.
        scope.launch {
            app.access.allowed.collect { allowed ->
                if (!allowed && session.state.value.active) app.controller.stop()
            }
        }
        scope.launch {
            session.state.map { it.active && it.joystick.visible }.distinctUntilChanged().collect { visible ->
                if (visible && app.access.canDrawOverlays()) {
                    overlay.show()
                } else {
                    overlay.hide()
                    if (visible && !app.access.canDrawOverlays()) session.showJoystick(false)
                }
            }
        }
        // Persist lastPlace & lastLinger=true whenever any linger session (Building or Area, incl. route arrival) activates.
        scope.launch {
            session.state.map { s ->
                if (s.active && s.mode == MoveMode.LINGER) {
                    (s.origin ?: s.position)?.let { at -> s.name to at }
                } else {
                    null
                }
            }.distinctUntilChanged().collect { entry ->
                if (entry != null) {
                    val (name, at) = entry
                    app.store.updatePrefs { it.copy(lastPlace = Place("last", name, at), lastLinger = true) }
                }
            }
        }
        scope.launch(Dispatchers.Default) {
            // Only query Overpass while actively running in Building mode without a known outline yet.
            session.state.map { s ->
                val target = when {
                    s.run != RunState.RUNNING -> null
                    s.lingerConfig.mode != LingerMode.BUILDING -> null
                    s.lingerAt != null -> s.lingerAt
                    s.mode == MoveMode.LINGER &&
                        s.lingerRadiusM == null &&
                        s.building == null &&
                        s.buildingLookup != BuildingLookupState.NOT_FOUND -> s.origin
                    else -> null
                }
                target?.let { it to session.buildingLookupToken() }
            }.distinctUntilChanged().collectLatest { target ->
                if (target == null) return@collectLatest
                val (at, token) = target
                var attempt = 0
                while (currentCoroutineContext().isActive) {
                    delay(buildingRetryDelayMs(attempt))
                    if (session.buildingLookupToken() != token) break
                    val (answered, building) = try {
                        true to app.buildings.at(at)
                    } catch (_: IOException) {
                        currentCoroutineContext().ensureActive()
                        false to null
                    }
                    currentCoroutineContext().ensureActive()
                    session.linger(at, building, answered = answered, expectedToken = token)
                    if (answered) break
                    attempt++
                }
            }
        }
        scope.launch(Dispatchers.Default) {
            val manager = getSystemService(NotificationManager::class.java)
            var lastPushAt = SystemClock.elapsedRealtime()
            // Conflate raw state before formatting strings so 5 Hz motion ticks do not allocate discarded NotificationText objects.
            combine(session.state, app.store.prefs, app.runner.status) { s, p, r -> Triple(s, p.settings.units, r?.text) }
                .conflate()
                .collect { (s, units, routineText) ->
                    if (!s.active) return@collect
                    val text = NotificationText.of(s, units, routineText)
                    val previous = lastNotified
                    if (text == previous) return@collect
                    val structural = previous == null || text.structuralKey != previous.structuralKey
                    val minGapMs = notificationMinGapMs(structural, powerManager.isInteractive)
                    val elapsed = SystemClock.elapsedRealtime() - lastPushAt
                    if (elapsed < minGapMs) delay(minGapMs - elapsed)
                    val pushed = synchronized(notificationLock) {
                        if (!inForeground || destroyed) return@synchronized false
                        val latest = session.state.value
                        if (!latest.active) return@synchronized false
                        val latestText = NotificationText.of(latest, app.store.prefs.value.settings.units, app.runner.status.value?.text)
                        if (latestText == lastNotified) return@synchronized false
                        val notified = try {
                            if (manager != null) {
                                manager.notify(NOTIFICATION_ID, notification(latest, latestText))
                                true
                            } else {
                                false
                            }
                        } catch (_: RuntimeException) {
                            false
                        }
                        if (notified) lastNotified = latestText
                        notified
                    }
                    if (pushed) lastPushAt = SystemClock.elapsedRealtime()
                }
        }
    }

    private suspend fun run(myGen: Long) {
        var last = SystemClock.elapsedRealtimeNanos()
        var lastFixPosition: LatLng? = null
        var providersRemoved = false
        var consecutiveProviderErrors = 0
        try {
            while (scope.isActive) {
                val now = SystemClock.elapsedRealtimeNanos()
                val dt = clampTickDt((now - last) / 1e9, session.state.value.mode)
                last = now
                val settings = app.store.prefs.value.settings
                val fix = session.tickByClock(dt)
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
                if (isStaleAltitudeCache(lastFixPosition, fix.position)) {
                    // Reset indoor scatter & heading wave on >50 km teleports so prior indoor drift never bleeds into a new city.
                    fuzz = LocationFuzz()
                    bearingWave = 0.0
                }
                lastFixPosition = fix.position
                fuzz.advance(dt, fix.indoors)
                advanceBearingWave(dt)
                val altSample = altitude(fix, settings.autoAltitude, settings.altitudeM, dt)
                val (altitudeM, mslAltitudeM) = applyVerticalJitter(altSample, settings.jitter, fuzz::altitude)
                val preState = session.state.value
                val hasBearing = shouldReportBearing(fix.speedMps, preState.mode, preState.route?.playing == true)
                val out = OutgoingFix(
                    position = if (settings.jitter) fuzz.position(fix.position) else fix.position,
                    accuracyM = if (settings.jitter) fuzz.accuracy(settings.accuracyM) else LocationFuzz.clampAccuracy(settings.accuracyM),
                    altitudeM = altitudeM,
                    bearing = if (settings.jitter) jitterBearing(fix.bearing, fix.speedMps, bearingWave, fix.indoors) else fix.bearing,
                    speedMps = if (settings.jitter) fuzz.speed(fix.speedMps) else fix.speedMps,
                    indoors = fix.indoors,
                    hasBearing = hasBearing,
                    mslAltitudeM = mslAltitudeM,
                )
                try {
                    providers.push(out)
                    consecutiveProviderErrors = 0
                } catch (_: SecurityException) {
                    // Another app was picked as the mock location app. The setup card takes it from here.
                    app.access.refresh()
                    app.controller.stop()
                    return
                } catch (_: RuntimeException) {
                    // Retry once after a short pause on transient provider hiccups if mock access is still held.
                    if (consecutiveProviderErrors == 0 && app.access.refresh()) {
                        consecutiveProviderErrors++
                        // The providers keep the last position until they are replaced, rather than let real fixes in.
                        delay(PROVIDER_RETRY_DELAY_MS)
                        providers.remove()
                        continue
                    }
                    app.controller.stop()
                    return
                }
                // Keep CPU awake while moving, cruising, waiting on an active route, or resolving an Overpass building lookup.
                val currentState = session.state.value
                val holdAwake = shouldHoldCpuAwake(
                    speedMps = fix.speedMps,
                    routePlaying = currentState.route?.playing == true,
                    lingerPending = currentState.lingerAt != null,
                    cruiseRunning = currentState.run == RunState.RUNNING && currentState.joystick.cruise,
                )
                holdCpu(holdAwake)
                val interval = if (fix.speedMps > 0 || currentState.route?.playing == true) settings.movingIntervalMs else settings.stillIntervalMs
                withTimeoutOrNull(interval) { session.wake.receive() }
            }
        } finally {
            if (loopGen.get() == myGen) {
                holdCpu(false)
                providers.remove()
            }
        }
    }

    /** A route's own elevation wins, then the terrain. Null until the first lookup is back. */
    private fun altitude(fix: MockFix, auto: Boolean, manual: Double, dt: Double): AltitudeSample? {
        if (!auto) {
            val toCancel = synchronized(altitudeLock) {
                if (altitudeLookup?.isActive == true || ground != null || altitudeAt != null || altitudeLookupAt != null) {
                    altitudeGen++
                    val prev = altitudeLookup
                    altitudeLookup = null
                    altitudeLookupAt = null
                    altitudeLookupNeedsTerrain = false
                    ground = null
                    altitudeAt = null
                    prev
                } else {
                    null
                }
            }
            toCancel?.cancel()
            altitude = null
            return AltitudeSample(manual, mslM = null)
        }
        val needTerrain = fix.elevation == null
        var toCancel: Job? = null
        var launchGen = 0L
        var launchRefreshGeoid = false
        var fallbackGeoidOffset = 0.0
        var shouldLaunch = false
        var staleCache = false
        val here: Ground?
        synchronized(altitudeLock) {
            val looked = altitudeAt
            staleCache = isStaleAltitudeCache(looked, fix.position)
            // Only clear cached altitude on a true teleport (>50 km); continuous driving refreshes geoid seamlessly without 3D dropouts.
            if (staleCache) {
                altitudeGen++
                altitudeAt = null
                ground = null
            }
            val currentGround = ground
            if (altitudeLookup?.isActive == true && shouldCancelAltitudeLookup(
                    lookupAt = altitudeLookupAt,
                    position = fix.position,
                    lookupNeedsTerrain = altitudeLookupNeedsTerrain,
                    needTerrain = needTerrain,
                    hasGround = currentGround != null,
                )
            ) {
                altitudeGen++
                toCancel = altitudeLookup
                altitudeLookup = null
                altitudeLookupAt = null
                altitudeLookupNeedsTerrain = false
            }
            val effectiveLooked = if (staleCache) null else looked
            val refreshGeoid = needsGeoidRefresh(effectiveLooked, fix.position)
            val needsLookup = shouldLookupAltitude(
                looked = effectiveLooked,
                position = fix.position,
                hasGround = currentGround?.covers(needTerrain) == true,
                needTerrain = needTerrain,
                jumped = refreshGeoid,
            )
            if (altitudeLookup?.isActive != true && needsLookup) {
                launchGen = altitudeGen
                launchRefreshGeoid = refreshGeoid
                fallbackGeoidOffset = currentGround?.geoidOffset ?: 0.0
                altitudeLookupAt = fix.position
                altitudeLookupNeedsTerrain = needTerrain
                shouldLaunch = true
            }
            here = currentGround
        }
        if (staleCache) altitude = null
        toCancel?.cancel()
        if (shouldLaunch) {
            val target = fix.position
            val job = scope.launch(Dispatchers.IO) {
                val offset = if (launchRefreshGeoid) app.elevation.geoidOffset(target) else fallbackGeoidOffset
                val found = if (needTerrain) app.elevation.at(target) else null
                val wake = synchronized(altitudeLock) {
                    if (altitudeGen != launchGen) return@launch
                    if (!needTerrain || found != null) {
                        ground = Ground(found, offset)
                        altitudeAt = target
                        altitudeLookupAt = null
                        altitudeLookupNeedsTerrain = false
                        true
                    } else {
                        false
                    }
                }
                if (wake) {
                    session.wake.trySend(Unit)
                } else {
                    // Offline: keep altitudeAt unset so coming back online fetches real ground height,
                    // while keeping altitudeLookupAt intact so the 30 s backoff is not self-cancelled on the next tick.
                    delay(OFFLINE_ALTITUDE_BACKOFF_MS)
                    synchronized(altitudeLock) {
                        if (altitudeGen == launchGen) {
                            altitudeLookupAt = null
                            altitudeLookupNeedsTerrain = false
                        }
                    }
                }
            }
            val cancelNew = synchronized(altitudeLock) {
                if (altitudeGen == launchGen && !destroyed) {
                    altitudeLookup = job
                    false
                } else {
                    true
                }
            }
            if (cancelNew) job.cancel()
        }
        if (here == null) return null
        // Past the end of a route with elevation of its own, the last height holds until the terrain is known.
        val next = when (val height = fix.elevation ?: here.height) {
            null -> altitude
            else -> smoothAltitude(altitude, height + here.geoidOffset, dt)
        } ?: return null
        altitude = next
        val msl = (next - here.geoidOffset).takeIf { it.isFinite() }
        return AltitudeSample(next, msl)
    }

    private fun advanceBearingWave(dt: Double) {
        if (!dt.isFinite() || dt <= 0.0) return
        val keep = exp(-dt / BEARING_CORRELATION_S)
        val kick = sqrt((1.0 - keep * keep).coerceAtLeast(0.0))
        bearingWave = (bearingWave * keep + kick * bearingRandom.nextGaussian()).coerceIn(-2.0, 2.0)
    }

    /** What was looked up for a place. [height] is null when a route's own elevation made the terrain unnecessary. */
    internal class Ground(val height: Double?, val geoidOffset: Double) {
        fun covers(needTerrain: Boolean) = !needTerrain || height != null
    }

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

    private fun shutDown(force: Boolean = false) {
        val shouldStop = synchronized(notificationLock) {
            if (!force && session.state.value.active) return@synchronized false
            inForeground = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            true
        }
        if (!shouldStop) return
        if (latestStartId >= 0) stopSelf(latestStartId) else stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay.onConfigurationChanged(newConfig)
    }

    override fun onDestroy() {
        synchronized(notificationLock) {
            inForeground = false
            destroyed = true
        }
        scope.cancel()
        synchronized(altitudeLock) {
            altitudeGen++
            altitudeLookup = null
            altitudeLookupAt = null
            altitudeLookupNeedsTerrain = false
        }
        overlay.hide()
        providers.close()
        try {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        } catch (_: RuntimeException) {
            // Best-effort cleanup if notification service is unavailable during shutdown.
        }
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
        try {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        } catch (_: RuntimeException) {
            // Notification service transiently unavailable; startForeground handles failure cleanly.
        }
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
            builder.addAction(0, "Resume", command(ACTION_RESUME, REQ_RESUME))
        } else {
            builder.addAction(0, "Pause", command(ACTION_PAUSE, REQ_PAUSE))
        }
        builder.addAction(0, "Stop", command(ACTION_STOP, REQ_STOP))
        return builder.build()
    }

    private fun command(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MockActionReceiver::class.java).setAction(action)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getBroadcast(this, requestCode, intent, flags)
    }

    internal data class NotificationText(
        val title: String,
        val body: String,
        val mode: String,
        val run: RunState,
        val routine: String?,
        val lingerRadiusM: Int? = null,
        val cruise: Boolean = false,
        val lap: Int? = null,
    ) {
        val structuralKey: String get() = "$run|$mode|$title|${lingerRadiusM ?: ""}|$cruise|${lap ?: ""}|${routine.orEmpty()}"

        companion object {
            fun of(s: MockState, units: Units, routine: String?): NotificationText {
                val cruising = s.run == RunState.RUNNING && s.mode == MoveMode.JOYSTICK && s.joystick.cruise
                val route = s.route
                val body = buildList {
                    routine?.let { routineDetail(it, s.name) }?.let(::add)
                    s.position?.let { add(Format.coordinates(it, 5)) }
                    when {
                        s.run == RunState.PAUSED && s.mode != MoveMode.ROUTE -> add("real location in use")
                        s.mode == MoveMode.ROUTE && route != null -> {
                            val parts = buildList {
                                if (s.run == RunState.PAUSED) add("Paused")
                                if (route.lap > 1 && !route.finished) add("Lap ${route.lap}")
                                if (route.finished) add("Arrived")
                                else add("${Format.distance(route.remaining, units)} left")
                            }
                            add(parts.joinToString(" · "))
                        }
                        s.mode == MoveMode.LINGER && s.lingerRadiusM != null -> {
                            add(Format.radius(s.lingerRadiusM, units))
                            if (s.lingerReturning) add("walking back")
                            if (s.speedMps > 0) add(Format.speed(s.speedMps * 3.6, units))
                        }
                        cruising -> {
                            val kmh = if (s.speedMps > 0) s.speedMps * 3.6 else s.joystick.speedKmh
                            add("Cruise · ${Format.speedFine(kmh, units)}")
                        }
                        s.speedMps > 0 -> add(if (s.mode == MoveMode.JOYSTICK) Format.speedFine(s.speedMps * 3.6, units) else Format.speed(s.speedMps * 3.6, units))
                    }
                }.joinToString("  ·  ")
                return NotificationText(
                    title = s.name.ifEmpty { "Mock location" },
                    body = body,
                    mode = s.modeLabel,
                    run = s.run,
                    routine = routine,
                    lingerRadiusM = s.lingerRadiusM?.takeIf { it.isFinite() }?.roundToInt(),
                    cruise = cruising,
                    lap = if (s.mode == MoveMode.ROUTE) route?.lap else null,
                )
            }
        }
    }

    internal data class AltitudeSample(val ellipsoidalM: Double, val mslM: Double?)

    internal enum class StartCommandOutcome {
        ENTER_FOREGROUND_AND_RUN,
        ENTER_FOREGROUND_THEN_SHUTDOWN,
        SHUTDOWN_WITHOUT_FOREGROUND,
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
        private const val TRAVEL_SAVE_MS = 30_000L
        private const val WAKELOCK_TIMEOUT_MS = 60_000L
        private const val WAKELOCK_REFRESH_MS = 30_000L
        private const val OFFLINE_ALTITUDE_BACKOFF_MS = 30_000L
        private const val PROVIDER_RETRY_DELAY_MS = 500L
        private const val MAX_LOCAL_STEP_SECONDS = 2.0
        private const val GEOID_REFRESH_M = 2_000.0
        private const val TELEPORT_RESET_M = 50_000.0
        private const val BEARING_CORRELATION_S = 6.0
        private val BUILDING_RETRY_MS = longArrayOf(0L, 15_000L, 60_000L, 300_000L)

        internal fun buildingRetryDelayMs(attempt: Int): Long =
            BUILDING_RETRY_MS[attempt.coerceIn(0, BUILDING_RETRY_MS.lastIndex)]

        internal fun shouldHoldCpuAwake(
            speedMps: Double,
            routePlaying: Boolean,
            lingerPending: Boolean,
            cruiseRunning: Boolean,
        ): Boolean = (speedMps.isFinite() && speedMps > 0.0) || routePlaying || lingerPending || cruiseRunning

        /** Reports heading while moving or at brief halts during a playing route, but drops it when paused/arrived/stationary. */
        internal fun shouldReportBearing(speedMps: Double, mode: MoveMode, routePlaying: Boolean): Boolean =
            (speedMps.isFinite() && speedMps > 0.05) || (mode == MoveMode.ROUTE && routePlaying)

        /** Applies identical vertical jitter offset to WGS84 ellipsoidal and MSL altitudes so geoid separation stays exact. */
        internal fun applyVerticalJitter(
            sample: AltitudeSample?,
            jitterEnabled: Boolean,
            jitteredEllipsoidal: (Double) -> Double,
        ): Pair<Double?, Double?> {
            if (sample == null || !sample.ellipsoidalM.isFinite()) return null to null
            val baseEllipsoidal = LocationFuzz.clampAltitude(sample.ellipsoidalM)
            val outEllipsoidal = if (jitterEnabled) {
                LocationFuzz.clampAltitude(jitteredEllipsoidal(baseEllipsoidal))
            } else {
                baseEllipsoidal
            }
            val delta = outEllipsoidal - baseEllipsoidal
            val outMsl = sample.mslM?.takeIf { it.isFinite() }?.let { rawMsl ->
                LocationFuzz.clampAltitude(rawMsl + delta)
            }
            return outEllipsoidal to outMsl
        }

        /** Smooths altitude transitions while staying strictly immune to non-finite [target] or [current] values. */
        internal fun smoothAltitude(current: Double?, target: Double, dt: Double): Double? {
            if (!target.isFinite()) return current?.takeIf { it.isFinite() }
            val prev = current?.takeIf { it.isFinite() } ?: return target
            if (abs(target - prev) > 200.0) return target
            val safeDt = if (dt.isFinite() && dt > 0.0) dt else 0.0
            val alpha = (safeDt * 0.5).coerceIn(0.0, 1.0)
            return prev + (target - prev) * alpha
        }

        internal fun isTeleportJump(looked: LatLng?, position: LatLng): Boolean =
            looked == null || Geo.distance(looked, position) > TELEPORT_RESET_M

        internal fun isStaleAltitudeCache(looked: LatLng?, position: LatLng): Boolean =
            looked != null && Geo.distance(looked, position) > TELEPORT_RESET_M

        internal fun shouldCancelAltitudeLookup(
            lookupAt: LatLng?,
            position: LatLng,
            lookupNeedsTerrain: Boolean = false,
            needTerrain: Boolean = true,
            hasGround: Boolean = false,
        ): Boolean =
            lookupAt == null ||
                Geo.distance(lookupAt, position) > TELEPORT_RESET_M ||
                (lookupNeedsTerrain && !needTerrain && !hasGround)

        internal fun needsGeoidRefresh(looked: LatLng?, position: LatLng): Boolean =
            looked == null || Geo.distance(looked, position) > GEOID_REFRESH_M

        /**
         * Adds subtle, correlated heading wobble while moving (wider when walking, tighter when
         * driving) and stays strictly 0 deg while halted so red lights/stops never spin the arrow.
         */
        internal fun jitterBearing(
            baseDeg: Double,
            speedMps: Double,
            wave: Double,
            indoors: Boolean = false,
        ): Double {
            if (!baseDeg.isFinite()) return 0.0
            val normBase = ((baseDeg % 360.0) + 360.0) % 360.0
            if (!speedMps.isFinite() || speedMps <= 0.3 || !wave.isFinite()) return normBase
            val maxSpreadDeg = when {
                speedMps < 2.5 -> if (indoors) 3.5 else 2.0
                speedMps < 8.0 -> 1.2
                else -> 0.7
            }
            val offset = (wave.coerceIn(-2.0, 2.0) / 2.0) * maxSpreadDeg
            val result = ((normBase + offset) % 360.0 + 360.0) % 360.0
            return if (result >= 360.0) 0.0 else result
        }

        /** See [io.github.brunoalumn.pinpoint.data.Prefs.held]. */
        internal fun heldPlace(state: MockState): Place? =
            if (state.injecting && (state.mode != MoveMode.LINGER) && (state.mode != MoveMode.PINNED || state.position != state.origin)) {
                state.position?.let { Place("last", state.name, it) }
            } else {
                null
            }

        /** Whether [heldPlace] keeps changing. */
        internal fun isTravelling(state: MockState): Boolean = state.run == RunState.RUNNING &&
            (state.mode == MoveMode.JOYSTICK || (state.mode == MoveMode.ROUTE && state.route?.finished == false))

        /** A routine that was not paused finds its own way back instead. */
        internal fun outlivesRestart(prefs: Prefs): Boolean = prefs.run == null || prefs.lastPaused

        internal fun shouldRestoreStickyPlace(lastPlace: Place?, lastPaused: Boolean): Boolean =
            !lastPaused && lastPlace != null && Geo.isValid(lastPlace.at.lat, lastPlace.at.lng)

        /** Resolves a valid anchor place to synchronously seed the session during a START_STICKY routine resume. */
        internal fun stickyRoutineAnchor(run: RoutineRun?, lastPlace: Place?): Place? {
            if (run == null || run.step !in run.routine.steps.indices || !run.routine.isReady) return null
            val step = run.routine.steps[run.step]
            val validLast = lastPlace?.takeIf { Geo.isValid(it.at.lat, it.at.lng) }
            val validStepPlace = step.place?.takeIf { Geo.isValid(it.at.lat, it.at.lng) }
            val routePoint = step.route?.let { r ->
                val pt = if (run.until == null) {
                    r.path.firstOrNull { Geo.isValid(it.lat, it.lng) }
                } else {
                    r.path.lastOrNull { Geo.isValid(it.lat, it.lng) }
                }
                pt?.let { Place("route", r.name, it.latLng) }
            }
            return if (run.until == null) {
                validLast ?: routePoint ?: validStepPlace
            } else {
                validStepPlace ?: routePoint ?: validLast
            }
        }

        internal fun resolveStartCommand(
            action: String?,
            inForeground: Boolean,
            activeAfterAction: Boolean,
            isStickyRestart: Boolean,
        ): StartCommandOutcome = when {
            action == ACTION_STOP -> StartCommandOutcome.SHUTDOWN_WITHOUT_FOREGROUND
            isStickyRestart && !activeAfterAction -> StartCommandOutcome.SHUTDOWN_WITHOUT_FOREGROUND
            !activeAfterAction && !inForeground -> StartCommandOutcome.ENTER_FOREGROUND_THEN_SHUTDOWN
            !activeAfterAction -> StartCommandOutcome.SHUTDOWN_WITHOUT_FOREGROUND
            else -> StartCommandOutcome.ENTER_FOREGROUND_AND_RUN
        }

        internal fun clampTickDt(dtSeconds: Double, mode: MoveMode): Double {
            if (!dtSeconds.isFinite() || dtSeconds <= 0.0) return 0.0
            // Lingering takes care of long steps itself, as its rests go by the clock.
            return if (mode == MoveMode.ROUTE || mode == MoveMode.LINGER) dtSeconds else dtSeconds.coerceAtMost(MAX_LOCAL_STEP_SECONDS)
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
