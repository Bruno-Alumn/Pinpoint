package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Call
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.Halt
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteSimulator
import io.github.brunoalumn.pinpoint.core.Timeline
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripBuilder
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.MockSession
import io.github.brunoalumn.pinpoint.net.Directions
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.HttpStatusException
import io.github.brunoalumn.pinpoint.net.Suggestion
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.math.abs

class TripTest {
    private val o = LatLng(43.3, -1.98)

    /** Points along a line that turns by the given angle after each length. */
    private fun line(vararg moves: Pair<Double, Double>): List<RoutePoint> {
        var at = o
        var heading = 90.0
        return buildList {
            add(RoutePoint(at.lat, at.lng))
            for ((meters, turn) in moves) {
                at = Geo.destination(at, heading, meters)
                heading += turn
                add(RoutePoint(at.lat, at.lng))
            }
        }
    }

    private fun trip(mode: TravelMode, path: List<RoutePoint>, limit: Double, halts: List<Halt> = emptyList()) =
        Trip(listOf(TripLeg(mode, 0, path.lastIndex)), List(path.size - 1) { limit }, halts)

    /** Runs a timeline second by second and checks nothing physically impossible happens. */
    private fun assertDrivable(t: Timeline, maxAccel: Double) {
        val step = 0.25
        var s = 0.0
        while (s < t.seconds) {
            val moved = t.metersAt(s + step) - t.metersAt(s)
            assertTrue("backwards at $s", moved >= -1e-6)
            val v0 = t.speedAt(s)
            val v1 = t.speedAt(s + step)
            assertTrue("jerk at $s: $v0 to $v1", abs(v1 - v0) <= maxAccel * step + 1e-3)
            assertEquals("speed and movement disagree at $s", (v0 + v1) / 2 * step, moved, maxAccel * step * step + 1e-3)
            s += step
        }
        assertEquals(t.meters, t.metersAt(t.seconds), 1e-6)
        assertEquals(0.0, t.speedAt(t.seconds), 1e-6)
    }

    @Test fun `speeds up, cruises and brakes`() {
        val path = line(1000.0 to 0.0)
        val t = Timeline(path, trip(TravelMode.DRIVE, path, 14.0))
        assertEquals(0.0, t.speedAt(0.0), 0.0)
        assertEquals(1.7, t.speedAt(1.0), 1e-6)
        assertEquals(14.0, t.speedAt(30.0), 1e-6)
        // 1000 m at 14 m/s, plus half the time spent at each end.
        assertEquals(1000 / 14.0 + 7 / 1.7 + 7 / 2.2, t.seconds, 0.1)
        assertDrivable(t, 2.2)
    }

    @Test fun `too short to reach the limit`() {
        val path = line(20.0 to 0.0)
        val t = Timeline(path, trip(TravelMode.DRIVE, path, 30.0))
        assertTrue((0..100).maxOf { t.speedAt(t.seconds * it / 100) } < 9)
        assertDrivable(t, 2.2)
    }

    @Test fun `corners slow a car but not a pedestrian`() {
        val path = line(300.0 to 90.0, 300.0 to 0.0)
        val car = Timeline(path, trip(TravelMode.DRIVE, path, 14.0))
        val corner = car.secondsAt(Geo.distance(path[0].latLng, path[1].latLng))
        assertTrue("${car.speedAt(corner)}", car.speedAt(corner) in 2.0..6.0)
        assertDrivable(car, 2.2)
        val walk = Timeline(path, trip(TravelMode.WALK, path, 1.35))
        assertEquals(1.35, walk.speedAt(walk.secondsAt(300.0)), 0.01)
    }

    @Test fun `halts stand still for as long as asked`() {
        val path = line(200.0 to 0.0, 200.0 to 0.0)
        val without = Timeline(path, trip(TravelMode.DRIVE, path, 14.0, listOf(Halt(1, 0.0))))
        val with = Timeline(path, trip(TravelMode.DRIVE, path, 14.0, listOf(Halt(1, 30.0))))
        assertEquals(30.0, with.seconds - without.seconds, 1e-6)
        val stop = without.seconds / 2
        assertEquals(200.0, with.metersAt(stop + 15), 1.0)
        assertEquals("Waiting at a junction", with.activityAt(stop + 15))
        assertDrivable(with, 2.2)
    }

    @Test fun `distance and time are inverses`() {
        val path = line(120.0 to 40.0, 80.0 to -70.0, 300.0 to 10.0, 15.0 to 0.0)
        val t = Timeline(path, trip(TravelMode.CYCLE, path, 5.0))
        var m = 1.0
        while (m < t.meters) {
            assertEquals(m, t.metersAt(t.secondsAt(m)), 0.01)
            m += 7
        }
    }

    @Test fun `a trip only fits the path it was made for`() {
        val path = line(100.0 to 0.0, 100.0 to 0.0)
        val trip = trip(TravelMode.WALK, path, 1.3)
        assertTrue(trip.fits(path))
        assertFalse(trip.fits(path + path.first()))
        assertThrows(IllegalArgumentException::class.java) { Timeline(path.drop(1), trip) }
    }

    @Test fun `a bus keeps to its timetable`() {
        val road = line(*Array(20) { 100.0 to 0.0 })
        val planned = TripBuilder().apply {
            walk(line(100.0 to 0.0).reversed(), 0.0, 120.0)
            ride(TripLeg(TravelMode.BUS, 0, 0, line = "25"), road, 180.0, 540.0, listOf(Call(road[8].latLng, 300.0, 300.0)))
        }.build()!!
        val t = planned.timeline
        assertEquals(540.0, t.seconds, 20.0)
        assertDrivable(t, 1.2)
        assertEquals("Walking", t.activityAt(30.0))
        assertEquals("Waiting for bus 25", t.activityAt(170.0))
        assertEquals("On bus 25", t.activityAt(200.0))
        // Doors open at the stop until the scheduled departure.
        val stop = 100 + 800.0
        assertEquals(stop, t.metersAt(295.0), 5.0)
        assertTrue(t.metersAt(320.0) > stop)
    }

    @Test fun `an impossible timetable is run late, not teleported`() {
        val road = line(*Array(30) { 100.0 to 0.0 })
        val stops = listOf(10, 20).map { Call(road[it].latLng, 60.0, 60.0) }
        val planned = TripBuilder().apply { ride(TripLeg(TravelMode.BUS, 0, 0), road, 0.0, 240.0, stops) }.build()!!
        assertTrue(planned.timeline.seconds > 240)
        assertDrivable(planned.timeline, 1.2)
    }

    @Test fun `stops land on the line in order`() {
        val road = line(1000.0 to 90.0, 1000.0 to 0.0)
        val beside = Geo.destination(Geo.destination(o, 90.0, 400.0), 0.0, 8.0)
        val (path, marks) = TripBuilder.withStops(road, listOf(beside, road[1].latLng))
        assertEquals(listOf(1, 2), marks)
        assertEquals(400.0, Geo.distance(o, path[1].latLng), 1.0)
        assertEquals(road[1], path[2])
    }

    @Test fun `the simulator follows a timeline, both ways`() {
        val path = line(200.0 to 0.0, 200.0 to 0.0)
        val t = Timeline(path, trip(TravelMode.DRIVE, path, 14.0, listOf(Halt(1, 20.0))))
        val sim = RouteSimulator(path, LoopMode.PING_PONG, t)
        var fix = sim.step(0.0, null)
        assertEquals(t.seconds * 2, fix.remainingSeconds, 1e-6)
        var there = 0
        repeat((t.seconds * 2).toInt() - 1) {
            fix = sim.step(1.0, null)
            if (Geo.distance(fix.position, path.last().latLng) < 3) there++
        }
        assertTrue(there > 0)
        assertEquals(1, fix.lap)
        assertTrue(Geo.distance(fix.position, o) < 5)
        assertEquals(2, sim.step(3.0, null).lap)
    }

    @Test fun `switching between realistic and steady keeps the place`() {
        val path = line(500.0 to 0.0, 500.0 to 0.0)
        val sim = RouteSimulator(path, LoopMode.ONCE, Timeline(path, trip(TravelMode.DRIVE, path, 14.0)))
        val a = sim.step(30.0, null).travelled
        val b = sim.step(10.0, 5.0).travelled
        assertEquals(a + 50, b, 0.01)
        assertEquals(b, sim.step(0.0, null).travelled, 0.01)
        assertTrue(sim.step(1e6, null).finished)
    }

    // Answers recorded from the real services on 2026-12-23.

    private fun suggest(file: String, mode: DirectionsMode): List<Suggestion> = runBlocking {
        val body = javaClass.getResource("/$file.json")!!.readText()
        Directions { body }.suggest(o, LatLng(43.25, -2.03), mode)
    }

    @Test fun `a drive follows road speeds and waits at some junctions`() {
        val s = suggest("drive", DirectionsMode.DRIVE).first()
        assertEquals(11_732.0, s.meters, 60.0)
        // The router says 1205 s without lights. Anything near that is believable.
        assertTrue("${s.seconds}", s.seconds in 1000.0..1900.0)
        assertTrue(s.planned.trip.halts.size in 1..30)
        assertTrue((0..s.seconds.toInt()).maxOf { s.planned.timeline.speedAt(it.toDouble()) } in 15.0..34.0)
        assertDrivable(s.planned.timeline, 2.2)
    }

    @Test fun `bus journeys match their timetable`() {
        val all = suggest("transit-bus", DirectionsMode.TRANSIT)
        assertEquals(3, all.size)
        val first = all.first()
        assertEquals("12:49", first.departs)
        assertEquals("13:05", first.arrives)
        assertEquals(listOf(TravelMode.WALK, TravelMode.BUS, TravelMode.WALK), first.planned.trip.legs.map { it.mode })
        assertEquals("25", first.planned.trip.legs[1].line)
        assertEquals("12:53", first.planned.trip.legs[1].departs)
        for (s in all) {
            assertDrivable(s.planned.timeline, 1.2)
            val scheduled = minutes(s.arrives!!) - minutes(s.departs!!)
            assertEquals(scheduled.toDouble(), s.seconds / 60, 2.0)
        }
    }

    @Test fun `city trains and trams match their timetable`() {
        val all = suggest("transit-berlin", DirectionsMode.TRANSIT)
        assertEquals(2, all.size)
        for (s in all) {
            assertDrivable(s.planned.timeline, 1.2)
            assertEquals((minutes(s.arrives!!) - minutes(s.departs!!)).toDouble(), s.seconds / 60, 2.0)
        }
    }

    private fun minutes(clock: String) = clock.split(":").let { it[0].toInt() * 60 + it[1].toInt() }

    @Test fun `no route is an answer, no connection is an error`() = runBlocking {
        assertEquals(0, Directions { throw HttpStatusException(400) }.suggest(o, o, DirectionsMode.WALK).size)
        assertEquals(0, Directions { "{\"itineraries\":[]}" }.suggest(o, o, DirectionsMode.TRANSIT).size)
        assertThrows(IOException::class.java) { runBlocking { Directions { throw IOException() }.suggest(o, o, DirectionsMode.WALK) } }
        assertThrows(IOException::class.java) { runBlocking { Directions { "<html>" }.suggest(o, o, DirectionsMode.TRANSIT) } }
        Unit
    }

    @Test fun `polylines of any precision`() {
        val p = Directions.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)
        assertEquals(listOf(RoutePoint(38.5, -120.2), RoutePoint(40.7, -120.95), RoutePoint(43.252, -126.453)), p)
    }

    @Test fun `a session rides the bus and says so`() {
        val s = suggest("transit-bus", DirectionsMode.TRANSIT).first()
        val route = SavedRoute("", "Trip", track = s.planned.path, path = s.planned.path, trip = s.planned.trip)
        val session = MockSession().apply { startRoute(route) }
        assertEquals(s.seconds, session.state.value.route!!.etaSeconds, 1.0)
        val seen = LinkedHashSet<String>()
        repeat(s.seconds.toInt() + 5) {
            session.tick(1.0)
            seen += session.state.value.modeLabel
        }
        assertTrue(seen.toString(), seen.containsAll(listOf("Walking", "On bus 25", "On bus 25, stopped", "Arrived")))
        assertNull(session.state.value.route!!.route.takeIf { it.realisticTrip == null })

        session.startRoute(route)
        session.setRealistic(false)
        session.setRouteSpeed(36.0)
        session.tick(1.0)
        assertEquals(10.0, session.state.value.speedMps, 1e-6)
        assertEquals("Driving", session.state.value.modeLabel)
    }

    @Test fun `trips survive saving, and older routes still load`() {
        val s = suggest("transit-bus", DirectionsMode.TRANSIT).first()
        val route = SavedRoute("a", "Trip", track = s.planned.path, path = s.planned.path, trip = s.planned.trip)
        val back = Json.decodeFromString<SavedRoute>(Json.encodeToString(SavedRoute.serializer(), route))
        assertEquals(route, back)
        assertNotNull(back.realisticTrip)
        val old = Json.decodeFromString<SavedRoute>("""{"id":"b","name":"Old","path":[{"lat":1.0,"lng":2.0},{"lat":1.1,"lng":2.0}]}""")
        assertNull(old.trip)
    }

    @Test
    fun noTripBetweenAPlaceAndItself() {
        val spot = RoutePoint(40.4168, -3.7038)
        assertNull(TripBuilder().apply { road(TravelMode.WALK, listOf(spot, spot), listOf(1.4), emptySet()) }.build())
    }

    @Test fun `fits rejects infinite limits and gapped legs, activityAt covers walk halts, and withStops binds first pass`() {
        val path = line(200.0 to 90.0, 200.0 to 90.0, 200.0 to 90.0)
        // Infinite and non-positive limits are rejected.
        assertFalse(Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 3)), listOf(10.0, Double.NEGATIVE_INFINITY, 10.0)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 3)), listOf(10.0, Double.POSITIVE_INFINITY, 10.0)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 3)), listOf(10.0, 0.0, 10.0)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.DRIVE, 0, 3)), listOf(10.0, -2.0, 10.0)).fits(path))
        // Non-contiguous, overlapping, zero-length, wrong-start legs, and invalid halts are rejected.
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 1), TripLeg(TravelMode.WALK, 2, 3)), listOf(1.4, 1.4, 1.4)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 2), TripLeg(TravelMode.WALK, 1, 3)), listOf(1.4, 1.4, 1.4)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 0), TripLeg(TravelMode.WALK, 0, 3)), listOf(1.4, 1.4, 1.4)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 1, 3)), listOf(1.4, 1.4, 1.4)).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 3)), listOf(1.4, 1.4, 1.4), listOf(Halt(-1, 5.0))).fits(path))
        assertFalse(Trip(listOf(TripLeg(TravelMode.WALK, 0, 3)), listOf(1.4, 1.4, 1.4), listOf(Halt(1, Double.POSITIVE_INFINITY))).fits(path))

        // Timeline.activityAt covers WALK halt, summed halts at the same vertex, and unnamed vehicle modes.
        val multiTrip = Trip(
            legs = listOf(
                TripLeg(TravelMode.WALK, 0, 1),
                TripLeg(TravelMode.CYCLE, 1, 2),
                TripLeg(TravelMode.FERRY, 2, 3, line = ""),
            ),
            limits = listOf(1.4, 5.0, 8.0),
            halts = listOf(Halt(0, 5.0), Halt(0, 5.0), Halt(1, 15.0)),
        )
        assertTrue(multiTrip.fits(path))
        val tl = Timeline(path, multiTrip)
        assertEquals("Waiting to cross", tl.activityAt(4.0))
        assertEquals("Waiting to cross", tl.activityAt(8.0)) // summed 5s + 5s halt at vertex 0
        assertEquals("Cycling", tl.activityAt(tl.seconds * 0.6))
        assertEquals("On ferry", tl.activityAt(tl.seconds - 5.0))
        assertEquals("cable car", TripLeg(TravelMode.CABLE, 0, 1, line = null).vehicle)
        val cableTl = Timeline(line(200.0 to 90.0), Trip(listOf(TripLeg(TravelMode.CABLE, 0, 1, line = null)), listOf(5.0)))
        assertEquals("On cable car", cableTl.activityAt(cableTl.seconds * 0.5))

        // TripBuilder.withStops on an out-and-back path binds a midpoint stop to the first outbound pass.
        val outAndBack = line(200.0 to 90.0, 200.0 to 90.0, 200.0 to 270.0, 200.0 to 270.0)
        val midBeside = Geo.destination(outAndBack[1].latLng, 0.0, 5.0)
        val (_, marks) = TripBuilder.withStops(outAndBack, listOf(midBeside))
        assertTrue("stop must bind to outbound pass (mark=${marks.single()})", marks.single() <= 2)
    }
}
