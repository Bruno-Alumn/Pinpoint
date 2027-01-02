package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.BuildingLookupState
import io.github.brunoalumn.pinpoint.mock.MockSession
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MockSessionTest {
    private val session = MockSession()
    private val state get() = session.state.value
    private val home = LatLng(40.0, -3.0)
    private val route = SavedRoute(
        "r", "Trip", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)), speedKmh = 36.0,
    )

    @Test fun `nothing is injected until started`() {
        assertNull(session.tick(1.0))
        session.stick(1.0, 0.0, held = true)
        session.setCruise(true)
        session.pause()
        session.resume()
        assertEquals(RunState.IDLE, state.run)
    }

    @Test fun `a pin holds still and pausing releases the real location`() {
        session.teleport("Home", home)
        assertEquals(home, session.tick(1.0)!!.position)
        assertEquals("Pinned", state.modeLabel)
        session.pause()
        assertNull(session.tick(1.0))
        assertFalse(state.injecting)
        session.resume()
        assertEquals(home, session.tick(1.0)!!.position)
        session.stop()
        assertNull(session.tick(1.0))
        assertNull(state.position)
    }

    @Test fun `a paused route holds its place`() {
        session.startRoute(route)
        session.tick(10.0)
        assertEquals(100.0, state.route!!.travelled, 1e-6)
        assertEquals("Driving", state.modeLabel)
        session.pause()
        val held = session.tick(10.0)!!
        assertEquals(0.0, held.speedMps, 0.0)
        assertEquals(100.0, state.route!!.travelled, 1e-6)
        assertTrue(state.injecting)
        session.resume()
        session.tick(1.0)
        assertEquals(110.0, state.route!!.travelled, 1e-6)
    }

    @Test fun `dragging a paused route to its end keeps the mock position`() {
        session.startRoute(route.copy(linger = true), LingerConfig(LingerMode.AREA, 100.0))
        session.pause()
        session.seekRoute(1.0)
        session.tick(1.0)
        assertTrue(state.injecting)
        assertEquals(MoveMode.ROUTE, state.mode)
        assertNull(state.lingerAt)
        session.resume()
        session.tick(1.0)
        assertEquals("wanders once resumed", MoveMode.LINGER, state.mode)
        assertTrue(state.injecting)
    }

    @Test fun `changing linger settings keeps a paused route mocked`() {
        val configs = listOf(LingerConfig(LingerMode.AREA, 100.0), LingerConfig(LingerMode.BUILDING))
        for (first in configs) for (second in configs) {
            session.startRoute(route.copy(linger = true), first)
            session.pause()
            session.seekRoute(1.0)
            session.tick(1.0)
            session.updateLinger(second)
            session.tick(1.0)
            assertTrue("$first to $second", state.injecting)
            assertEquals(MoveMode.ROUTE, state.mode)
            assertNull("nothing to look up while paused", state.lingerAt)
            session.resume()
            session.tick(1.0)
            assertTrue(state.injecting)
            if (second.mode == LingerMode.AREA) assertEquals(MoveMode.LINGER, state.mode) else assertNotNull(state.lingerAt)
        }
    }

    @Test fun `pausing while the building is looked up can be resumed`() {
        session.startRoute(route.copy(linger = true), LingerConfig(LingerMode.BUILDING))
        session.seekRoute(1.0)
        session.tick(1.0)
        assertEquals(BuildingLookupState.SEARCHING, state.buildingLookup)
        session.pause()
        // Settings may change before the clock ticks again.
        session.updateLinger(LingerConfig(LingerMode.BUILDING, pace = LingerPace.ACTIVE))
        assertTrue(state.injecting)
        assertEquals(MoveMode.ROUTE, state.mode)
        session.tick(1.0)
        assertEquals(BuildingLookupState.IDLE, state.buildingLookup)
        session.resume()
        session.tick(1.0)
        assertEquals(BuildingLookupState.SEARCHING, state.buildingLookup)
    }

    @Test fun `a finished route stays at its end after a pause`() {
        session.startRoute(route)
        session.seekRoute(1.0)
        val end = state.position
        session.pause()
        session.tick(1.0)
        session.resume()
        session.tick(1.0)
        assertEquals(RunState.RUNNING, state.run)
        assertEquals(end, state.position)
        assertTrue(state.route!!.finished)
        session.resumeRoute()
        assertEquals("playing again starts over", 0.0, state.route!!.travelled, 1e-6)
    }

    @Test fun `speed and loop change while playing`() {
        session.startRoute(route)
        session.setRouteSpeed(72.0)
        session.tick(10.0)
        assertEquals(200.0, state.route!!.travelled, 1e-6)
        session.setLoop(LoopMode.PING_PONG)
        session.tick(1_000.0)
        assertFalse(state.route!!.finished)
        assertTrue(state.route!!.lap > 1)
    }

    @Test fun `arriving and playing again`() {
        session.startRoute(route)
        session.tick(1e6)
        assertTrue(state.route!!.finished)
        assertEquals("Arrived", state.modeLabel)
        assertEquals(0.01, session.tick(1.0)!!.position.lng, 1e-9)
        session.resumeRoute()
        session.tick(1.0)
        assertEquals(10.0, state.route!!.travelled, 1e-6)
    }

    @Test fun `the joystick takes over from a route and hands it back`() {
        session.startRoute(route)
        session.tick(10.0)
        session.showJoystick(true)
        assertEquals("showing it changes nothing yet", MoveMode.ROUTE, state.mode)
        session.setJoystickSpeed(36.0)
        session.stick(0.0, 1.0, held = true)
        assertEquals(MoveMode.JOYSTICK, state.mode)
        val before = state.position!!
        val fix = session.tick(5.0)!!
        assertEquals(50.0, Geo.distance(before, fix.position), 0.01)
        assertEquals(0.0, fix.bearing, 1e-9)
        assertFalse(state.route!!.playing)
        session.resumeRoute()
        session.tick(0.0)
        assertEquals("back where the route was left", 100.0, state.route!!.travelled, 1e-6)
    }

    @Test fun `cruise keeps going until closed`() {
        session.showJoystick(true)
        session.teleport("Home", home)
        assertEquals(MoveMode.JOYSTICK, state.mode)
        session.setJoystickSpeed(18.0)
        session.stick(1.0, 0.0, held = true)
        session.setCruise(true)
        session.stick(0.0, 0.0, held = false)
        session.tick(10.0)
        assertEquals(50.0, Geo.distance(home, state.position!!), 0.01)
        session.showJoystick(false)
        assertFalse(state.joystick.cruise)
        assertEquals(0.0, session.tick(1.0)!!.speedMps, 0.0)
        assertEquals(MoveMode.PINNED, state.mode)
    }

    @Test fun `teleporting drops the route`() {
        session.startRoute(route)
        session.teleport("Home", home)
        assertNull(state.route)
        session.resumeRoute()
        assertEquals(MoveMode.PINNED, state.mode)
        session.rename(home, "Casa")
        session.rename(LatLng(1.0, 1.0), "Elsewhere")
        assertEquals("Casa", state.name)
        assertNotNull(session.wake.tryReceive().getOrNull())
    }

    @Test fun `preview and seek jump along active, paused, finished, and joystick-interrupted routes`() {
        assertNull(session.previewRoute(0.5))
        session.startRoute(route)
        val total = state.route!!.remaining

        val preview = session.previewRoute(0.5)!!
        assertEquals(total * 0.5, preview.travelled, 1e-6)
        assertEquals("preview must not mutate session", 0.0, state.route!!.travelled, 1e-6)

        // Drain initial wake, then seek while playing.
        session.wake.tryReceive()
        session.seekRoute(0.5)
        assertEquals(total * 0.5, state.route!!.travelled, 1e-6)
        assertEquals(0.005, state.position!!.lng, 1e-9)
        assertTrue(state.route!!.playing)
        assertNotNull(session.wake.tryReceive().getOrNull())

        // Seeking while paused moves the held position without resuming.
        session.pause()
        session.seekRoute(0.25)
        assertEquals(RunState.PAUSED, state.run)
        assertFalse(state.route!!.playing)
        assertEquals(total * 0.25, state.route!!.travelled, 1e-6)

        // Seeking to 100% finishes (and sets lingerAt when linger is enabled).
        session.resume()
        session.setLingerOnArrival(true)
        session.seekRoute(1.0)
        assertTrue(state.route!!.finished)
        assertFalse(state.route!!.playing)
        assertEquals(state.position, state.lingerAt)

        // Rewinding a finished route resumes playback and clears lingerAt.
        session.seekRoute(0.4)
        assertFalse(state.route!!.finished)
        assertTrue(state.route!!.playing)
        assertNull(state.lingerAt)

        // Seeking reclaims control after joystick takeover.
        session.showJoystick(true)
        session.stick(0.0, 1.0, held = true)
        assertEquals(MoveMode.JOYSTICK, state.mode)
        session.seekRoute(0.6)
        assertEquals(MoveMode.ROUTE, state.mode)
        assertTrue(state.route!!.playing)
        assertEquals(total * 0.6, state.route!!.travelled, 1e-6)

        // Non-finite seek is ignored.
        session.seekRoute(Double.NaN)
        assertEquals(total * 0.6, state.route!!.travelled, 1e-6)
    }

    @Test fun `leaving a route stays mocked where it had got to`() {
        val route = SavedRoute("r", "Trip", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)), speedKmh = 36.0)
        fun leave(prepare: MockSession.() -> Unit) = MockSession().apply {
            startRoute(route)
            tick(10.0)
            prepare()
            val at = state.value.position
            assertTrue(holdHere())
            assertNull(state.value.route)
            assertTrue(state.value.injecting)
            assertEquals(at, tick(1.0)!!.position)
        }
        leave { }
        leave { pause() }
        leave { repeat(400) { tick(1.0) } }
        leave { showJoystick(true); stick(1.0, 0.0, true); tick(1.0) }

        val paused = MockSession().apply { startRoute(route); showJoystick(true); stick(1.0, 0.0, true); pause() }
        assertFalse("the real location is in use already", paused.state.value.injecting)
        assertFalse(paused.holdHere())
        assertFalse(MockSession().apply { teleport("Home", LatLng(1.0, 1.0)) }.holdHere())
    }

    @Test fun `a route is not credited with the time slept through before it`() {
        val s = MockSession()
        val route = SavedRoute(
            id = "r", name = "R", speedKmh = 5.0,
            path = listOf(RoutePoint(40.0, -3.0), RoutePoint(40.05, -3.0)),
        )
        s.teleport("Stay", LatLng(40.0, -3.0))
        s.tickByClock(1.0)
        s.startRoute(route)
        // The clock of the service last ran before a half-hour sleep.
        s.tickByClock(1800.0)
        assertEquals(0.0, s.state.value.route!!.travelled, 1e-6)
        s.tickByClock(1.0)
        val afterOne = s.state.value.route!!.travelled
        assertTrue(afterOne in 0.1..10.0)
        s.stick(0.0, 1.0, held = true)
        s.tickByClock(1.0)
        s.stick(0.0, 0.0, held = false)
        s.resumeRoute()
        s.tickByClock(1800.0)
        assertEquals(afterOne, s.state.value.route!!.travelled, 1e-6)
        s.tickByClock(1800.0)
        assertTrue("long steps on the way still count", s.state.value.route!!.travelled > 1000.0)
    }

    @Test fun `updating building linger on route arrival clears route and simulator cleanly`() {
        val dest = LatLng(40.001, -3.0)
        val shortRoute = SavedRoute(
            id = "short",
            name = "Morning Walk",
            path = listOf(RoutePoint(40.0, -3.0), RoutePoint(dest.lat, dest.lng, name = "Office")),
            speedKmh = 36.0,
            linger = true,
        )
        val s = MockSession()
        s.startRoute(shortRoute, lingerConfig = LingerConfig(LingerMode.BUILDING, pace = LingerPace.NATURAL))
        // Step past arrival -> enters Building SEARCHING while route is still attached.
        repeat(20) { s.tick(1.0) }
        assertEquals(MoveMode.ROUTE, s.state.value.mode)
        assertTrue(s.state.value.route!!.finished)
        assertEquals(dest, s.state.value.lingerAt)

        // Changing linger pace while waiting for Overpass cleanly drops route & simulator.
        s.updateLinger(LingerConfig(LingerMode.BUILDING, pace = LingerPace.ACTIVE))
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertNull("route must be cleared when transitioning to linger", s.state.value.route)
        assertEquals("Office", s.state.value.name)
        assertEquals(dest, s.state.value.origin)
        assertEquals(BuildingLookupState.SEARCHING, s.state.value.buildingLookup)
        // resumeRoute() is now a no-op because simulator was cleared.
        s.resumeRoute()
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertNull(s.state.value.route)

        // Switching from pending Building arrival directly to Area linger also applies the destination name.
        val s2 = MockSession()
        s2.startRoute(shortRoute, lingerConfig = LingerConfig(LingerMode.BUILDING, pace = LingerPace.NATURAL))
        repeat(20) { s2.tick(1.0) }
        s2.updateLinger(LingerConfig(LingerMode.AREA, radiusM = 150.0, pace = LingerPace.NATURAL))
        assertEquals(MoveMode.LINGER, s2.state.value.mode)
        assertNull(s2.state.value.route)
        assertEquals("Office", s2.state.value.name)
    }

    @Test fun `route arrival into area linger pauses and resumes cleanly without restarting route`() {
        val dest = LatLng(40.001, -3.0)
        val shortRoute = SavedRoute(
            id = "area-arrive",
            name = "Park Walk",
            path = listOf(RoutePoint(40.0, -3.0), RoutePoint(dest.lat, dest.lng, name = "Park")),
            speedKmh = 36.0,
            linger = true,
        )
        val s = MockSession()
        s.startRoute(shortRoute, lingerConfig = LingerConfig(LingerMode.AREA, radiusM = 120.0, pace = LingerPace.NATURAL))
        repeat(20) { s.tick(1.0) }
        assertEquals(MoveMode.LINGER, s.state.value.mode)
        assertNull(s.state.value.route)
        assertEquals("Park", s.state.value.name)
        assertEquals(120.0, requireNotNull(s.state.value.lingerRadiusM), 1e-6)

        s.pause()
        assertEquals(RunState.PAUSED, s.state.value.run)
        assertFalse(s.state.value.injecting)
        assertNull(s.tick(1.0))
        assertEquals(0.0, s.state.value.speedMps, 1e-9)

        s.resume()
        assertEquals(RunState.RUNNING, s.state.value.run)
        assertTrue(s.state.value.injecting)
        assertNotNull(s.tick(1.0))
        s.resumeRoute()
        assertEquals(MoveMode.LINGER, s.state.value.mode)
    }
}
