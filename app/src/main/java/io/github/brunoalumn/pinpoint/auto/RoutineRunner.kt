package io.github.brunoalumn.pinpoint.auto

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.core.toRoutePoint
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.RoutePlanner
import io.github.brunoalumn.pinpoint.net.Suggestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Immutable
data class RoutineStatus(val routine: Routine, val step: Int, val text: String, val staying: Boolean)

/** What a routine needs from the rest of the app. */
interface Stage {
    val state: StateFlow<MockState>
    val zone: ZoneId
    fun now(): Long
    /** Monotonic clock in milliseconds for duration stays; defaults to [now] for virtual-clock tests. */
    fun elapsed(): Long = now()
    /** Whether the phone shows 14:32 rather than 2:32 PM. */
    val is24Hour: Boolean get() = true
    fun teleport(place: Place, linger: Boolean): Boolean

    /** Only a [listed] route shows up in the history. [along] is how much of it to skip. */
    fun play(route: SavedRoute, listed: Boolean = true, along: RouteProgress? = null): Boolean
    fun stop()
    suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion>

    /** Asks for [RoutineRunner.wake] at that time, even if the phone sleeps. Null withdraws it. */
    fun wakeAt(time: Long?)
    fun remember(run: RoutineRun?)
    fun failed(routine: Routine)

    /** Keeps the CPU awake during off-screen route planning between steps. */
    fun stayAwake(timeoutMs: Long = 30_000L) {}
    fun releaseWakeLock() {}
}

/** Carries out one routine at a time. Anything the user does by hand ends it. */
class RoutineRunner(private val stage: Stage, private val scope: CoroutineScope) {
    private val _status = MutableStateFlow<RoutineStatus?>(null)
    val status: StateFlow<RoutineStatus?> = _status.asStateFlow()

    private val nudge = Channel<Unit>(Channel.CONFLATED)
    private val skipSignal = MutableStateFlow(0L)
    @Volatile private var skipped = false
    private var job: Job? = null
    @Volatile private var generation = 0L

    /**
     * Runs up to the first wait before returning, so that Android sees the service start in time.
     * [along] is how much of the saved route in step [from] is already behind.
     */
    fun start(routine: Routine, from: Int = 0, until: Long? = null, lap: Int = 0, along: RouteProgress? = null) {
        cancel()
        if (from !in routine.steps.indices) return
        if (!routine.isReady) {
            stage.failed(routine)
            return
        }
        val runId = synchronized(this) { ++generation }
        val launched = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                run(routine, from, until, lap, along, runId)
            } finally {
                finish(runId)
            }
        }
        val superseded = synchronized(this) {
            if (generation == runId) {
                if (launched.isActive) job = launched
                false
            } else {
                true
            }
        }
        if (superseded) launched.cancel()
    }

    /** Leaves for the next step now. */
    fun skip() {
        skipped = true
        skipSignal.value = skipSignal.value + 1
        wake()
    }

    fun wake() {
        nudge.trySend(Unit)
    }

    /**
     * Reconciles an active saved routine against library edits, deletions, or backup replacements.
     * Synthetic command runs (blank id) and harmless name/schedule-only edits are left running.
     */
    fun syncLibrary(routines: List<Routine>) {
        val active = _status.value?.routine ?: return
        if (active.id.isEmpty()) return
        val current = routines.firstOrNull { it.id == active.id }
        val stale = current == null || !current.isReady || current.steps.map(::unnamed) != active.steps.map(::unnamed) || current.atEnd != active.atEnd
        if (stale) cancel()
    }

    /** A place that gets its name late is still the same place. */
    private fun unnamed(step: Step) = step.copy(place = step.place?.copy(name = ""))

    fun cancel() {
        val (toCancel, gen) = synchronized(this) {
            val next = ++generation
            val prev = job
            job = null
            _status.value = null
            prev to next
        }
        toCancel?.cancel()
        if (generation == gen) {
            stage.wakeAt(null)
            stage.remember(null)
        }
    }

    private fun cancelIfCurrent(runId: Long) {
        val (toCancel, gen) = synchronized(this) {
            if (generation != runId) return
            val next = ++generation
            val prev = job
            job = null
            _status.value = null
            prev to next
        }
        toCancel?.cancel()
        if (generation == gen) {
            stage.wakeAt(null)
            stage.remember(null)
        }
    }

    private fun finish(runId: Long) {
        val cleared = synchronized(this) {
            if (generation == runId) {
                job = null
                _status.value = null
                true
            } else {
                false
            }
        }
        if (cleared && generation == runId) {
            stage.wakeAt(null)
            stage.remember(null)
        }
    }

    private suspend fun run(routine: Routine, from: Int, until: Long?, startLap: Int, startAlong: RouteProgress?, runId: Long) = coroutineScope {
        var index = from
        var deadline = until
        var plan: Plan? = null
        // Found earlier, but from too far away. Still better than nothing in a dead spot.
        var spare: Plan? = null
        var before = stage.state.value.name
        var lap = startLap
        var along = startAlong
        var skippedWhilePaused = false
        // Once mocking is on, stopping it or steering by hand means the user has taken over.
        var watch: Job? = null
        var watchingLoop = false
        fun watch(includeLoop: Boolean) {
            if (watch != null && (!includeLoop || watchingLoop)) return
            watch?.cancel()
            watchingLoop = includeLoop
            val steering = Steering(stage.state.value)
            watch = launch {
                stage.state.first {
                    !it.active || steering.tookOver(it) ||
                        (includeLoop && it.route != null && it.route.route.loop != LoopMode.ONCE)
                }
                cancelIfCurrent(runId)
            }
        }
        if (stage.state.value.active) watch(includeLoop = false)

        while (true) {
            var step = routine.steps[index]
            // The way back to the start is travelled like the last stretch.
            if (lap > 0 && index == 0) step = step.copy(by = routine.steps.last().by)
            // A saved routine starts at its first place, whatever that step was before the steps were rearranged.
            else if (index == 0 && routine.id.isNotEmpty()) step = step.copy(by = Travel.TELEPORT)
            if (deadline == null) {
                var skippedAhead = skippedWhilePaused
                skippedWhilePaused = false
                // Looking up the way can take a while, and being cut off meanwhile must not lose the routine.
                stage.remember(RoutineRun(routine, index, null, lap, stage.state.value.position))
                if (plan == null) {
                    val waiting = stage.state.value.run == RunState.PAUSED
                    val skips = skipSignal.value
                    stage.stayAwake(PLAN_WAKE_TIMEOUT_MS)
                    plan = try {
                        plan(step, before, stage.now())
                    } finally {
                        stage.releaseWakeLock()
                    }
                    // Pausing meanwhile gives the real location back, which setting off now would undo.
                    if (!waiting && stage.state.value.run == RunState.PAUSED) {
                        skippedAhead = skippedAhead || holdWhilePaused(skips)
                    }
                    val found = plan
                    val kept = spare
                    if (found != null && kept != null && kept.quality < found.quality) plan = kept
                }
                // Buses do not leave early. Whoever is in a hurry can skip this wait too.
                val departs = plan?.departs
                if (!skippedAhead && departs != null && departs > stage.now()) {
                    stage.remember(RoutineRun(routine, index, null, lap, stage.state.value.position))
                    show(routine, index, "Leaving for ${step.name} at ${clock(departs)}", staying = true)
                    val waiting = { _: Long -> show(routine, index, "Leaving for ${step.name} at ${clock(departs)}", staying = true) }
                    val start = plan.route.path.firstOrNull()?.latLng
                    // Wandering goes on while waiting, so set off early enough to walk to the stop.
                    while (true) {
                        val now = stage.state.value
                        if (now.run == RunState.PAUSED) {
                            if (waitUntil(stage.now())) break
                            continue
                        }
                        val gap = now.position?.let { at -> start?.let { Geo.distance(at, it) } } ?: 0.0
                        val slack = departs - stage.now() - (gap / TravelMode.WALK.cruise * 1_000).toLong()
                        if (slack <= 0) break
                        val last = now.mode != MoveMode.LINGER
                        // Walk over and wait at the stop. A sleeping phone could miss checks any closer together.
                        if (!last && slack <= WAIT_AT_STOP_MS) {
                            val at = now.position
                            if (at != null && start != null) stage.play(walk(at, start, "To the stop"), listed = false)
                            waitUntil(departs, onTargetUpdated = waiting)
                            break
                        }
                        // Look again before even the briskest wandering could have made it too far.
                        val hurried = waitUntil(
                            initialTarget = stage.now() + if (last) slack else (slack / WANDER_MARGIN).toLong(),
                            onTargetUpdated = waiting,
                        )
                        if (hurried || last) break
                    }
                }
            }
            val doing = when {
                plan != null -> "On the way to"
                step.route != null && deadline == null -> "Along"
                else -> "At"
            }
            show(routine, index, "$doing ${step.name}")
            stage.remember(RoutineRun(routine, index, deadline, lap, stage.state.value.position))
            if (!go(step, plan, resumed = deadline != null, along)) {
                watch?.cancel()
                stage.failed(routine)
                return@coroutineScope
            }
            watch(includeLoop = true)
            along = null
            plan = null
            spare = null
            before = step.name
            stage.state.first { it.route == null || it.route.finished }

            val next = routine.steps.getOrNull(index + 1) ?: routine.steps.first().takeIf { routine.atEnd == AtEnd.REPEAT }
            if (next == null && routine.atEnd == AtEnd.STAY) break
            val leave = deadline ?: step.leaveAt(stage.now(), stage.zone).coerceAtLeast(stage.now() + 1_000)
            deadline = null
            stage.remember(RoutineRun(routine, index, leave, lap))
            show(routine, index, "At ${step.name} until ${clock(leave)}", staying = true)
            // Asking ahead means a sleeping phone, or a dead spot, does not hold up the departure.
            val ahead = async {
                next?.let { plan(if (index == routine.steps.lastIndex) it.copy(by = step.by) else it, before, leave) }
            }
            var targetAdjusted = false
            val hurried = waitUntil(
                initialTarget = leave,
                adjustBackwardJump = step.until == null,
                onTimezoneChange = if (step.until != null) { now, zone, _ -> step.leaveAt(now, zone) } else null,
                onTargetUpdated = { updatedTarget ->
                    if (updatedTarget != leave) targetAdjusted = true
                    stage.remember(RoutineRun(routine, index, updatedTarget, lap))
                    show(routine, index, "At ${step.name} until ${clock(updatedTarget)}", staying = true)
                },
            )
            skippedWhilePaused = hurried && stage.state.value.run == RunState.PAUSED
            if (!hurried && !targetAdjusted && ahead.isCompleted && !ahead.isCancelled) {
                val prepared = ahead.await()
                val expiredTransit = prepared?.departs != null && prepared.departs + STALE_DEPARTURE_MS < stage.now()
                // If planning ahead only produced an offline straight-line fallback or an expired transit leg, retry now.
                if (prepared != null && prepared.quality != Quality.STRAIGHT && !expiredTransit) {
                    // Wandering went on after the way was looked up, so it may start a good walk from here.
                    val strayed = stage.state.value.position?.let { Geo.distance(it, prepared.from) } ?: 0.0
                    if (strayed <= STRAYED_M) plan = prepared else spare = prepared
                }
            }
            ahead.cancel()
            if (next == null) {
                watch?.cancel()
                finish(runId)
                stage.stop()
                return@coroutineScope
            }
            index++
            if (index > routine.steps.lastIndex) {
                index = 0
                lap++
            }
        }
        watch?.cancel()
    }

    /** Best first. A [SUBSTITUTE] is a walk or drive because no public transport was found. */
    private enum class Quality { ASKED_FOR, SUBSTITUTE, STRAIGHT }

    private class Plan(val from: LatLng, val route: SavedRoute, val departs: Long?, val quality: Quality = Quality.ASKED_FOR)

    private fun go(step: Step, plan: Plan?, resumed: Boolean, along: RouteProgress?): Boolean {
        val now = stage.state.value
        return when {
            step.route != null && !resumed -> stage.play(step.route.copy(loop = LoopMode.ONCE, linger = step.linger), along = along)
            step.route != null -> {
                val end = step.route.path.lastOrNull() ?: return false
                stage.teleport(Place("", step.name, end.latLng), step.linger)
            }
            step.place == null -> false
            plan != null && now.active -> {
                val route = now.position?.let { startingFrom(it, plan.route) } ?: plan.route
                stage.play(route.copy(linger = step.linger))
            }
            else -> stage.teleport(step.place, step.linger)
        }
    }

    /** The way to [step] from here, leaving at [departAt]. Null when it is a jump or already there. */
    private suspend fun plan(step: Step, before: String, departAt: Long): Plan? {
        val mode = step.by.mode ?: return null
        val to = step.place ?: return null
        val from = stage.state.value.position ?: return null
        val far = Geo.distance(from, to.at)
        if (far < 1) return null
        val name = "${before.ifEmpty { "Here" }} to ${to.name}"
        val line = RoutePlanner.straight(listOf(from.toRoutePoint(), to.at.toRoutePoint(to.name)))
        // Around the corner. Not worth looking up a way.
        if (far < 40) return Plan(from, SavedRoute("", name, track = line, path = line, speedKmh = DirectionsMode.WALK.kmh), null)
        find(from, to.at, mode, departAt)?.let { s -> return Plan(from, s.toRoute(name, to.name), s.startsAt) }
        if (mode == DirectionsMode.TRANSIT) {
            val instead = if (far < 2_500) DirectionsMode.WALK else DirectionsMode.DRIVE
            find(from, to.at, instead, departAt)?.let { return Plan(from, it.toRoute(name, to.name), null, Quality.SUBSTITUTE) }
        }
        // Better a straight line than no trip at all.
        return Plan(from, SavedRoute("", name, track = line, path = line, speedKmh = mode.kmh), null, Quality.STRAIGHT)
    }

    private suspend fun find(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): Suggestion? {
        repeat(TRIES) { attempt ->
            try {
                return stage.directions(from, to, mode, departAt)
                    .filter { s -> s.startsAt.let { it == null || it - departAt < LONGEST_WAIT_MS } }
                    .minByOrNull { (it.startsAt ?: 0) + it.seconds * 1000 }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                if (attempt < TRIES - 1) delay(8_000)
            } catch (_: RuntimeException) {
                return null
            }
        }
        return null
    }

    /** Returns once the pause is over, or true if [skip] was used since there were [skips] of them. */
    private suspend fun holdWhilePaused(skips: Long): Boolean {
        combine(stage.state, skipSignal) { s, now -> s.run != RunState.PAUSED || now != skips }.first { it }
        return skipSignal.value != skips
    }

    /** True if the wait was cut short by [skip]. */
    private suspend fun waitUntil(
        initialTarget: Long,
        adjustBackwardJump: Boolean = false,
        onTimezoneChange: ((now: Long, zone: ZoneId, currentTarget: Long) -> Long)? = null,
        onTargetUpdated: ((Long) -> Unit)? = null,
    ): Boolean {
        skipped = false
        var target = initialTarget
        val elapsedDeadline = if (adjustBackwardJump) {
            stage.elapsed() + (initialTarget - stage.now()).coerceAtLeast(0L)
        } else {
            null
        }
        var lastZone = stage.zone
        while (!skipped) {
            val now = stage.now()
            val currentZone = stage.zone
            var updated = false
            val left = if (elapsedDeadline != null) {
                val monoLeft = elapsedDeadline - stage.elapsed()
                val wallLeft = target - now
                if (monoLeft <= 0L || wallLeft <= 0L) break
                val nextLeft = if (wallLeft - monoLeft > CLOCK_JUMP_THRESHOLD_MS) {
                    target = now + monoLeft
                    updated = true
                    monoLeft
                } else {
                    minOf(wallLeft, monoLeft)
                }
                if (currentZone != lastZone) {
                    lastZone = currentZone
                    updated = true
                }
                nextLeft
            } else {
                if (currentZone != lastZone) {
                    lastZone = currentZone
                    if (onTimezoneChange != null) {
                        target = onTimezoneChange(now, currentZone, target)
                    }
                    updated = true
                }
                val remaining = target - now
                if (remaining <= 0L) break
                remaining
            }
            if (updated) onTargetUpdated?.invoke(target)
            stage.wakeAt(target)
            withTimeoutOrNull(left) { nudge.receive() }
        }
        stage.wakeAt(null)
        // A paused pin holds the routine too, unless the user explicitly skips.
        if (!skipped && stage.state.value.run == RunState.PAUSED) {
            val snap = skipSignal.value
            combine(stage.state, skipSignal) { s, sig ->
                s.run != RunState.PAUSED || sig != snap || skipped
            }.first { it }
        }
        return skipped
    }

    private fun show(routine: Routine, step: Int, text: String, staying: Boolean = false) {
        _status.value = RoutineStatus(routine, step, text, staying)
    }

    private fun clock(time: Long) = Instant.ofEpochMilli(time).atZone(stage.zone).format(if (stage.is24Hour) CLOCK_24 else CLOCK_12)

    companion object {
        private fun walk(from: LatLng, to: LatLng, name: String): SavedRoute {
            val line = RoutePlanner.straight(listOf(from.toRoutePoint(), to.toRoutePoint()))
            return SavedRoute("", name, track = line, path = line, speedKmh = DirectionsMode.WALK.kmh)
        }

        /** [route], walked to from [at] rather than jumped to. */
        internal fun startingFrom(at: LatLng, route: SavedRoute): SavedRoute {
            val start = route.path.firstOrNull() ?: return route
            val gap = Geo.distance(at, start.latLng)
            if (!gap.isFinite() || gap < 1.0) return route
            val here = at.toRoutePoint()
            val path = listOf(here) + route.path
            val trip = route.trip?.takeIf { it.fits(route.path) }?.let { trip ->
                val walk = TravelMode.WALK
                val seconds = gap / walk.cruise
                val moved = trip.legs.map { it.copy(from = it.from + 1, to = it.to + 1) }
                val first = moved.first()
                trip.copy(
                    legs = if (first.mode == walk) {
                        listOf(first.copy(from = 0, seconds = first.seconds + seconds)) + moved.drop(1)
                    } else {
                        listOf(TripLeg(walk, 0, 1, seconds = seconds)) + moved
                    },
                    limits = listOf(walk.cruise) + trip.limits,
                    halts = trip.halts.map { it.copy(at = it.at + 1) },
                )
            }
            return route.copy(
                path = path,
                track = if (route.track.isEmpty()) emptyList() else listOf(here) + route.track,
                trip = trip,
            )
        }

        /** Beyond this, another way may be better than walking back to the start of the one found. */
        private const val STRAYED_M = 150.0
        /** Every second spent wandering straight away from a stop costs up to this many seconds of slack. */
        private val WANDER_MARGIN = 1 + LingerPace.entries.maxOf { it.maxSpeedMps } / TravelMode.WALK.cruise
        private const val WAIT_AT_STOP_MS = 20 * 60_000L
        private const val TRIES = 3
        private const val LONGEST_WAIT_MS = 2 * 3_600_000L
        private const val STALE_DEPARTURE_MS = 15 * 60_000L
        private const val CLOCK_JUMP_THRESHOLD_MS = 60_000L
        private const val PLAN_WAKE_TIMEOUT_MS = 60_000L
        private val CLOCK_24: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
        private val CLOCK_12: DateTimeFormatter get() = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
    }
}

/** What a routine is doing, for below a [title] that already says where. Null if that is all there is to say. */
internal fun routineDetail(status: String, title: String): String? = when (status) {
    "At $title", "Along $title" -> null
    else -> status.removePrefix("At $title ").replaceFirstChar { it.uppercase() }
}

/** Tells steering by hand from a joystick that was only opened. Steering that was going on [since] the start is being left behind. */
internal class Steering(since: MockState) {
    private val leftBehind = since.mode == MoveMode.JOYSTICK && (since.speedMps != 0.0 || since.joystick.cruise)
    /** Where a pinned location rests. Null on the move, when only steering brings the joystick mode about. */
    private var rest = since.position.takeIf { since.mode == MoveMode.PINNED || since.mode == MoveMode.JOYSTICK }

    fun tookOver(now: MockState): Boolean {
        if (now.mode != MoveMode.JOYSTICK) {
            rest = now.position.takeIf { now.mode == MoveMode.PINNED }
            return false
        }
        if (leftBehind) return false
        return rest == null || now.position != rest || now.speedMps > 0.0 || now.joystick.cruise
    }
}
