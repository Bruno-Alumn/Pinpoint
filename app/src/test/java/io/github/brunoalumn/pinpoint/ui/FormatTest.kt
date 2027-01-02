package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.auto.routineDetail
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale

class FormatTest {

    @Test
    fun favoritesShowTheirTagsWithTheFilteredOneFirst() {
        val at = LatLng(48.86061, 2.33764)
        val louvre = Place(id = "1", name = "Louvre", at = at, tags = listOf("Paris", "Museums", "Art"))
        assertEquals("Paris, Museums, Art", favoriteDetail(louvre))
        assertEquals("Museums, Paris, Art", favoriteDetail(louvre, "museums"))
        assertEquals(Format.coordinates(at), favoriteDetail(louvre.copy(tags = emptyList()), "museums"))
    }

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
    fun aRoutineDoesNotRepeatThePlaceInTheTitle() {
        assertEquals("Until 8:30 AM", routineDetail("At Home until 8:30 AM", "Home"))
        assertEquals("On the way to Work", routineDetail("On the way to Work", "Home to Work"))
        assertNull(routineDetail("At Home", "Home"))
    }

    @Test
    fun timesFollowThePhonesClock() {
        assertEquals("8:30 AM", Format.minuteOfDay(8 * 60 + 30, is24Hour = false, locale = Locale.US))
        assertEquals("12:00 AM", Format.minuteOfDay(0, is24Hour = false, locale = Locale.US))
        assertEquals("2:32 PM", Format.clock("14:32", is24Hour = false, locale = Locale.US))
        assertEquals("14:32", Format.clock("14:32", is24Hour = true))
        assertEquals("", Format.clock("", is24Hour = false))
        assertEquals("Weekdays at 08:00", Format.schedule(Schedule(), is24Hour = true))
    }

    @Test
    fun minuteOfDayNormalizesNegativeAndOverflowValues() {
        assertEquals("00:00", Format.minuteOfDay(0, is24Hour = true))
        assertEquals("08:30", Format.minuteOfDay(8 * 60 + 30, is24Hour = true))
        assertEquals("00:05", Format.minuteOfDay(24 * 60 + 5, is24Hour = true))
        assertEquals("23:55", Format.minuteOfDay(-5, is24Hour = true))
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
        assertEquals("5 km/h", Format.speedFine(5.0, Units.METRIC))
        assertEquals("9.5 km/h", Format.speedFine(9.5, Units.METRIC))
        assertEquals("0.5 km/h", Format.speedFine(0.5, Units.METRIC))
        assertEquals("60 km/h", Format.speedFine(60.4, Units.METRIC))
        assertEquals("3.1 mph", Format.speedFine(5.0, Units.IMPERIAL))
        assertEquals("9.5", Format.speedNumber(9.5, Units.METRIC))
        assertEquals("60", Format.speedNumber(60.0, Units.METRIC))
        assertEquals("0 km/h", Format.speedFine(Double.NaN, Units.METRIC))
        assertEquals("25 m", Format.radius(25.0, Units.METRIC))
        assertEquals("500 m", Format.radius(500.0, Units.METRIC))
        assertEquals("1 km", Format.radius(1_000.0, Units.METRIC))
        assertEquals("80 ft", Format.radius(25.0, Units.IMPERIAL))
        assertEquals("330 ft", Format.radius(100.0, Units.IMPERIAL))
        assertTrue(Format.radius(500.0, Units.IMPERIAL).endsWith("mi"))
        assertEquals("0 m", Format.radius(Double.NaN, Units.METRIC))
        assertTrue(Format.bytes(-100L).startsWith("0"))
    }

    @Test
    fun arrivalTimeFormats12h24hDayRolloverAndGuardsInvalidInputs() {
        val base = ZonedDateTime.of(2026, 6, 15, 14, 10, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals("14:35", Format.arrivalTime(25 * 60.0, base, is24Hour = true, zone = ZoneOffset.UTC, locale = Locale.US))
        assertEquals("2:35 PM", Format.arrivalTime(25 * 60.0, base, is24Hour = false, zone = ZoneOffset.UTC, locale = Locale.US))

        // Crossing midnight adds day offset.
        val late = ZonedDateTime.of(2026, 6, 15, 23, 50, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals("00:15 +1d", Format.arrivalTime(25 * 60.0, late, is24Hour = true, zone = ZoneOffset.UTC, locale = Locale.US))
        assertEquals("12:15 AM +1d", Format.arrivalTime(25 * 60.0, late, is24Hour = false, zone = ZoneOffset.UTC, locale = Locale.US))

        assertNull(Format.arrivalTime(0.0, base, is24Hour = true, zone = ZoneOffset.UTC))
        assertNull(Format.arrivalTime(-60.0, base, is24Hour = true, zone = ZoneOffset.UTC))
        assertNull(Format.arrivalTime(Double.NaN, base, is24Hour = true, zone = ZoneOffset.UTC))
        assertNull(Format.arrivalTime(Double.POSITIVE_INFINITY, base, is24Hour = true, zone = ZoneOffset.UTC))
        assertNull(Format.arrivalTime(400 * 86_400.0, base, is24Hour = true, zone = ZoneOffset.UTC))
    }

    @Test
    fun clockTimeFormatsSameDayAndMultiDayRollover() {
        val base = ZonedDateTime.of(2026, 6, 15, 8, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val evening = ZonedDateTime.of(2026, 6, 15, 17, 45, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val nextDay = ZonedDateTime.of(2026, 6, 16, 1, 15, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

        assertEquals("08:00", Format.clockTime(base, base, is24Hour = true, zone = ZoneOffset.UTC, locale = Locale.US))
        assertEquals("8:00 AM", Format.clockTime(base, base, is24Hour = false, zone = ZoneOffset.UTC, locale = Locale.US))
        assertEquals("17:45", Format.clockTime(evening, base, is24Hour = true, zone = ZoneOffset.UTC, locale = Locale.US))
        assertEquals("5:45 PM", Format.clockTime(evening, base, is24Hour = false, zone = ZoneOffset.UTC, locale = Locale.US))
        assertEquals("01:15 +1d", Format.clockTime(nextDay, base, is24Hour = true, zone = ZoneOffset.UTC, locale = Locale.US))
        assertEquals("1:15 AM +1d", Format.clockTime(nextDay, base, is24Hour = false, zone = ZoneOffset.UTC, locale = Locale.US))
    }

    @Test fun `library rows say in words when what they show is paused`() {
        assertEquals("Active  ·  2 km", underWay(paused = false, "2 km"))
        assertEquals("Paused  ·  2 km", underWay(paused = true, "2 km"))
        assertEquals("At Home until 17:00", routineUnderWay(paused = false, "At Home until 17:00"))
        assertEquals("Paused  ·  At Home until 17:00", routineUnderWay(paused = true, "At Home until 17:00"))
    }
}
