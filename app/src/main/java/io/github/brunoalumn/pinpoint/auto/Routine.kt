package io.github.brunoalumn.pinpoint.auto

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** How a step gets to its place. Null [mode] is a jump. */
@Serializable
enum class Travel(val label: String, val mode: DirectionsMode?) {
    TELEPORT("Jump", null),
    DRIVE("Drive", DirectionsMode.DRIVE),
    TRANSIT("Transit", DirectionsMode.TRANSIT),
    WALK("Walk", DirectionsMode.WALK),
    CYCLE("Cycle", DirectionsMode.CYCLE),
}

/** Go somewhere, or play a saved route, and then stay. The first step of a routine is where it starts. */
@Immutable
@Serializable
data class Step(
    val place: Place? = null,
    val route: SavedRoute? = null,
    val by: Travel = Travel.TELEPORT,
    val linger: Boolean = true,
    val minutes: Int = 30,
    /** Minute of the day to stay until. Wins over [minutes]. */
    val until: Int? = null,
    /** Placeholder label for an unfilled template step until a place or route is chosen. */
    val hint: String? = null,
) {
    val hasTarget: Boolean get() = place != null || route != null
    val name: String get() = route?.name ?: place?.name ?: hint?.takeIf { it.isNotBlank() } ?: "Unnamed"

    /** When to move on, having arrived at [now]. */
    fun leaveAt(now: Long, zone: ZoneId): Long {
        val minute = until ?: return now + minutes.coerceIn(0, MAX_STAY_MINUTES).toLong() * 60_000L
        val next = nextTime(ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone), minute).toInstant().toEpochMilli()
        // Arriving at 17:35 for a stay until 17:30 means running late, not staying till tomorrow.
        // 19h accommodates a 25-hour DST fall-back day while still catching arrivals 1m..5h late.
        return if (next - now > LATE_MS) now else next
    }

    companion object {
        private const val LATE_MS = 19 * 3_600_000L
        internal const val MAX_STAY_MINUTES = 7 * 24 * 60
    }
}

@Serializable
enum class AtEnd(val label: String, val detail: String) {
    STAY("Stay", "Keeps you at the last place until you stop it"),
    STOP("Stop", "Goes back to your real location"),
    REPEAT("Repeat", "Starts again with the first step"),
}

/** Start at [minute] of the day on [days], where 1 is Monday. */
@Immutable
@Serializable
data class Schedule(val minute: Int = 8 * 60, val days: Set<Int> = (1..5).toSet(), val on: Boolean = true) {
    fun next(now: ZonedDateTime): ZonedDateTime? {
        if (!on || days.none { it in 1..7 }) return null
        val time = localTime(minute)
        var date = now.toLocalDate()
        val today = ZonedDateTime.of(date, time, now.zone)
        if (!today.isAfter(now)) date = date.plusDays(1)
        repeat(7) {
            if (date.dayOfWeek.value in days) return ZonedDateTime.of(date, time, now.zone)
            date = date.plusDays(1)
        }
        return null
    }
}

@Immutable
@Serializable
data class Routine(
    val id: String = "",
    val name: String = "",
    val steps: List<Step> = emptyList(),
    val atEnd: AtEnd = AtEnd.STAY,
    val schedule: Schedule? = null,
) {
    /** True when the routine has at least one step and every step points to a real place or route. */
    val isReady: Boolean get() = steps.isNotEmpty() && steps.all { it.hasTarget }
    val missingStepCount: Int get() = steps.count { !it.hasTarget }
}

/** A routine under way, kept on disk so that it survives the process. */
@Immutable
@Serializable
data class RoutineRun(
    val routine: Routine,
    val step: Int,
    val until: Long? = null,
    /** How often it has started over. After the first time, the way to the first step is travelled too. */
    val lap: Int = 0,
    /** Where the way to [step] began. */
    val at: LatLng? = null,
) {
    /** The name of the place before [step], or empty if it is the first. */
    val origin: String
        get() = (routine.steps.getOrNull(step - 1) ?: routine.steps.lastOrNull().takeIf { lap > 0 })?.name.orEmpty()
}

private fun localTime(minute: Int): LocalTime {
    val normalized = Math.floorMod(minute, 24 * 60)
    return LocalTime.of(normalized / 60, normalized % 60)
}

private fun nextTime(now: ZonedDateTime, minute: Int): ZonedDateTime {
    val time = localTime(minute)
    val date = now.toLocalDate()
    val today = ZonedDateTime.of(date, time, now.zone)
    if (today.isAfter(now)) return today
    // During a DST fall-back repeated hour, check the later overlap instant on the same day before rolling to tomorrow.
    val laterOverlap = today.withLaterOffsetAtOverlap()
    return if (laterOverlap.isAfter(now)) laterOverlap else ZonedDateTime.of(date.plusDays(1), time, now.zone)
}
