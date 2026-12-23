package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Units
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object Format {
    private const val KM_PER_MILE = 1.609344
    private const val FEET_PER_M = 3.28084

    /** Always with a decimal point, so what is shown can be pasted back in anywhere. */
    fun coordinates(p: LatLng, digits: Int = 6): String =
        String.format(Locale.ROOT, "%.${digits}f, %.${digits}f", p.lat, p.lng)

    fun distance(m: Double, units: Units): String = when (units) {
        Units.METRIC -> if (m < 1000) "${m.roundToInt()} m" else "${scaled(m / 1000)} km"
        Units.IMPERIAL -> {
            val miles = m / 1000 / KM_PER_MILE
            if (miles < 0.19) "${(m * FEET_PER_M).roundToInt()} ft" else "${scaled(miles)} mi"
        }
    }

    fun speed(kmh: Double, units: Units): String = when (units) {
        Units.METRIC -> "${kmh.roundToInt()} km/h"
        Units.IMPERIAL -> "${(kmh / KM_PER_MILE).roundToInt()} mph"
    }

    /** Heights and accuracies. */
    fun meters(m: Double, units: Units): String = when (units) {
        Units.METRIC -> "${m.roundToInt()} m"
        Units.IMPERIAL -> "${(m * FEET_PER_M).roundToInt()} ft"
    }

    fun duration(seconds: Double): String {
        val s = seconds.roundToLong().coerceAtLeast(0)
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${(s + 30) / 60} min"
            else -> {
                val minutes = (s + 30) / 60
                "${minutes / 60} h ${minutes % 60} min"
            }
        }
    }

    fun minuteOfDay(minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", minute / 60 % 24, minute % 60)

    /** Days of the week from 1 for Monday, such as "Weekdays" or "Mon, Wed". */
    fun days(days: Set<Int>): String = when (days) {
        (1..7).toSet() -> "Every day"
        (1..5).toSet() -> "Weekdays"
        setOf(6, 7) -> "Weekends"
        else -> days.sorted().joinToString(", ") { DAYS[it - 1] }
    }

    val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    fun bytes(b: Long): String = String.format(Locale.getDefault(), "%.1f MB", b / 1024.0 / 1024.0)

    private fun scaled(v: Double) = when {
        v < 10 -> String.format(Locale.getDefault(), "%.2f", v)
        v < 100 -> String.format(Locale.getDefault(), "%.1f", v)
        else -> v.roundToInt().toString()
    }
}
