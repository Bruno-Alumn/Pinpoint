package io.github.brunoalumn.pinpoint.auto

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
@Serializable
data class Step(
    val place: Place? = null,
    val route: SavedRoute? = null,
    val by: Travel = Travel.TELEPORT,
    val linger: Boolean = true,
    val minutes: Int = 30,
    /** Minute of the day to stay until. Wins over [minutes]. */
    val until: Int? = null,
) {
    val name: String get() = route?.name ?: place?.name ?: "Unnamed"

    /** When to move on, having arrived at [now]. */
    fun leaveAt(now: Long, zone: ZoneId): Long {
        val minute = until ?: return now + minutes * 60_000L
        val next = nextTime(ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone), minute).toInstant().toEpochMilli()
        // Arriving at 17:35 for a stay until 17:30 means running late, not staying till tomorrow.
        return if (next - now > LATE_MS) now else next
    }

    companion object {
        private const val LATE_MS = 18 * 3_600_000L
    }
}

@Serializable
enum class AtEnd(val label: String) { STAY("Stay there"), STOP("Real location"), REPEAT("Start over") }

/** Start at [minute] of the day on [days], where 1 is Monday. */
@Serializable
data class Schedule(val minute: Int = 8 * 60, val days: Set<Int> = (1..5).toSet(), val on: Boolean = true) {
    fun next(now: ZonedDateTime): ZonedDateTime? {
        if (!on || days.isEmpty()) return null
        var at = nextTime(now, minute)
        while (at.dayOfWeek.value !in days) at = at.plusDays(1)
        return at
    }
}

@Serializable
data class Routine(
    val id: String = "",
    val name: String = "",
    val steps: List<Step> = emptyList(),
    val atEnd: AtEnd = AtEnd.STAY,
    val schedule: Schedule? = null,
)

/** A routine under way, kept on disk so that it survives the process. */
@Serializable
data class RoutineRun(val routine: Routine, val step: Int, val until: Long? = null)

private fun nextTime(now: ZonedDateTime, minute: Int): ZonedDateTime {
    val time = LocalTime.of(minute / 60 % 24, minute % 60)
    val today = now.with(time)
    return if (today.isAfter(now)) today else now.plusDays(1).with(time)
}
