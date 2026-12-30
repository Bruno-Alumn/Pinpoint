package io.github.brunoalumn.pinpoint.auto

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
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
    fun teleport(place: Place, linger: Boolean): Boolean
    fun play(route: SavedRoute): Boolean
    fun stop()
    suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion>

    /** Asks for [RoutineRunner.wake] at that time, even if the phone sleeps. Null withdraws it. */
    fun wakeAt(time: Long?)
    fun remember(run: RoutineRun?)
    fun failed(routine: Routine)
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

    /** Runs up to the first wait before returning, so that Android sees the service start in time. */
    fun start(routine: Routine, from: Int = 0, until: Long? = null) {
        cancel()
        if (from !in routine.steps.indices) return
        if (!routine.isReady) {
            stage.failed(routine)
            return
        }
        val runId = synchronized(this) { ++generation }
        val launched = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                run(routine, from, until, runId)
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
        val stale = current == null || !current.isReady || current.steps != active.steps || current.atEnd != active.atEnd
        if (stale) cancel()
    }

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

    private suspend fun run(routine: Routine, from: Int, until: Long?, runId: Long) = coroutineScope {
        var index = from
        var deadline = until
        var plan: Plan? = null
        var before = stage.state.value.name
        var lap = 0
        // Once mocking is on, stopping it or steering by hand means the user has taken over.
        var watch: Job? = null
        var watchingLoop = false
        fun watch(includeLoop: Boolean) {
            if (watch != null && (!includeLoop || watchingLoop)) return
            watch?.cancel()
            watchingLoop = includeLoop
            watch = launch {
                stage.state.first {
                    !it.active || it.mode == MoveMode.JOYSTICK ||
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
            if (deadline == null) {
                if (plan == null) plan = plan(step, before, stage.now())
                // Buses do not leave early. Whoever is in a hurry can skip this wait too.
                val departs = plan?.departs
                if (departs != null && departs > stage.now()) {
                    stage.remember(RoutineRun(routine, index, null))
                    show(routine, index, "Leaving for ${step.name} at ${clock(departs)}", staying = true)
                    waitUntil(
                        initialTarget = departs,
                        onTargetUpdated = { show(routine, index, "Leaving for ${step.name} at ${clock(it)}", staying = true) },
                    )
                }
            }
            show(routine, index, if (plan == null) "At ${step.name}" else "On the way to ${step.name}")
            stage.remember(RoutineRun(routine, index, deadline))
            if (!go(step, plan, resumed = deadline != null)) {
                watch?.cancel()
                stage.failed(routine)
                return@coroutineScope
            }
            watch(includeLoop = true)
            plan = null
            before = step.name
            stage.state.first { it.route == null || it.route.finished }

            val next = routine.steps.getOrNull(index + 1) ?: routine.steps.first().takeIf { routine.atEnd == AtEnd.REPEAT }
            if (next == null && routine.atEnd == AtEnd.STAY) break
            val leave = deadline ?: step.leaveAt(stage.now(), stage.zone).coerceAtLeast(stage.now() + 1_000)
            deadline = null
            stage.remember(RoutineRun(routine, index, leave))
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
                    stage.remember(RoutineRun(routine, index, updatedTarget))
                    show(routine, index, "At ${step.name} until ${clock(updatedTarget)}", staying = true)
                },
            )
            if (!hurried && !targetAdjusted && ahead.isCompleted && !ahead.isCancelled) {
                val prepared = ahead.await()
                val expiredTransit = prepared?.departs != null && prepared.departs + STALE_DEPARTURE_MS < stage.now()
                // If planning ahead only produced an offline straight-line fallback or an expired transit leg, retry now.
                if (prepared != null && !prepared.fallback && !expiredTransit) plan = prepared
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

    private class Plan(val route: SavedRoute, val departs: Long?, val fallback: Boolean = false)

    private fun go(step: Step, plan: Plan?, resumed: Boolean): Boolean {
        val now = stage.state.value
        return when {
            step.route != null && !resumed -> stage.play(step.route.copy(loop = LoopMode.ONCE, linger = step.linger))
            step.route != null -> {
                val end = step.route.path.lastOrNull() ?: return false
                stage.teleport(Place("", step.name, end.latLng), step.linger)
            }
            step.place == null -> false
            plan != null && now.active -> stage.play(plan.route.copy(linger = step.linger))
            else -> stage.teleport(step.place, step.linger)
        }
    }

    /** The way to [step] from here, leaving at [departAt]. Null when it is a jump or already there. */
    private suspend fun plan(step: Step, before: String, departAt: Long): Plan? {
        val mode = step.by.mode ?: return null
        val to = step.place ?: return null
        val from = stage.state.value.position ?: return null
        val far = Geo.distance(from, to.at)
        if (far < 40) return null
        val name = "${before.ifEmpty { "Here" }} to ${to.name}"
        find(from, to.at, mode, departAt)?.let { s -> return Plan(s.toRoute(name, to.name), s.startsAt) }
        if (mode == DirectionsMode.TRANSIT) {
            val instead = if (far < 2_500) DirectionsMode.WALK else DirectionsMode.DRIVE
            find(from, to.at, instead, departAt)?.let { return Plan(it.toRoute(name, to.name), null) }
        }
        // Better a straight line than no trip at all.
        val line = RoutePlanner.straight(listOf(from.toRoutePoint(), to.at.toRoutePoint(to.name)))
        return Plan(SavedRoute("", name, track = line, path = line, speedKmh = mode.kmh), null, fallback = true)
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

    /** True if the wait was cut short by [skip]. */
    private suspend fun waitUntil(
        initialTarget: Long,
        adjustBackwardJump: Boolean = false,
        onTimezoneChange: ((now: Long, zone: ZoneId, currentTarget: Long) -> Long)? = null,
        onTargetUpdated: ((Long) -> Unit)? = null,
    ): Boolean {
        skipped = false
        var target = initialTarget
        var lastNow = stage.now()
        var lastZone = stage.zone
        while (!skipped) {
            val now = stage.now()
            val currentZone = stage.zone
            var updated = false
            if (adjustBackwardJump && now < lastNow - CLOCK_JUMP_THRESHOLD_MS) {
                target = (target - (lastNow - now)).coerceAtLeast(now)
                updated = true
            }
            if (currentZone != lastZone) {
                lastZone = currentZone
                if (onTimezoneChange != null) {
                    target = onTimezoneChange(now, currentZone, target)
                }
                updated = true
            }
            lastNow = now
            if (updated) onTargetUpdated?.invoke(target)
            val left = target - now
            if (left <= 0) break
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

    private fun clock(time: Long) = Instant.ofEpochMilli(time).atZone(stage.zone).format(CLOCK)

    private companion object {
        const val TRIES = 3
        const val LONGEST_WAIT_MS = 2 * 3_600_000L
        const val STALE_DEPARTURE_MS = 15 * 60_000L
        const val CLOCK_JUMP_THRESHOLD_MS = 60_000L
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    }
}
