package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LocationFuzz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class LocationFuzzTest {
    private val home = LatLng(40.4168, -3.7038)

    @Test fun `drift stays within its bound`() {
        for (seed in 0L until 20) {
            val fuzz = LocationFuzz(Random(seed))
            repeat(2_000) {
                fuzz.advance(1.0)
                assertTrue(Geo.distance(home, fuzz.position(home)) <= LocationFuzz.MAX_OFFSET_M + 1e-3)
            }
        }
    }

    @Test fun `drift is realistic in size and centred on the pin`() {
        val fuzz = LocationFuzz(Random(7))
        val fixes = List(20_000) { fuzz.advance(1.0); fuzz.position(home) }
        val mean = fixes.map { Geo.distance(home, it) }.average()
        assertTrue("mean offset was $mean m", mean in 0.5..1.0)
        val centre = LatLng(fixes.map { it.lat }.average(), fixes.map { it.lng }.average())
        assertTrue(Geo.distance(home, centre) < 0.1)
    }

    @Test fun `consecutive fixes wander instead of jumping`() {
        val fuzz = LocationFuzz(Random(3))
        fuzz.advance(60.0)
        val fixes = List(5_000) { fuzz.advance(1.0); fuzz.position(home) }
        val step = fixes.zipWithNext { a, b -> Geo.distance(a, b) }.average()
        assertTrue("mean step was $step m", step in 0.05..0.6)
        assertNotEquals(fixes[0], fixes[1])
    }

    @Test fun `it holds up near the pole`() {
        val fuzz = LocationFuzz(Random(1))
        val north = LatLng(84.9, 10.0)
        repeat(500) {
            fuzz.advance(1.0)
            assertTrue(Geo.distance(north, fuzz.position(north)) <= 1.51)
        }
    }

    @Test fun `accuracy varies a little around the setting`() {
        val fuzz = LocationFuzz(Random(5))
        val values = List(2_000) { fuzz.advance(1.0); fuzz.accuracy(10.0) }
        assertTrue(values.all { it in 8.79..11.21 })
        assertTrue(values.distinct().size > 1_000)
        assertEquals(10.0, values.average(), 0.2)
    }

    @Test fun `accuracy is clamped`() {
        val fuzz = LocationFuzz(Random(5))
        repeat(500) {
            fuzz.advance(1.0)
            assertTrue(fuzz.accuracy(1.0) >= 1.0)
            assertTrue(fuzz.accuracy(100.0) <= 100.0)
        }
        assertEquals(1.0, LocationFuzz.clampAccuracy(-5.0), 0.0)
        assertEquals(100.0, LocationFuzz.clampAccuracy(1e9), 0.0)
        assertEquals(5.0, LocationFuzz.clampAccuracy(Double.NaN), 0.0)
    }

    @Test fun `altitude is clamped`() {
        assertEquals(-500.0, LocationFuzz.clampAltitude(-11_000.0), 0.0)
        assertEquals(20_000.0, LocationFuzz.clampAltitude(1e6), 0.0)
        assertEquals(0.0, LocationFuzz.clampAltitude(Double.NaN), 0.0)
        val fuzz = LocationFuzz(Random(5))
        repeat(500) {
            fuzz.advance(1.0)
            assertEquals(650.0, fuzz.altitude(650.0), 0.81)
        }
    }

    @Test fun `speed varies only while moving`() {
        val fuzz = LocationFuzz(Random(5))
        repeat(500) {
            fuzz.advance(1.0)
            assertEquals(10.0, fuzz.speed(10.0), 0.401)
            assertEquals(0.0, fuzz.speed(0.0), 0.0)
        }
    }

    @Test fun `no time means no drift`() {
        val fuzz = LocationFuzz(Random(5))
        fuzz.advance(0.0)
        assertEquals(0.0, fuzz.offsetMeters, 0.0)
        fuzz.advance(-3.0)
        assertEquals(home, fuzz.position(home))
    }
}
