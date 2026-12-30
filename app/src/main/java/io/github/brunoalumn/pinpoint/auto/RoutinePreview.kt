package io.github.brunoalumn.pinpoint.auto

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.Timeline
import io.github.brunoalumn.pinpoint.data.SavedRoute
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.roundToLong

@Immutable
enum class PreviewWarningKind { MISSING_PLACE, LATE_FOR_UNTIL, REPEAT_ZERO_DURATION }

@Immutable
data class PreviewWarning(
    val stepIndex: Int,
    val kind: PreviewWarningKind,
    val message: String,
)

@Immutable
data class PreviewStep(
    val index: Int,
    val name: String,
    val hasTarget: Boolean,
    val isRoute: Boolean,
    val travel: Travel,
    val travelMeters: Double,
    val travelSeconds: Double,
    val travelEstimated: Boolean,
    val departPreviousAtMs: Long,
    val arriveAtMs: Long,
    val staySeconds: Double,
    val leaveAtMs: Long?,
    val stayUntilMinute: Int?,
    val linger: Boolean,
    val lateForUntil: Boolean,
)

@Immutable
data class ReturnLegPreview(
    val toName: String,
    val travel: Travel,
    val travelMeters: Double,
    val travelSeconds: Double,
    val departAtMs: Long,
    val arriveAtMs: Long,
)

@Immutable
data class RoutineTimeline(
    val startAtMs: Long,
    val scheduledStart: Boolean,
    val steps: List<PreviewStep>,
    val returnLeg: ReturnLegPreview?,
    val lastEventAtMs: Long,
    val totalTravelMeters: Double,
    val totalTravelSeconds: Double,
    val totalStaySeconds: Double,
    val atEnd: AtEnd,
    val warnings: List<PreviewWarning>,
) {
    val totalDurationSeconds: Double get() = ((lastEventAtMs - startAtMs).coerceAtLeast(0L)) / 1000.0
    val hasWarnings: Boolean get() = warnings.isNotEmpty()
}

/**
 * Pure offline dry-run simulator for [Routine]. Projects arrival, travel, stay, and loop/end
 * times using saved route durations or road-factored estimates, and flags timing issues early.
 */
object RoutinePreview {
    private const val MIN_TRAVEL_METERS = 40.0
    private const val TRANSIT_WAIT_SECONDS = 5.0 * 60.0

    /** Picks the default preview start: next scheduled fire time when scheduled, otherwise [nowMs] rounded to the minute. */
    fun defaultStart(routine: Routine, nowMs: Long, zone: ZoneId): Pair<Long, Boolean> {
        val schedule = routine.schedule?.takeIf { it.on }
        if (schedule != null) {
            val nowZoned = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
            schedule.next(nowZoned)?.let { return it.toInstant().toEpochMilli() to true }
        }
        return roundDownToMinute(nowMs) to false
    }

    fun roundDownToMinute(epochMs: Long): Long = Math.floorDiv(epochMs, 60_000L) * 60_000L

    fun simulate(
        routine: Routine,
        startAtMs: Long,
        zone: ZoneId,
        scheduledStart: Boolean = false,
    ): RoutineTimeline {
        if (routine.steps.isEmpty()) {
            return RoutineTimeline(
                startAtMs = startAtMs,
                scheduledStart = scheduledStart,
                steps = emptyList(),
                returnLeg = null,
                lastEventAtMs = startAtMs,
                totalTravelMeters = 0.0,
                totalTravelSeconds = 0.0,
                totalStaySeconds = 0.0,
                atEnd = routine.atEnd,
                warnings = emptyList(),
            )
        }

        val stepsOut = ArrayList<PreviewStep>(routine.steps.size)
        val warnings = ArrayList<PreviewWarning>()
        var cursorMs = startAtMs
        var lastPos: LatLng? = null
        var totalTravelMeters = 0.0
        var totalTravelSeconds = 0.0
        var totalStaySeconds = 0.0

        routine.steps.forEachIndexed { i, step ->
            val departMs = cursorMs
            val route = step.route
            val place = step.place
            var travelMeters = 0.0
            var travelSeconds = 0.0
            var estimated = false
            val effectiveTravel = if (i == 0 && route == null) Travel.TELEPORT else step.by

            when {
                route != null -> {
                    val (m, s) = routeMetrics(route)
                    travelMeters = m
                    travelSeconds = s
                    lastPos = route.path.lastOrNull { Geo.isValid(it.lat, it.lng) }?.latLng ?: lastPos
                }
                place != null -> {
                    val validAt = place.at.takeIf { Geo.isValid(it.lat, it.lng) }
                    if (i > 0 && step.by != Travel.TELEPORT && lastPos != null && validAt != null) {
                        val (m, s) = estimateTravel(lastPos, validAt, step.by)
                        travelMeters = m
                        travelSeconds = s
                        estimated = m > 0.0
                    }
                    if (validAt != null) lastPos = validAt
                }
                else -> {
                    lastPos = null
                    warnings += PreviewWarning(
                        stepIndex = i,
                        kind = PreviewWarningKind.MISSING_PLACE,
                        message = "Choose a place for ${step.name}",
                    )
                }
            }

            val arriveMs = departMs + safeDurationMs(travelSeconds)
            totalTravelMeters += travelMeters
            totalTravelSeconds += travelSeconds

            val last = i == routine.steps.lastIndex
            val endsStayingHere = last && routine.atEnd == AtEnd.STAY
            val leaveMs: Long?
            val staySeconds: Double
            var lateForUntil = false

            if (endsStayingHere) {
                leaveMs = null
                staySeconds = 0.0
                cursorMs = arriveMs
            } else {
                val computedLeave = step.leaveAt(arriveMs, zone)
                if (step.until != null && computedLeave <= arriveMs) {
                    lateForUntil = true
                    warnings += PreviewWarning(
                        stepIndex = i,
                        kind = PreviewWarningKind.LATE_FOR_UNTIL,
                        message = "Arrives after ${formatMinute(step.until)} · stay skipped",
                    )
                }
                leaveMs = computedLeave
                staySeconds = ((computedLeave - arriveMs).coerceAtLeast(0L)) / 1000.0
                totalStaySeconds += staySeconds
                cursorMs = computedLeave
            }

            stepsOut += PreviewStep(
                index = i,
                name = step.name,
                hasTarget = step.hasTarget,
                isRoute = route != null,
                travel = effectiveTravel,
                travelMeters = travelMeters,
                travelSeconds = travelSeconds,
                travelEstimated = estimated,
                departPreviousAtMs = departMs,
                arriveAtMs = arriveMs,
                staySeconds = staySeconds,
                leaveAtMs = leaveMs,
                stayUntilMinute = step.until,
                linger = step.linger,
                lateForUntil = lateForUntil,
            )
        }

        var returnLeg: ReturnLegPreview? = null
        if (routine.atEnd == AtEnd.REPEAT && routine.steps.size >= 2) {
            val first = routine.steps.first()
            val lastStep = routine.steps.last()
            // RoutineRunner replays a route step directly on lap > 0 without travelling to its start.
            val returnTravel = if (first.route != null) Travel.TELEPORT else lastStep.by
            val targetPos = if (first.route != null) null else first.place?.at
            val (rm, rs) = if (lastPos != null && targetPos != null && returnTravel != Travel.TELEPORT) {
                estimateTravel(lastPos, targetPos, returnTravel)
            } else {
                0.0 to 0.0
            }
            val backArriveMs = cursorMs + safeDurationMs(rs)
            returnLeg = ReturnLegPreview(
                toName = first.name,
                travel = returnTravel,
                travelMeters = rm,
                travelSeconds = rs,
                departAtMs = cursorMs,
                arriveAtMs = backArriveMs,
            )
            totalTravelMeters += rm
            totalTravelSeconds += rs
            cursorMs = backArriveMs
        }

        if (routine.atEnd == AtEnd.REPEAT && totalTravelSeconds <= 0.0 && totalStaySeconds <= 0.0) {
            warnings += PreviewWarning(
                stepIndex = 0,
                kind = PreviewWarningKind.REPEAT_ZERO_DURATION,
                message = "Instant loop · add a stay or travel leg so it does not hop continuously",
            )
        }

        return RoutineTimeline(
            startAtMs = startAtMs,
            scheduledStart = scheduledStart,
            steps = stepsOut,
            returnLeg = returnLeg,
            lastEventAtMs = cursorMs,
            totalTravelMeters = totalTravelMeters,
            totalTravelSeconds = totalTravelSeconds,
            totalStaySeconds = totalStaySeconds,
            atEnd = routine.atEnd,
            warnings = warnings,
        )
    }

    internal fun routeMetrics(route: SavedRoute): Pair<Double, Double> {
        val meters = Geo.length(route.path).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val trip = route.realisticTrip
        val seconds = if (trip != null) {
            Timeline(route.path, trip).seconds
        } else {
            val mps = (route.speedKmh.takeIf { it.isFinite() && it > 0.1 } ?: 5.0) / 3.6
            meters / mps
        }
        val safeSeconds = if (seconds.isFinite() && seconds > 0.0) seconds else 0.0
        return meters to safeSeconds
    }

    private fun safeDurationMs(seconds: Double): Long =
        if (seconds.isFinite() && seconds > 0.0) (seconds * 1000.0).coerceAtMost(Long.MAX_VALUE / 4.0).roundToLong() else 0L

    internal fun estimateTravel(from: LatLng, to: LatLng, travel: Travel): Pair<Double, Double> {
        if (travel == Travel.TELEPORT) return 0.0 to 0.0
        val direct = Geo.distance(from, to)
        if (!direct.isFinite() || direct < MIN_TRAVEL_METERS) return 0.0 to 0.0
        return when (travel) {
            Travel.TELEPORT -> 0.0 to 0.0
            Travel.WALK -> {
                val meters = direct * 1.20
                meters to (meters / (5.0 / 3.6))
            }
            Travel.CYCLE -> {
                val meters = direct * 1.22
                meters to (meters / (18.0 / 3.6))
            }
            Travel.DRIVE -> {
                val meters = direct * 1.25
                val kmh = when {
                    meters < 3_000.0 -> 30.0
                    meters < 15_000.0 -> 45.0
                    else -> 65.0
                }
                meters to (meters / (kmh / 3.6))
            }
            Travel.TRANSIT -> {
                val meters = direct * 1.28
                val wait = if (direct >= 500.0) TRANSIT_WAIT_SECONDS else 0.0
                meters to (meters / (22.0 / 3.6) + wait)
            }
        }
    }

    private fun formatMinute(minute: Int): String {
        val normalized = Math.floorMod(minute, 24 * 60)
        return String.format(java.util.Locale.ROOT, "%02d:%02d", normalized / 60, normalized % 60)
    }
}
