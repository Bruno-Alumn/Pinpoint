package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Units
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object Format {
    private const val KM_PER_MILE = 1.609344
    private const val FEET_PER_M = 3.28084
    private const val MAX_ETA_SECONDS = 365.0 * 86_400.0
    private val CLOCK_24 = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /** Always with a decimal point, so what is shown can be pasted back in anywhere. */
    fun coordinates(p: LatLng, digits: Int = 6): String {
        val lat = if (p.lat.isFinite()) p.lat else 0.0
        val lng = if (p.lng.isFinite()) p.lng else 0.0
        return String.format(Locale.ROOT, "%.${digits}f, %.${digits}f", lat, lng)
    }

    fun distance(m: Double, units: Units): String {
        val safe = if (m.isFinite()) m.coerceAtLeast(0.0) else 0.0
        return when (units) {
            Units.METRIC -> if (safe < 1000) "${safe.roundToInt()} m" else "${scaled(safe / 1000)} km"
            Units.IMPERIAL -> {
                val miles = safe / 1000 / KM_PER_MILE
                if (miles < 0.19) "${(safe * FEET_PER_M).roundToInt()} ft" else "${scaled(miles)} mi"
            }
        }
    }

    fun speed(kmh: Double, units: Units): String {
        val safe = if (kmh.isFinite()) kmh.coerceAtLeast(0.0) else 0.0
        return when (units) {
            Units.METRIC -> "${safe.roundToInt()} km/h"
            Units.IMPERIAL -> "${(safe / KM_PER_MILE).roundToInt()} mph"
        }
    }

    /** Fine-precision speed for the joystick and presets (keeps `.5` / decimals under 20, trims `.0`). */
    fun speedFine(kmh: Double, units: Units): String {
        val suffix = if (units == Units.METRIC) "km/h" else "mph"
        return "${speedNumber(kmh, units)} $suffix"
    }

    /** Compact numeric speed without unit suffix, for tight preset pills on the floating joystick. */
    fun speedNumber(kmh: Double, units: Units): String {
        val safe = if (kmh.isFinite()) kmh.coerceAtLeast(0.0) else 0.0
        val value = when (units) {
            Units.METRIC -> safe
            Units.IMPERIAL -> safe / KM_PER_MILE
        }
        return if (value < 20.0) {
            val tenths = (value * 10.0).roundToInt()
            if (tenths % 10 == 0) {
                (tenths / 10).toString()
            } else {
                String.format(Locale.getDefault(), "%.1f", tenths / 10.0)
            }
        } else {
            value.roundToInt().toString()
        }
    }

    /** Heights and accuracies. */
    fun meters(m: Double, units: Units): String {
        val safe = if (m.isFinite()) m else 0.0
        return when (units) {
            Units.METRIC -> "${safe.roundToInt()} m"
            Units.IMPERIAL -> "${(safe * FEET_PER_M).roundToInt()} ft"
        }
    }

    /** Crisp radius labels for area wander presets, sliders, and map zone badges. */
    fun radius(m: Double, units: Units): String {
        val safe = if (m.isFinite()) m.coerceAtLeast(0.0) else 0.0
        return when (units) {
            Units.METRIC -> when {
                safe < 1_000.0 -> "${safe.roundToInt()} m"
                safe.roundToInt() % 1_000 == 0 -> "${safe.roundToInt() / 1_000} km"
                else -> "${String.format(Locale.getDefault(), "%.1f", safe / 1_000.0)} km"
            }
            Units.IMPERIAL -> {
                val feet = safe * FEET_PER_M
                val miles = safe / 1_000.0 / KM_PER_MILE
                if (miles < 0.2) {
                    val roundedFeet = if (feet >= 100.0) ((feet / 10.0).roundToInt() * 10) else ((feet / 5.0).roundToInt() * 5)
                    "$roundedFeet ft"
                } else {
                    "${String.format(Locale.getDefault(), "%.1f", miles)} mi"
                }
            }
        }
    }

    fun duration(seconds: Double): String {
        val s = if (seconds.isFinite()) seconds.roundToLong().coerceAtLeast(0) else 0L
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${(s + 30) / 60} min"
            else -> {
                val minutes = (s + 30) / 60
                "${minutes / 60} h ${minutes % 60} min"
            }
        }
    }

    fun minuteOfDay(minute: Int, is24Hour: Boolean, locale: Locale = Locale.getDefault()): String {
        val time = LocalTime.ofSecondOfDay(Math.floorMod(minute, 24 * 60) * 60L)
        return if (is24Hour) CLOCK_24.format(time) else DateTimeFormatter.ofPattern("h:mm a", locale).format(time)
    }

    /** Puts a time that came as "14:32" the way the phone shows times. */
    fun clock(time: String?, is24Hour: Boolean, locale: Locale = Locale.getDefault()): String {
        val parsed = runCatching { LocalTime.parse(time) }.getOrNull() ?: return time.orEmpty()
        return minuteOfDay(parsed.toSecondOfDay() / 60, is24Hour, locale)
    }

    fun schedule(schedule: Schedule, is24Hour: Boolean): String =
        "${days(schedule.days)} at ${minuteOfDay(schedule.minute, is24Hour)}"

    /** Clock time at [epochMillis], with a "+Nd" suffix when it lands on a later calendar day than [referenceMillis]. */
    fun clockTime(
        epochMillis: Long,
        referenceMillis: Long,
        is24Hour: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val ref = Instant.ofEpochMilli(referenceMillis).atZone(zone)
        val at = Instant.ofEpochMilli(epochMillis).atZone(zone)
        val time = if (is24Hour) {
            CLOCK_24.format(at)
        } else {
            DateTimeFormatter.ofPattern("h:mm a", locale).format(at)
        }
        val dayDelta = ChronoUnit.DAYS.between(ref.toLocalDate(), at.toLocalDate())
        return if (dayDelta > 0) "$time +${dayDelta}d" else time
    }

    /** Clock time when a journey with [etaSeconds] left will arrive, e.g. "14:32" or "2:32 PM". */
    fun arrivalTime(
        etaSeconds: Double,
        nowMillis: Long,
        is24Hour: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (!etaSeconds.isFinite() || etaSeconds <= 0.0 || etaSeconds > MAX_ETA_SECONDS) return null
        return clockTime(nowMillis + (etaSeconds * 1000.0).roundToLong(), nowMillis, is24Hour, zone, locale)
    }

    /** Days of the week from 1 for Monday, such as "Weekdays" or "Mon, Wed". */
    fun days(days: Set<Int>): String {
        val valid = days.filterTo(HashSet()) { it in 1..7 }
        return when (valid) {
            (1..7).toSet() -> "Every day"
            (1..5).toSet() -> "Weekdays"
            setOf(6, 7) -> "Weekends"
            else -> valid.sorted().joinToString(", ") { DAYS[it - 1] }
        }
    }

    val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val FULL_DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    fun bytes(b: Long): String = String.format(Locale.getDefault(), "%.1f MB", b.coerceAtLeast(0L) / 1024.0 / 1024.0)

    fun backupDate(
        epochMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (epochMillis <= 0L) return null
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zone)
        return DateTimeFormatter.ofPattern("MMM d, yyyy", locale).format(zoned)
    }

    private fun scaled(v: Double) = when {
        v < 10 -> String.format(Locale.getDefault(), "%.2f", v)
        v < 100 -> String.format(Locale.getDefault(), "%.1f", v)
        else -> v.roundToInt().toString()
    }
}
