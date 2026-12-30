package io.github.brunoalumn.pinpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class LingerPhysicsTest {
    private val origin = LatLng(43.3183, -1.9812)
    private fun at(east: Double, north: Double) = Geo.destination(Geo.destination(origin, 90.0, east), 0.0, north)
    private val hall = Building(listOf(at(-20.0, -15.0), at(20.0, -15.0), at(20.0, 15.0), at(-20.0, 15.0)))

    @Test fun `near-rim outside start never gets trapped outside shrunk area or building`() {
        // 0.2 m outside a 50 m circle previously risked <0.5 m walk abort + permanent clear() trap.
        val justOutside = at(50.2, 0.0)
        for (seed in 1L..20L) {
            val l = Linger(
                building = null,
                from = justOutside,
                random = Random(seed),
                areaRadiusM = 50.0,
                paceProfile = LingerPace.NATURAL,
                center = origin,
            )
            assertTrue("seed $seed should start returning", l.returning)
            repeat(60) { l.step(1.0) }
            assertFalse("seed $seed should walk back inside circle", l.returning)
            assertTrue("seed $seed distance=${Geo.distance(origin, l.position)}", Geo.distance(origin, l.position) <= 50.2)
        }

        // 0.2 m outside a building wall must also walk smoothly indoors.
        val outsideWall = at(20.2, 0.0)
        val b = Linger(building = hall, from = outsideWall, random = Random(3), center = origin)
        assertTrue(b.returning)
        assertFalse(b.indoors)
        repeat(60) { b.step(1.0) }
        assertFalse(b.returning)
        assertTrue(b.indoors)
    }

    @Test fun `reconfigure preserves position, bearing and active stride across radius and pace edits`() {
        val l = Linger(
            building = null,
            from = origin,
            random = Random(9),
            areaRadiusM = 200.0,
            paceProfile = LingerPace.ACTIVE,
            center = origin,
        )
        // Advance until moving steadily.
        repeat(120) {
            l.step(1.0)
            if (l.speedMps > 0.0 && Geo.distance(origin, l.position) > 30.0) return@repeat
        }
        val posBefore = l.position
        val bearingBefore = l.bearing

        // Expand radius and switch to CALM -> zero teleport, zero bearing snap to North.
        l.reconfigure(building = null, areaRadiusM = 400.0, paceProfile = LingerPace.CALM, center = origin)
        assertEquals(0.0, Geo.distance(posBefore, l.position), 1e-4)
        assertEquals(bearingBefore, l.bearing, 1e-6)
        assertFalse(l.returning)

        // Now shrink radius to 15 m while far outside -> zero jump, immediately returning smoothly.
        val farPos = at(140.0, 0.0)
        val shrinker = Linger(null, from = farPos, random = Random(5), areaRadiusM = 200.0, paceProfile = LingerPace.ACTIVE, center = origin)
        repeat(15) { shrinker.step(1.0) }
        val beforeShrink = shrinker.position
        val beforeHeading = shrinker.bearing
        shrinker.reconfigure(building = null, areaRadiusM = 25.0, paceProfile = LingerPace.ACTIVE, center = origin)
        assertEquals(0.0, Geo.distance(beforeShrink, shrinker.position), 1e-4)
        assertEquals(beforeHeading, shrinker.bearing, 1e-6)
        assertTrue(shrinker.returning)
        repeat(240) { shrinker.step(1.0) }
        assertFalse(shrinker.returning)
        assertTrue(Geo.distance(origin, shrinker.position) <= 25.5)
    }

    @Test fun `reconfigure switches seamlessly between building and area without teleporting`() {
        val l = Linger(building = hall, from = origin, random = Random(2), center = origin)
        repeat(120) { l.step(1.0) }
        assertTrue(l.indoors)
        val pos1 = l.position
        val bearing1 = l.bearing

        l.reconfigure(building = null, areaRadiusM = 120.0, paceProfile = LingerPace.ACTIVE, center = origin)
        assertEquals(0.0, Geo.distance(pos1, l.position), 1e-4)
        assertEquals(bearing1, l.bearing, 1e-6)
        assertFalse(l.indoors)
        repeat(300) { l.step(1.0) }

        val pos2 = l.position
        l.reconfigure(building = hall, areaRadiusM = null, paceProfile = LingerPace.NATURAL, center = origin)
        assertEquals(0.0, Geo.distance(pos2, l.position), 1e-4)
        repeat(300) { l.step(1.0) }
        assertTrue("walks back indoors when switching back to building", l.indoors)
    }

    @Test fun `open area walking exhibits organic heading curvature and speed variation within pace bounds`() {
        val l = Linger(
            building = null,
            from = origin,
            random = Random(17),
            areaRadiusM = 300.0,
            paceProfile = LingerPace.ACTIVE,
            center = origin,
        )
        val movingSpeeds = ArrayList<Double>()
        var smallHeadingChanges = 0
        var prevBearing = l.bearing
        var prevMoving = false

        repeat(1_800) {
            l.step(0.5)
            assertTrue(Geo.distance(origin, l.position) <= 300.5)
            if (l.speedMps > 0.0) {
                assertTrue(l.speedMps in LingerPace.ACTIVE.minSpeedMps..LingerPace.ACTIVE.maxSpeedMps)
                movingSpeeds += l.speedMps
                if (prevMoving) {
                    val diff = abs((l.bearing - prevBearing + 540.0) % 360.0 - 180.0)
                    if (diff in 0.05..20.0) smallHeadingChanges++
                }
                prevMoving = true
            } else {
                prevMoving = false
            }
            prevBearing = l.bearing
        }

        assertTrue("expected varied speeds, got ${movingSpeeds.distinct().size}", movingSpeeds.distinct().size > 20)
        assertTrue("expected gentle curved heading updates, got $smallHeadingChanges", smallHeadingChanges > 10)
    }

    @Test fun `location fuzz decouples altitude drift from speed and widens vertical error indoors`() {
        val outdoor = LocationFuzz(Random(11))
        var maxOutdoorAltDelta = 0.0
        var decoupledCount = 0
        repeat(1_200) {
            outdoor.advance(1.0, indoors = false)
            val altDelta = abs(outdoor.altitude(100.0) - 100.0)
            if (altDelta > maxOutdoorAltDelta) maxOutdoorAltDelta = altDelta
            val altRatio = (outdoor.altitude(100.0) - 100.0) / 0.4
            val spdRatio = (outdoor.speed(10.0) - 10.0) / 0.2
            if (abs(altRatio - spdRatio) > 0.1) decoupledCount++
        }
        assertTrue("outdoor altitude stays within 0.8 m: $maxOutdoorAltDelta", maxOutdoorAltDelta <= 0.81)
        assertTrue("speed and altitude waves should be decoupled", decoupledCount > 500)

        val indoor = LocationFuzz(Random(11))
        var maxIndoorAltDelta = 0.0
        repeat(1_200) {
            indoor.advance(1.0, indoors = true)
            val altDelta = abs(indoor.altitude(100.0) - 100.0)
            if (altDelta > maxIndoorAltDelta) maxIndoorAltDelta = altDelta
        }
        assertTrue("indoor altitude drift ($maxIndoorAltDelta) should exceed outdoor ($maxOutdoorAltDelta)", maxIndoorAltDelta > maxOutdoorAltDelta)
        assertTrue("indoor altitude stays realistic <= 1.85 m: $maxIndoorAltDelta", maxIndoorAltDelta <= 1.85)
    }

    @Test fun `concave u-shaped courtyard and narrow diagonal buildings converge cleanly inside`() {
        // U-shaped building with an open north courtyard (from -10..10 east, 0..30 north).
        val uBuilding = Building(
            listOf(
                at(-25.0, -15.0),
                at(25.0, -15.0),
                at(25.0, 30.0),
                at(12.0, 30.0),
                at(12.0, 0.0),
                at(-12.0, 0.0),
                at(-12.0, 30.0),
                at(-25.0, 30.0),
            ),
        )
        // Starting inside the open courtyard (outside the building), must walk into a wing and stay inside.
        val fromCourtyard = at(0.0, 15.0)
        val uLinger = Linger(uBuilding, fromCourtyard, Random(4), center = origin)
        assertTrue(uLinger.returning)
        repeat(120) { uLinger.step(1.0) }
        assertTrue("entered U-shaped building from courtyard", uLinger.indoors)
        assertFalse(uLinger.returning)
        // Once inside, 30 minutes of wandering must never cross out into the courtyard void.
        repeat(1_800) {
            uLinger.step(1.0)
            assertTrue("stayed inside concave U-shaped building", Linger.distanceTo(uBuilding.outline, uLinger.position) < 0.05)
        }

        // Razor-thin diagonal building (~2 m wide, 80 m long) where random bbox sampling is sparse.
        val thinDiagonal = Building(
            listOf(
                at(-40.0, -40.0),
                at(40.0, 40.0),
                at(38.5, 41.5),
                at(-41.5, -38.5),
            ),
        )
        val thinLinger = Linger(thinDiagonal, at(10.0, -10.0), Random(6), center = origin)
        assertTrue(thinLinger.returning)
        repeat(180) { thinLinger.step(1.0) }
        assertTrue("entered thin diagonal building", thinLinger.indoors)
        assertTrue(Geo.isValid(thinLinger.position.lat, thinLinger.position.lng))
    }

    @Test fun `rapid reconfigure cascade never produces NaN, teleport spikes or stalls`() {
        val l = Linger(null, origin, Random(13), areaRadiusM = 1_000.0, paceProfile = LingerPace.ACTIVE, center = origin)
        val radii = listOf(1_000.0, 500.0, 250.0, 100.0, 25.0, 5.0, Double.NaN, -10.0, 40.0, 15.0)
        var prev = l.position
        for ((idx, r) in radii.withIndex()) {
            val pace = LingerPace.entries[idx % LingerPace.entries.size]
            val useBuilding = idx % 3 == 1
            l.reconfigure(
                building = if (useBuilding) hall else null,
                areaRadiusM = if (useBuilding) null else r,
                paceProfile = pace,
                center = origin,
            )
            assertEquals("reconfigure itself must never teleport", 0.0, Geo.distance(prev, l.position), 1e-4)
            repeat(20) {
                val before = l.position
                l.step(0.5)
                val after = l.position
                assertTrue(Geo.isValid(after.lat, after.lng))
                assertTrue(l.bearing.isFinite())
                assertTrue(l.speedMps.isFinite())
                val moved = Geo.distance(before, after)
                assertTrue("step moved too far ($moved m) at idx=$idx", moved <= pace.maxSpeedMps * 0.5 + 0.15)
                prev = after
            }
        }
        // Settle onto a final 25 m Area circle and verify guaranteed convergence inside.
        l.reconfigure(building = null, areaRadiusM = 25.0, paceProfile = LingerPace.ACTIVE, center = origin)
        repeat(300) { l.step(1.0) }
        assertFalse(l.returning)
        assertTrue(Geo.distance(origin, l.position) <= 25.5)

        // Non-finite outline coordinates are handled safely without NaN.
        val corruptOutline = listOf(origin, LatLng(Double.NaN, 0.0), at(10.0, 10.0))
        assertEquals(Double.POSITIVE_INFINITY, Linger.distanceTo(corruptOutline, origin), 0.0)
        assertEquals(0.0, Linger.area(corruptOutline), 0.0)
    }

    @Test
    fun `resizing the zone never cuts a rest short`() {
        val origin = LatLng(43.3183, -1.9812)
        fun restLeft(l: Linger): Int {
            var seconds = 0
            while (l.speedMps == 0.0 && seconds < 2_000) {
                l.step(1.0)
                seconds++
            }
            return seconds
        }
        for (seed in 1L..40L) {
            val untouched = Linger(null, origin, Random(seed), areaRadiusM = 100.0)
            val resized = Linger(null, origin, Random(seed), areaRadiusM = 100.0)
            repeat(30) { resized.reconfigure(null, 100.0 + it, LingerPace.NATURAL) }
            assertEquals("seed $seed", restLeft(untouched), restLeft(resized))
        }
    }
}
