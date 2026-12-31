package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.core.ProfileMetric
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProfileBuilder
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteProfileChartTest {

    @Test
    fun valueBoundsPadsFlatElevationAndAnchorsSpeedAtZero() {
        val flat = listOf(
            RoutePoint(43.30, -1.98, 50.0),
            RoutePoint(43.31, -1.98, 52.0),
        )
        val profile = RouteProfileBuilder.build(flat, speedKmh = 20.0)!!
        val (eleMin, eleMax) = valueBounds(profile, ProfileMetric.ELEVATION)
        assertEquals(45.0, eleMin, 0.01)
        assertEquals(57.0, eleMax, 0.01)

        val (spdMin, spdMax) = valueBounds(profile, ProfileMetric.SPEED)
        assertEquals(0.0, spdMin, 0.001)
        assertEquals(23.0, spdMax, 0.01)
    }

    @Test
    fun summaryTextFormatsElevationRealisticAndSteadyProfilesInBothUnitSystems() {
        val hilly = listOf(
            RoutePoint(43.30, -1.98, 10.0),
            RoutePoint(43.31, -1.98, 110.0),
            RoutePoint(43.32, -1.98, 60.0),
        )
        val eleProfile = RouteProfileBuilder.build(hilly, speedKmh = 10.0)!!
        val metricEle = profileSummaryText(eleProfile, ProfileMetric.ELEVATION, Units.METRIC, loadingElevation = false)
        assertTrue(metricEle.contains("Elevation"))
        assertTrue(metricEle.contains("↑ 100 m"))
        assertTrue(metricEle.contains("↓ 50 m"))

        val imperialEle = profileSummaryText(eleProfile, ProfileMetric.ELEVATION, Units.IMPERIAL, loadingElevation = false)
        assertTrue(imperialEle.contains("ft"))

        val steadyNoEle = RouteProfileBuilder.build(
            listOf(RoutePoint(43.30, -1.98), RoutePoint(43.31, -1.98)),
            speedKmh = 15.0,
        )!!
        assertEquals(
            "Elevation  ·  Loading…",
            profileSummaryText(steadyNoEle, ProfileMetric.ELEVATION, Units.METRIC, loadingElevation = true),
        )
        assertEquals("Elevation and speed", profileSummaryText(steadyNoEle, ProfileMetric.SPEED, Units.METRIC, loadingElevation = false))

        val path = List(6) { i -> RoutePoint(43.30 + i * 0.001, -1.98) }
        val trip = Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 5)), List(5) { 12.0 })
        val realistic = RouteProfileBuilder.build(path, trip = trip, realistic = true)!!
        val speedSummary = profileSummaryText(realistic, ProfileMetric.SPEED, Units.METRIC, loadingElevation = false)
        assertTrue(speedSummary.contains("Avg"))
        assertTrue(speedSummary.contains("Peak"))
    }
}
