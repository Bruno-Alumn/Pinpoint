package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteSimulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteSimulatorTest {
    private val degree = Geo.distance(LatLng(0.0, 0.0), LatLng(0.0, 1.0))

    /** East along the equator, then north: two legs of 0.01 degrees, about 1112 m each. */
    private val corner = listOf(RoutePoint(0.0, 0.0, 100.0), RoutePoint(0.0, 0.01, 200.0), RoutePoint(0.01, 0.01, 100.0))
    private val leg = degree / 100

    @Test fun `haversine distance`() {
        assertEquals(111_195.0, degree, 1.0)
        assertEquals(0.0, Geo.distance(LatLng(40.0, -3.0), LatLng(40.0, -3.0)), 0.0)
        assertEquals(505_000.0, Geo.distance(LatLng(40.4168, -3.7038), LatLng(41.3874, 2.1686)), 1_500.0)
        assertEquals(Math.PI * Geo.EARTH_RADIUS_M, Geo.distance(LatLng(0.0, 0.0), LatLng(0.0, 180.0)), 1.0)
        assertEquals("across the antimeridian", degree * 0.2, Geo.distance(LatLng(0.0, 179.9), LatLng(0.0, -179.9)), 0.5)
    }

    @Test fun `initial bearing`() {
        val o = LatLng(0.0, 0.0)
        assertEquals(0.0, Geo.bearing(o, LatLng(1.0, 0.0)), 1e-9)
        assertEquals(90.0, Geo.bearing(o, LatLng(0.0, 1.0)), 1e-9)
        assertEquals(180.0, Geo.bearing(o, LatLng(-1.0, 0.0)), 1e-9)
        assertEquals(270.0, Geo.bearing(o, LatLng(0.0, -1.0)), 1e-9)
        assertEquals(90.0, Geo.bearing(LatLng(0.0, 179.9), LatLng(0.0, -179.9)), 1e-6)
    }

    @Test fun `destination undoes distance and bearing`() {
        val from = LatLng(40.4168, -3.7038)
        for (b in 0 until 360 step 30) {
            val to = Geo.destination(from, b.toDouble(), 5_000.0)
            assertEquals(5_000.0, Geo.distance(from, to), 0.01)
            assertEquals(b.toDouble(), Geo.bearing(from, to), 0.01)
        }
    }

    @Test fun `interpolation takes the short way round`() {
        val mid = Geo.interpolate(LatLng(0.0, 179.0), LatLng(2.0, -179.0), 0.5)
        assertEquals(1.0, mid.lat, 1e-9)
        assertEquals(180.0, Math.abs(mid.lng), 1e-9)
    }

    @Test fun `long legs are split on the great circle`() {
        val a = LatLng(40.4168, -3.7038)
        val b = LatLng(40.7128, -74.006)
        val points = listOf(a) + Geo.between(a, b) + b
        assertTrue(points.zipWithNext().all { (p, q) -> Geo.distance(p, q) <= 25_001 })
        assertEquals(Geo.distance(a, b), points.zipWithNext().sumOf { (p, q) -> Geo.distance(p, q) }, 1.0)
        assertTrue("great circles arc north here", points.maxOf { it.lat } > 45)
        assertTrue(Geo.between(a, a).isEmpty())
    }

    @Test fun `steps cover speed times time`() {
        val sim = RouteSimulator(corner)
        val fix = sim.step(10.0, 20.0)
        assertEquals(200.0, fix.travelled, 1e-6)
        assertEquals(200.0 / degree, fix.position.lng, 1e-9)
        assertEquals(90.0, fix.bearing, 1e-6)
        assertEquals(20.0, fix.speedMps, 0.0)
        assertEquals(sim.totalMeters - 200, fix.remaining, 1e-6)
    }

    @Test fun `corners turn the bearing and blend elevation`() {
        val sim = RouteSimulator(corner)
        val before = sim.step(1.0, leg / 2)
        assertEquals(150.0, before.elevation!!, 1e-6)
        val after = sim.step(1.0, leg)
        assertEquals(0.0, after.bearing, 1e-6)
        assertEquals(0.005, after.position.lat, 1e-9)
        assertEquals(150.0, after.elevation!!, 1e-6)
    }

    @Test fun `many small steps equal one large step`() {
        val fine = RouteSimulator(corner)
        repeat(1000) { fine.step(0.1, 15.0) }
        val coarse = RouteSimulator(corner).step(100.0, 15.0)
        assertEquals(coarse.travelled, fine.step(0.0, 15.0).travelled, 1e-6)
    }

    @Test fun `once stops at the end`() {
        val sim = RouteSimulator(corner, LoopMode.ONCE)
        val fix = sim.step(1e6, 10.0)
        assertTrue(fix.finished)
        assertEquals(0.0, fix.speedMps, 0.0)
        assertEquals(0.0, fix.remaining, 1e-9)
        assertEquals(0.01, fix.position.lat, 1e-12)
        assertEquals(fix, sim.step(10.0, 10.0))
        sim.restart()
        assertEquals(0.0, sim.step(0.0, 10.0).travelled, 0.0)
    }

    @Test fun `loop drives back to the start`() {
        val sim = RouteSimulator(corner, LoopMode.LOOP)
        val closing = Geo.distance(LatLng(0.01, 0.01), LatLng(0.0, 0.0))
        assertEquals(sim.totalMeters + closing, sim.lapMeters, 1e-6)
        val back = sim.step(1.0, sim.totalMeters + closing / 2)
        assertEquals(0.005, back.position.lat, 1e-6)
        assertEquals(0.005, back.position.lng, 1e-6)
        assertEquals(225.0, back.bearing, 0.01)
        assertEquals(1, back.lap)
        val next = sim.step(1.0, closing / 2 + 100)
        assertEquals(2, next.lap)
        assertEquals(100.0, next.travelled, 1e-6)
        assertFalse(next.finished)
    }

    @Test fun `loop on a closed path adds nothing`() {
        val sim = RouteSimulator(corner + corner.first(), LoopMode.LOOP)
        assertEquals(sim.totalMeters, sim.lapMeters, 1e-9)
        assertEquals(4, sim.step(1.0, sim.lapMeters * 3.5).lap)
    }

    @Test fun `ping pong turns around`() {
        val sim = RouteSimulator(corner, LoopMode.PING_PONG)
        val back = sim.step(1.0, sim.totalMeters + leg / 2)
        assertEquals(0.005, back.position.lat, 1e-9)
        assertEquals("heading back south", 180.0, back.bearing, 1e-6)
        val west = sim.step(1.0, leg)
        assertEquals(270.0, west.bearing, 1e-6)
        val again = sim.step(1.0, leg)
        assertEquals(90.0, again.bearing, 1e-6)
        assertEquals(2, again.lap)
    }

    @Test fun `pause freezes and resume continues`() {
        val sim = RouteSimulator(corner)
        val at = sim.step(10.0, 10.0)
        sim.pause()
        val held = sim.step(60.0, 10.0)
        assertEquals(at.position, held.position)
        assertEquals(0.0, held.speedMps, 0.0)
        sim.resume()
        assertEquals(200.0, sim.step(10.0, 10.0).travelled, 1e-6)
    }

    @Test fun `changing loop mode mid-route keeps the position`() {
        val sim = RouteSimulator(corner, LoopMode.PING_PONG)
        val before = sim.step(1.0, sim.totalMeters + leg / 2).position
        sim.loop = LoopMode.ONCE
        val after = sim.step(0.0, 10.0).position
        assertEquals(before.lat, after.lat, 1e-9)
        assertEquals(before.lng, after.lng, 1e-9)
    }

    @Test fun `loop after arriving sets off again`() {
        val sim = RouteSimulator(corner, LoopMode.ONCE)
        sim.step(1e6, 10.0)
        sim.loop = LoopMode.LOOP
        assertTrue(sim.step(1.0, 10.0).speedMps > 0)
    }

    @Test fun `degenerate paths hold still`() {
        assertThrows(IllegalArgumentException::class.java) { RouteSimulator(emptyList()) }
        val p = RoutePoint(1.0, 2.0)
        for (mode in LoopMode.entries) for (path in listOf(listOf(p), listOf(p, p, p))) {
            val fix = RouteSimulator(path, mode).step(10.0, 10.0)
            assertEquals(LatLng(1.0, 2.0), fix.position)
            assertEquals(0.0, fix.speedMps, 0.0)
        }
    }

    @Test fun `repeated points do not produce nonsense`() {
        val sim = RouteSimulator(listOf(corner[0], corner[0], corner[1], corner[1], corner[2]))
        repeat(400) {
            val fix = sim.step(1.0, 10.0)
            assertTrue(fix.position.lat.isFinite() && fix.position.lng.isFinite() && fix.bearing.isFinite())
        }
        assertTrue(sim.finished)
    }
}
