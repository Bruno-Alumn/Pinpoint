package io.github.brunoalumn.pinpoint.mock

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MockEdgeCasesTest {

    @Test
    fun startRouteIgnoresEmptyPathWithoutCrashing() {
        val session = MockSession()
        session.startRoute(SavedRoute("empty", "Empty", path = emptyList()))
        assertEquals(RunState.IDLE, session.state.value.run)
        assertFalse(session.state.value.active)
    }

    @Test
    fun setCruiseRequiresVisibleJoystickAndAtomicallyTakesOverFromRoute() {
        val session = MockSession()
        val route = SavedRoute(
            "r", "Trip", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)), speedKmh = 36.0,
        )
        session.startRoute(route)

        // Hidden joystick should not lock cruise.
        session.setCruise(true)
        assertFalse(session.state.value.joystick.cruise)
        assertEquals(MoveMode.ROUTE, session.state.value.mode)

        // Visible joystick locks cruise and pauses the route in one state transition.
        session.showJoystick(true)
        session.setCruise(true)
        assertTrue(session.state.value.joystick.cruise)
        assertEquals(MoveMode.JOYSTICK, session.state.value.mode)
        assertFalse(session.state.value.route!!.playing)
    }

    @Test
    fun lingerClearsActiveCruise() {
        val session = MockSession()
        val home = LatLng(40.0, -3.0)
        session.showJoystick(true)
        session.teleport("Home", home, linger = true)
        session.setCruise(true)
        assertTrue(session.state.value.joystick.cruise)
        // Re-set lingerAt via fresh teleport+linger and simulate building reply.
        session.teleport("Home", home, linger = true)
        session.linger(home, null)
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertFalse(session.state.value.joystick.cruise)
    }

    @Test
    fun tickGuardsNonFiniteDtCapsDozeSpikeAndAvoidsStationaryStateChurn() {
        val session = MockSession()
        val home = LatLng(40.0, -3.0)
        session.teleport("Home", home)
        val initialState = session.state.value

        // Stationary tick should not allocate/replace MockState.
        val fix = session.tick(1.0)!!
        assertEquals(home, fix.position)
        assertSame(initialState, session.state.value)

        // Non-finite or negative dt never corrupts coordinates.
        assertEquals(home, session.tick(Double.NaN)!!.position)
        assertEquals(home, session.tick(-10.0)!!.position)
        assertEquals(home, session.tick(Double.POSITIVE_INFINITY)!!.position)

        // Doze wake dt clamping caps joystick/linger steps to <= 2s while preserving route wall-clock time.
        assertEquals(0.0, MockLocationService.clampTickDt(Double.NaN, MoveMode.JOYSTICK), 0.0)
        assertEquals(0.0, MockLocationService.clampTickDt(-5.0, MoveMode.ROUTE), 0.0)
        assertEquals(2.0, MockLocationService.clampTickDt(3600.0, MoveMode.JOYSTICK), 0.0)
        assertEquals(2.0, MockLocationService.clampTickDt(3600.0, MoveMode.LINGER), 0.0)
        assertEquals(3600.0, MockLocationService.clampTickDt(3600.0, MoveMode.ROUTE), 0.0)

        session.showJoystick(true)
        session.setJoystickSpeed(36.0) // 10 m/s
        session.stick(0.0, 1.0, held = true)
        session.setCruise(true)
        val clampedDt = MockLocationService.clampTickDt(3600.0, session.state.value.mode)
        val afterDoze = session.tick(clampedDt)!!
        val moved = Geo.distance(home, afterDoze.position)
        assertTrue("Expected Doze step capped near 20m, got $moved", moved in 15.0..25.0)
    }

    @Test
    fun notificationTextAndThrottleSeparateStructuralFromTelemetryChanges() {
        val a = MockLocationService.NotificationText.of(
            MockState(run = RunState.RUNNING, mode = MoveMode.JOYSTICK, name = "Park", position = LatLng(40.0, -3.0), speedMps = 2.0),
            Units.METRIC,
            null,
        )
        val b = MockLocationService.NotificationText.of(
            MockState(run = RunState.RUNNING, mode = MoveMode.JOYSTICK, name = "Park", position = LatLng(40.0001, -3.0), speedMps = 2.0),
            Units.METRIC,
            null,
        )
        val paused = MockLocationService.NotificationText.of(
            MockState(run = RunState.PAUSED, mode = MoveMode.JOYSTICK, name = "Park", position = LatLng(40.0001, -3.0), speedMps = 0.0),
            Units.METRIC,
            null,
        )

        assertNotEquals(a, b)
        assertEquals(a.structuralKey, b.structuralKey)
        assertNotEquals(b.structuralKey, paused.structuralKey)

        assertEquals(500L, MockLocationService.notificationMinGapMs(structural = true, screenOn = true))
        assertEquals(500L, MockLocationService.notificationMinGapMs(structural = true, screenOn = false))
        assertEquals(3_000L, MockLocationService.notificationMinGapMs(structural = false, screenOn = true))
        assertEquals(15_000L, MockLocationService.notificationMinGapMs(structural = false, screenOn = false))
    }

    @Test
    fun joystickUiStateIgnoresPositionDriftAndNonFiniteBearing() {
        val s1 = JoystickUiState.from(
            MockState(run = RunState.RUNNING, mode = MoveMode.JOYSTICK, position = LatLng(40.0, -3.0), bearing = 90.2, speedMps = 1.5),
        )
        val s2 = JoystickUiState.from(
            MockState(run = RunState.RUNNING, mode = MoveMode.JOYSTICK, position = LatLng(40.1, -3.1), bearing = 90.4, speedMps = 2.0),
        )
        assertEquals(s1, s2)

        val nanBearing = JoystickUiState.from(MockState(bearing = Double.NaN))
        assertEquals(0, nanBearing.bearingDeg)

        val session = MockSession()
        session.setJoystickSpeed(Double.NaN)
        assertEquals(5.0, session.state.value.joystick.speedKmh, 0.0)
        session.setJoystickSpeed(0.1)
        assertEquals(0.5, session.state.value.joystick.speedKmh, 0.0)
        session.setJoystickSpeed(500.0)
        assertEquals(200.0, session.state.value.joystick.speedKmh, 0.0)
    }

    @Test
    fun seekWhilePausedPublishesZeroSpeedAndAltitudeHelperSkipsRedundantGpxPolls() {
        val session = MockSession()
        val route = SavedRoute(
            "r", "Trip", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)), speedKmh = 36.0,
        )
        session.startRoute(route)
        session.pause()
        session.seekRoute(0.5)
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertEquals(0.0, session.state.value.speedMps, 0.0)
        assertFalse(session.state.value.route!!.playing)

        val origin = LatLng(40.0, -3.0)
        val nearby = LatLng(40.0005, -3.0) // ~55 m away (> 25 m)
        // With GPX elevation already present and geoid cached, skip redundant 25 m polls.
        assertFalse(
            MockLocationService.shouldLookupAltitude(
                looked = origin,
                position = nearby,
                hasGround = true,
                needTerrain = false,
                jumped = false,
            ),
        )
        // Without GPX elevation, > 25 m triggers a terrain lookup.
        assertTrue(
            MockLocationService.shouldLookupAltitude(
                looked = origin,
                position = nearby,
                hasGround = true,
                needTerrain = true,
                jumped = false,
            ),
        )
        // A > 2 km jump refreshes geoid offset even when GPX elevation is present.
        assertTrue(
            MockLocationService.shouldLookupAltitude(
                looked = origin,
                position = nearby,
                hasGround = true,
                needTerrain = false,
                jumped = true,
            ),
        )
    }
}
