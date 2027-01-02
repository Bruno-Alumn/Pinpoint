package io.github.brunoalumn.pinpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteProfileTest {

    private fun line(count: Int, elevations: List<Double?>? = null): List<RoutePoint> =
        List(count) { i ->
            RoutePoint(
                lat = 43.3183 + i * 0.001,
                lng = -1.9812,
                ele = elevations?.getOrNull(i),
            )
        }

    @Test
    fun returnsNullForEmptySingleOrZeroLengthPath() {
        assertNull(RouteProfileBuilder.build(emptyList()))
        assertNull(RouteProfileBuilder.build(listOf(RoutePoint(43.0, -2.0, 10.0))))
        val same = RoutePoint(43.0, -2.0, 10.0)
        assertNull(RouteProfileBuilder.build(listOf(same, same)))
    }

    @Test
    fun buildsElevationProfileWithGainLossAndMinMax() {
        val path = listOf(
            RoutePoint(43.3180, -1.9810, 10.0),
            RoutePoint(43.3200, -1.9810, 110.0),
            RoutePoint(43.3220, -1.9810, 60.0),
            RoutePoint(43.3240, -1.9810, 90.0),
        )
        val profile = RouteProfileBuilder.build(path, trip = null, realistic = false, speedKmh = 12.0, sampleCount = 61)
        assertNotNull(profile)
        profile!!
        assertTrue(profile.hasElevation)
        val ele = profile.elevation!!
        assertEquals(10.0, ele.minM, 0.5)
        assertEquals(110.0, ele.maxM, 0.5)
        // +100 m climb, -50 m descent, +30 m climb => gain 130 m, loss 50 m.
        assertEquals(130.0, ele.gainM, 1.5)
        assertEquals(50.0, ele.lossM, 1.5)
        assertEquals(12.0, profile.speed.avgKmh, 0.01)
        assertEquals(12.0, profile.speed.maxKmh, 0.01)
        assertFalse(profile.speed.realistic)
        assertEquals(ProfileMetric.ELEVATION, profile.preferredMetric(ProfileMetric.ELEVATION))
    }

    @Test
    fun sparseElevationPointsAreInterpolatedSmoothly() {
        val path = line(5, listOf(20.0, null, null, null, 100.0))
        val profile = RouteProfileBuilder.build(path, sampleCount = 9)
        assertNotNull(profile)
        profile!!
        assertTrue(profile.hasElevation)
        val mid = profile.sampleAt(0.5f)!!
        assertEquals(60.0, mid.elevationM!!, 1.0)
    }

    @Test
    fun nonFiniteElevationsAreIgnoredSafely() {
        val path = line(3, listOf(Double.NaN, Double.POSITIVE_INFINITY, 25.0))
        val profile = RouteProfileBuilder.build(path, speedKmh = 5.0)
        assertNotNull(profile)
        profile!!
        assertFalse(profile.hasElevation)
        assertNull(profile.elevation)
        assertEquals(ProfileMetric.SPEED, profile.preferredMetric(ProfileMetric.ELEVATION))
    }

    @Test
    fun realisticTripBuildsVaryingSpeedProfileAndCapturesHalts() {
        val path = line(11)
        val trip = Trip(
            legs = listOf(TripLeg(TravelMode.DRIVE, 0, path.lastIndex)),
            limits = List(path.lastIndex) { if (it < 5) 13.9 else 8.3 }, // ~50 km/h then ~30 km/h
            halts = listOf(Halt(at = 5, seconds = 20.0)),
        )
        val profile = RouteProfileBuilder.build(path, trip = trip, realistic = true, speedKmh = 5.0, sampleCount = 81)
        assertNotNull(profile)
        profile!!
        assertTrue(profile.speed.realistic)
        assertEquals(1, profile.speed.halts)
        assertTrue("Expected max speed above 35 km/h, was ${profile.speed.maxKmh}", profile.speed.maxKmh > 35.0)
        assertTrue("Expected average speed lower than peak due to halt/accel", profile.speed.avgKmh < profile.speed.maxKmh)
        assertTrue("Expected at least one halted sample", profile.points.any { it.halted && it.speedKmh == 0.0 })
        assertTrue(profile.points.any { it.activity != null })
    }

    @Test
    fun sampleAtInterpolatesPositionDistanceElevationAndSpeed() {
        val path = listOf(
            RoutePoint(43.30, -1.98, 0.0),
            RoutePoint(43.31, -1.98, 100.0),
        )
        val profile = RouteProfileBuilder.build(path, speedKmh = 10.0, sampleCount = 11)!!
        val start = profile.sampleAt(0f)!!
        val quarter = profile.sampleAt(0.25f)!!
        val end = profile.sampleAt(1f)!!
        assertEquals(0.0, start.elevationM!!, 0.01)
        assertEquals(25.0, quarter.elevationM!!, 0.5)
        assertEquals(100.0, end.elevationM!!, 0.01)
        assertEquals(profile.totalMeters * 0.25, quarter.distanceMeters, 1.0)
        // Clamps out-of-range and NaN fractions safely.
        assertEquals(0f, profile.sampleAt(-0.5f)!!.fraction, 0.001f)
        assertEquals(1f, profile.sampleAt(1.8f)!!.fraction, 0.001f)
        assertEquals(0f, profile.sampleAt(Float.NaN)!!.fraction, 0.001f)
    }

    @Test
    fun sampleIndicesCoversEndpointsAndCapsLength() {
        assertEquals(emptyList<Int>(), RouteProfileBuilder.sampleIndices(0, 10))
        assertEquals(listOf(0), RouteProfileBuilder.sampleIndices(1, 10))
        assertEquals(listOf(0, 1, 2, 3), RouteProfileBuilder.sampleIndices(4, 10))
        val indices = RouteProfileBuilder.sampleIndices(200, 24)
        assertEquals(24, indices.size)
        assertEquals(0, indices.first())
        assertEquals(199, indices.last())
        assertTrue(indices.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun interpolateElevationsFillsIntermediatePointsByDistance() {
        val path = line(5)
        val enriched = RouteProfileBuilder.interpolateElevations(path, mapOf(0 to 10.0, 4 to 50.0))
        assertEquals(5, enriched.size)
        assertEquals(10.0, enriched[0].ele!!, 0.01)
        assertEquals(20.0, enriched[1].ele!!, 0.5)
        assertEquals(30.0, enriched[2].ele!!, 0.5)
        assertEquals(40.0, enriched[3].ele!!, 0.5)
        assertEquals(50.0, enriched[4].ele!!, 0.01)
    }

    @Test
    fun lapAndChartFractionsRoundTripAcrossLoopModes() {
        // ONCE: identity
        assertEquals(0.4f, RouteProfileBuilder.chartFractionForLap(0.4f, LoopMode.ONCE, 1000.0, 1000.0), 0.001f)
        assertEquals(0.4f, RouteProfileBuilder.lapFractionFromChart(0.4f, 0.1f, LoopMode.ONCE, 1000.0, 1000.0), 0.001f)

        // PING_PONG: outbound (0..0.5) mirrors return (0.5..1.0)
        assertEquals(0.6f, RouteProfileBuilder.chartFractionForLap(0.3f, LoopMode.PING_PONG, 1000.0, 2000.0), 0.001f)
        assertEquals(0.6f, RouteProfileBuilder.chartFractionForLap(0.7f, LoopMode.PING_PONG, 1000.0, 2000.0), 0.001f)
        assertEquals(0.3f, RouteProfileBuilder.lapFractionFromChart(0.6f, 0.2f, LoopMode.PING_PONG, 1000.0, 2000.0), 0.001f)
        assertEquals(0.7f, RouteProfileBuilder.lapFractionFromChart(0.6f, 0.8f, LoopMode.PING_PONG, 1000.0, 2000.0), 0.001f)

        // LOOP: main path 800m inside 1000m lap (with 200m closing leg)
        assertEquals(0.5f, RouteProfileBuilder.chartFractionForLap(0.4f, LoopMode.LOOP, 800.0, 1000.0), 0.001f)
        assertEquals(1.0f, RouteProfileBuilder.chartFractionForLap(0.95f, LoopMode.LOOP, 800.0, 1000.0), 0.001f)
        assertEquals(0.4f, RouteProfileBuilder.lapFractionFromChart(0.5f, 0.2f, LoopMode.LOOP, 800.0, 1000.0), 0.001f)

        // Non-finite inputs clamp cleanly to 0
        assertEquals(0f, RouteProfileBuilder.chartFractionForLap(Float.NaN, LoopMode.ONCE, 1000.0, 1000.0), 0.001f)
        assertEquals(0f, RouteProfileBuilder.lapFractionFromChart(Float.NaN, Float.NaN, LoopMode.PING_PONG, 1000.0, 2000.0), 0.001f)
    }

    @Test
    fun `small errors of a recorded track are not counted as climb`() {
        val flat = List(3600) { 50.0 + if (it % 2 == 0) 0.6 else -0.6 }
        assertEquals(0.0 to 0.0, RouteProfileBuilder.climb(flat))
        // A noisy hill of 100 m, up and down again.
        val hill = List(2001) { (100.0 - kotlin.math.abs(it - 1000) / 10.0) + if (it % 2 == 0) 0.5 else -0.5 }
        val (up, down) = RouteProfileBuilder.climb(hill)
        assertEquals(100.0, up, 2.0)
        assertEquals(100.0, down, 2.0)
        assertEquals(0.0 to 0.0, RouteProfileBuilder.climb(emptyList()))
    }

    @Test
    fun interpolateClampsEdgesClimbApplies3mHysteresisFromDescentAndBuildGuardsMismatchedTrip() {
        // 1. interpolateElevations filters invalid/out-of-range keys, clamps edges, and handles coincident vertices.
        val path5 = line(5)
        val interpolated = RouteProfileBuilder.interpolateElevations(
            path5,
            mapOf(-1 to 999.0, 1 to 20.0, 2 to Double.NaN, 3 to 60.0, 9 to 888.0),
        )
        assertEquals(listOf(20.0, 20.0, 40.0, 60.0, 60.0).size, interpolated.size)
        listOf(20.0, 20.0, 40.0, 60.0, 60.0).forEachIndexed { idx, expected ->
            assertEquals(expected, requireNotNull(interpolated[idx].ele), 1e-3)
        }

        val tooFew = RouteProfileBuilder.interpolateElevations(path5, mapOf(0 to 10.0, 4 to Double.NaN))
        assertTrue(tooFew.all { it.ele == null })

        val same = RoutePoint(43.3183, -1.9812)
        val coincident = RouteProfileBuilder.interpolateElevations(listOf(same, same, same), mapOf(0 to 10.0, 2 to 30.0))
        assertEquals(10.0, requireNotNull(coincident[0].ele), 1e-6)
        assertEquals(20.0, requireNotNull(coincident[1].ele), 1e-6)
        assertEquals(30.0, requireNotNull(coincident[2].ele), 1e-6)

        // 2. climb applies exact 3.0m hysteresis threshold and handles descent-first reversal.
        assertEquals(0.0 to 0.0, RouteProfileBuilder.climb(listOf(50.0, 52.9, 50.0)))
        assertEquals(3.0 to 0.0, RouteProfileBuilder.climb(listOf(50.0, 53.0)))
        assertEquals(0.0 to 3.0, RouteProfileBuilder.climb(listOf(50.0, 47.0)))
        val (up, down) = RouteProfileBuilder.climb(listOf(100.0, 90.0, 92.9, 85.0, 88.0, 95.0))
        assertEquals(10.0, up, 1e-6)
        assertEquals(15.0, down, 1e-6)

        // 3. build ignores mismatched Trip (!trip.fits(path)) and falls back to steady speedKmh.
        val path4 = line(4)
        val mismatchedTrip = Trip(
            legs = listOf(TripLeg(TravelMode.WALK, 0, 1)),
            limits = listOf(1.4),
            halts = emptyList(),
        )
        assertFalse(mismatchedTrip.fits(path4))
        val fallback = requireNotNull(RouteProfileBuilder.build(path4, mismatchedTrip, realistic = true, speedKmh = 14.0))
        assertFalse(fallback.speed.realistic)
        assertEquals(14.0, fallback.speed.avgKmh, 1e-6)

        // 4. RouteProfile.sampleAt handles empty, single-point, and one-sided null elevation fallback.
        val dummySpeed = SpeedSummary(avgKmh = 5.0, maxKmh = 5.0, minKmh = 5.0, halts = 0, realistic = false)
        assertNull(RouteProfile(0.0, emptyList(), null, dummySpeed).sampleAt(0.5f))

        val p0 = RouteProfilePoint(0f, 0.0, LatLng(43.0, -2.0), 100.0, 5.0)
        val single = RouteProfile(10.0, listOf(p0), null, dummySpeed)
        assertEquals(p0, single.sampleAt(0.5f))

        val p1 = RouteProfilePoint(1f, 100.0, LatLng(43.001, -2.0), null, 5.0)
        val partial = RouteProfile(100.0, listOf(p0, p1), null, dummySpeed)
        assertEquals(100.0, requireNotNull(partial.sampleAt(0.25f)?.elevationM), 1e-6)
        assertNull(partial.sampleAt(0.75f)?.elevationM)
    }
}
