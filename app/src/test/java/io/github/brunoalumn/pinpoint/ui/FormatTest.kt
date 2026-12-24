package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatTest {

    @Test
    fun nonFiniteNumbersNeverThrow() {
        assertEquals("0 m", Format.distance(Double.NaN, Units.METRIC))
        assertEquals("0 m", Format.distance(Double.POSITIVE_INFINITY, Units.METRIC))
        assertEquals("0 m", Format.distance(-10.0, Units.METRIC))
        assertEquals("0 ft", Format.distance(Double.NaN, Units.IMPERIAL))

        assertEquals("0 km/h", Format.speed(Double.NaN, Units.METRIC))
        assertEquals("0 mph", Format.speed(Double.NEGATIVE_INFINITY, Units.IMPERIAL))

        assertEquals("0 m", Format.meters(Double.NaN, Units.METRIC))
        assertEquals("0 ft", Format.meters(Double.POSITIVE_INFINITY, Units.IMPERIAL))

        assertEquals("0 s", Format.duration(Double.NaN))
        assertEquals("0 s", Format.duration(Double.POSITIVE_INFINITY))
        assertEquals("0 s", Format.duration(-5.0))

        assertEquals("0.000000, 0.000000", Format.coordinates(LatLng(Double.NaN, Double.NEGATIVE_INFINITY)))
    }

    @Test
    fun minuteOfDayNormalizesNegativeAndOverflowValues() {
        assertEquals("00:00", Format.minuteOfDay(0))
        assertEquals("08:30", Format.minuteOfDay(8 * 60 + 30))
        assertEquals("00:05", Format.minuteOfDay(24 * 60 + 5))
        assertEquals("23:55", Format.minuteOfDay(-5))
    }

    @Test
    fun daysHandlesPresetsAndFiltersOutOfRangeValues() {
        assertEquals("Every day", Format.days((1..7).toSet()))
        assertEquals("Weekdays", Format.days((1..5).toSet()))
        assertEquals("Weekends", Format.days(setOf(6, 7)))
        assertEquals("Mon, Wed", Format.days(setOf(3, 1, 0, -2, 8, 99)))
        assertEquals("", Format.days(setOf(-1, 0, 9)))
    }

    @Test
    fun durationAndMetricImperialFormatting() {
        assertEquals("45 s", Format.duration(45.0))
        assertEquals("2 min", Format.duration(120.0))
        assertEquals("1 h 5 min", Format.duration(3900.0))
        assertEquals("500 m", Format.distance(500.0, Units.METRIC))
        assertEquals("31 mph", Format.speed(50.0, Units.IMPERIAL))
        assertTrue(Format.bytes(-100L).startsWith("0"))
    }
}
