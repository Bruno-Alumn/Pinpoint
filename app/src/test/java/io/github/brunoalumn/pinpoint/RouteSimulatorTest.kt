package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.Halt
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteSimulator
import io.github.brunoalumn.pinpoint.core.Timeline
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripLeg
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

    @Test fun `preview inspects any fraction without mutating simulator state`() {
        val sim = RouteSimulator(corner, LoopMode.ONCE)
        val before = sim.step(10.0, 10.0)
        val mid = sim.preview(0.5, 10.0)
        assertEquals(sim.totalMeters * 0.5, mid.travelled, 1e-6)
        assertEquals(0.0, mid.position.lat, 1e-9)
        assertEquals(0.01, mid.position.lng, 1e-9)
        assertEquals(200.0, mid.elevation!!, 1e-6)
        assertFalse(mid.finished)

        val end = sim.preview(1.0, 10.0)
        assertTrue(end.finished)
        assertEquals(0.0, end.remaining, 1e-9)

        // State must remain completely untouched after previews.
        val after = sim.step(0.0, 10.0)
        assertEquals(before.travelled, after.travelled, 1e-9)
        assertFalse(sim.finished)
    }

    @Test fun `seek jumps forward, finishes at 100 percent, and rewinds cleanly`() {
        val sim = RouteSimulator(corner, LoopMode.ONCE)
        val jumped = sim.seek(0.75, 10.0)
        assertEquals(sim.totalMeters * 0.75, jumped.travelled, 1e-6)
        assertEquals(0.005, jumped.position.lat, 1e-9)
        assertEquals(0.0, jumped.bearing, 1e-6)
        assertEquals((sim.totalMeters * 0.25) / 10.0, jumped.remainingSeconds, 1e-6)
        assertFalse(sim.finished)

        val arrived = sim.seek(1.0, 10.0)
        assertTrue(arrived.finished)
        assertTrue(sim.finished)
        assertEquals(0.0, arrived.speedMps, 0.0)

        val rewound = sim.seek(0.25, 10.0)
        assertFalse(rewound.finished)
        assertFalse(sim.finished)
        assertEquals(10.0, rewound.speedMps, 0.0)
        assertEquals(sim.totalMeters * 0.25 + 50.0, sim.step(5.0, 10.0).travelled, 1e-6)
    }

    @Test fun `seek respects loop closing leg and ping pong return direction`() {
        val looping = RouteSimulator(corner, LoopMode.LOOP)
        val closingMid = (looping.totalMeters + Geo.distance(LatLng(0.01, 0.01), LatLng(0.0, 0.0)) / 2) / looping.lapMeters
        val onClosing = looping.seek(closingMid, 10.0)
        assertEquals(225.0, onClosing.bearing, 0.05)
        assertFalse(onClosing.finished)

        val pingPong = RouteSimulator(corner, LoopMode.PING_PONG)
        val returning = pingPong.seek(0.625, 10.0) // halfway down the north leg heading back south
        assertEquals(180.0, returning.bearing, 1e-6)
        assertEquals(0.005, returning.position.lat, 1e-9)
        assertFalse(returning.finished)
    }

    @Test fun `seek and preview work accurately on a realistic timeline`() {
        val trip = Trip(
            legs = listOf(
                TripLeg(TravelMode.WALK, 0, 1),
                TripLeg(TravelMode.BUS, 1, 2, line = "25"),
            ),
            limits = listOf(1.4, 12.0),
            halts = listOf(Halt(1, 20.0)),
        )
        val line = Timeline(corner, trip)
        val sim = RouteSimulator(corner, LoopMode.ONCE, line)

        val previewBus = sim.preview(0.75, null)
        assertEquals("On bus 25", previewBus.activity)
        assertTrue(previewBus.remainingSeconds > 0.0 && previewBus.remainingSeconds < line.seconds)
        assertEquals(0.0, sim.step(0.0, null).travelled, 1e-9)

        val sought = sim.seek(0.75, null)
        assertEquals(previewBus.position.lat, sought.position.lat, 1e-9)
        assertEquals("On bus 25", sought.activity)
        val next = sim.step(2.0, null)
        assertTrue(next.travelled > sought.travelled)
        assertTrue(next.remainingSeconds < sought.remainingSeconds)
    }

    @Test fun `seek clamps out-of-range and ignores non-finite fractions`() {
        val sim = RouteSimulator(corner, LoopMode.ONCE)
        sim.seek(0.5, 10.0)
        val nanFix = sim.seek(Double.NaN, 10.0)
        assertEquals(sim.totalMeters * 0.5, nanFix.travelled, 1e-6)
        assertEquals(0.0, sim.seek(-2.0, 10.0).travelled, 1e-9)
        assertTrue(sim.seek(2.0, 10.0).finished)
    }

    @Test fun `mid-route loop, realistic-steady, speed-change and pause-resume preserve position and parity`() {
        val trip = Trip(
            legs = listOf(TripLeg(TravelMode.DRIVE, 0, 2)),
            limits = listOf(15.0, 15.0),
        )
        val line = Timeline(corner, trip)
        val sim = RouteSimulator(corner, LoopMode.ONCE, line)

        // Advance along realistic timeline, then switch ONCE -> PING_PONG without position jump.
        val beforeLoop = sim.step(line.seconds * 0.4, null)
        sim.loop = LoopMode.PING_PONG
        val afterLoop = sim.step(0.0, null)
        assertEquals(0.0, Geo.distance(beforeLoop.position, afterLoop.position), 0.1)

        // Advance onto the return leg of PING_PONG.
        val returning = sim.step(line.seconds * 0.85, null)
        assertEquals(180.0, returning.bearing, 1.0)
        assertTrue(returning.remainingSeconds > 0.0 && returning.remainingSeconds < line.seconds)
        assertTrue(returning.elevation != null && returning.elevation.isFinite())

        // Toggle realistic -> steady speed -> different steady speed -> pause -> resume -> back to realistic.
        val steady = sim.step(0.0, 12.0)
        assertEquals(0.0, Geo.distance(returning.position, steady.position), 0.1)
        assertEquals(180.0, steady.bearing, 1.0)
        val faster = sim.step(0.0, 24.0)
        assertEquals(steady.remainingSeconds / 2.0, faster.remainingSeconds, 1e-6)

        sim.pause()
        val paused = sim.step(30.0, 24.0)
        assertEquals(0.0, paused.speedMps, 0.0)
        assertEquals(faster.position, paused.position)
        sim.resume()
        val backRealistic = sim.step(0.0, null)
        assertEquals(0.0, Geo.distance(paused.position, backRealistic.position), 0.5)

        // Switch PING_PONG return leg -> LOOP preserves exact position on the path.
        sim.loop = LoopMode.LOOP
        val looped = sim.step(0.0, null)
        assertEquals(0.0, Geo.distance(backRealistic.position, looped.position), 0.5)
    }

    @Test fun `loop closing-leg mode switch and loop or ping-pong progress goOn round-trips`() {
        // 1. Open LOOP on closing leg switched to ONCE clamps phase cleanly to totalMeters.
        val openLoop = RouteSimulator(corner, LoopMode.LOOP)
        val closing = Geo.distance(LatLng(0.01, 0.01), LatLng(0.0, 0.0))
        openLoop.step(1.0, openLoop.totalMeters + closing / 2)
        openLoop.loop = LoopMode.ONCE
        val clamped = openLoop.step(0.0, 10.0)
        assertEquals(0.0, clamped.remaining, 1e-6)
        assertEquals(0.01, clamped.position.lat, 1e-6)
        assertEquals(0.01, clamped.position.lng, 1e-6)

        // 2. progress() -> goOn() round-trip on PING_PONG return leg (realistic timeline) and LOOP closing leg.
        val trip = Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 2)), listOf(15.0, 15.0))
        val tl = Timeline(corner, trip)
        val pp = RouteSimulator(corner, LoopMode.PING_PONG, tl)
        val ppFix = pp.step(tl.seconds * 1.25, null)
        val ppProg = requireNotNull(pp.progress())
        val ppRestored = RouteSimulator(corner, LoopMode.PING_PONG, tl).apply { goOn(ppProg, null) }
        val ppAfter = ppRestored.step(0.0, null)
        assertEquals(180.0, ppAfter.bearing, 1.0)
        assertEquals(ppFix.remainingSeconds, ppAfter.remainingSeconds, 0.5)
        assertEquals(ppFix.activity, ppAfter.activity)

        val lp = RouteSimulator(corner, LoopMode.LOOP)
        lp.step(1.0, lp.totalMeters + closing / 2)
        val lpProg = requireNotNull(lp.progress())
        val lpRestored = RouteSimulator(corner, LoopMode.LOOP).apply { goOn(lpProg, 10.0) }
        val lpAfter = lpRestored.step(0.0, 10.0)
        assertEquals(225.0, lpAfter.bearing, 0.1)
        assertEquals(null, lpAfter.activity)

        // Degenerate 1-point progress is null; goOn(1.0, 1.0) clamps to ALMOST_THERE until next step.
        assertEquals(null, RouteSimulator(listOf(corner[0])).progress())
        val almost = RouteSimulator(corner, LoopMode.ONCE, tl).apply {
            goOn(io.github.brunoalumn.pinpoint.core.RouteProgress(1.0, 1.0), null)
        }
        assertFalse(almost.finished)

        // Invalid inputs: NaN preview leaves state intact; NaN path point throws IAE; null speed without timeline throws ISE.
        val steady = RouteSimulator(corner, LoopMode.ONCE)
        val before = steady.step(5.0, 10.0)
        assertEquals(before.position, steady.preview(Double.NaN, 10.0).position)
        assertEquals(before.travelled, steady.step(0.0, 10.0).travelled, 1e-6)
        assertThrows(IllegalArgumentException::class.java) { RouteSimulator(listOf(RoutePoint(Double.NaN, 0.0))) }
        assertThrows(IllegalStateException::class.java) { RouteSimulator(corner, LoopMode.ONCE).step(1.0, null) }
    }
}
