package io.github.brunoalumn.pinpoint.mock

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import io.github.brunoalumn.pinpoint.PinpointApp
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineRun
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripBuilder
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Prefs
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

        // Doze wake dt clamping caps joystick steps to <= 2s while preserving route wall-clock time.
        assertEquals(0.0, MockLocationService.clampTickDt(Double.NaN, MoveMode.JOYSTICK), 0.0)
        assertEquals(0.0, MockLocationService.clampTickDt(-5.0, MoveMode.ROUTE), 0.0)
        assertEquals(2.0, MockLocationService.clampTickDt(3600.0, MoveMode.JOYSTICK), 0.0)
        assertEquals(3600.0, MockLocationService.clampTickDt(3600.0, MoveMode.LINGER), 0.0)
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

    @Test
    fun updateLingerPreservesMomentumAndCachesBuildingAcrossModeToggles() {
        val session = MockSession()
        val anchor = LatLng(43.3183, -1.9812)
        val office = Building(
            outline = listOf(
                LatLng(43.3181, -1.9815),
                LatLng(43.3181, -1.9809),
                LatLng(43.3185, -1.9809),
                LatLng(43.3185, -1.9815),
            ),
            name = "Office",
        )

        // Start Building linger: modeLabel immediately reflects "Finding building" while searching.
        session.teleport("Office", anchor, linger = true, lingerConfig = LingerConfig(LingerMode.BUILDING, 100.0, LingerPace.ACTIVE))
        assertEquals("Finding building", session.state.value.modeLabel)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)

        // Overpass responds with the building.
        session.linger(anchor, office, answered = true)
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertEquals(BuildingLookupState.FOUND, session.state.value.buildingLookup)
        assertEquals(office, session.state.value.building)

        // Advance until walker moves in Area mode, then adjust radius live without losing position or dropping to PINNED.
        session.updateLinger(LingerConfig(LingerMode.AREA, 300.0, LingerPace.ACTIVE))
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertEquals(300.0, session.state.value.lingerRadiusM!!, 0.0)
        assertEquals(anchor, session.state.value.origin)
        assertEquals(BuildingLookupState.IDLE, session.state.value.buildingLookup)

        repeat(120) { session.tick(1.0) }
        val beforeResize = session.state.value.position!!
        // Expand radius slightly while walking/resting: position stays identical and mode remains LINGER.
        session.updateLinger(LingerConfig(LingerMode.AREA, 350.0, LingerPace.ACTIVE))
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertEquals(beforeResize, session.state.value.position)
        assertEquals(anchor, session.state.value.origin)
        assertEquals(350.0, session.state.value.lingerRadiusM!!, 0.0)

        // Switch back to Building at the same anchor: hits cached building instantly without dropping to PINNED or re-searching.
        session.updateLinger(LingerConfig(LingerMode.BUILDING, 350.0, LingerPace.NATURAL))
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertEquals(office, session.state.value.building)
        assertEquals(BuildingLookupState.FOUND, session.state.value.buildingLookup)
        assertNull(session.state.value.lingerAt)
        assertNull(session.state.value.lingerRadiusM)
    }

    @Test
    fun switchingAreaToUncachedBuildingStaysInLingerAndReportsOfflineVsNotFound() {
        val session = MockSession()
        val park = LatLng(43.3183, -1.9812)
        session.teleport("Park", park, linger = true, lingerConfig = LingerConfig(LingerMode.AREA, 150.0, LingerPace.NATURAL))
        assertEquals(MoveMode.LINGER, session.state.value.mode)

        // Switching to Building on an uncached spot stays smoothly in LINGER while searching.
        session.updateLinger(LingerConfig(LingerMode.BUILDING, 150.0, LingerPace.NATURAL))
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertEquals(park, session.state.value.lingerAt)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        assertEquals("Finding building", session.state.value.modeLabel)

        // Offline lookup failure marks OFFLINE cleanly without caching a negative result.
        session.linger(park, null, answered = false)
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertEquals(BuildingLookupState.OFFLINE, session.state.value.buildingLookup)

        // Later online response with no building marks NOT_FOUND.
        session.linger(park, null, answered = true)
        assertEquals(BuildingLookupState.NOT_FOUND, session.state.value.buildingLookup)
        assertEquals("Lingering nearby", session.state.value.modeLabel)
    }

    @Test
    fun pausedSeekToEndPreservesRouteEvenWithLingerOnArrival() {
        val session = MockSession()
        val route = SavedRoute(
            "r",
            "Errand",
            path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)),
            speedKmh = 36.0,
            linger = true,
        )
        session.startRoute(route, LingerConfig(LingerMode.AREA, 120.0, LingerPace.NATURAL))
        session.pause()
        session.seekRoute(1.0)
        assertEquals(MoveMode.ROUTE, session.state.value.mode)
        assertNotNull(session.state.value.route)
        assertTrue(session.state.value.route!!.finished)
        assertNull(session.state.value.lingerAt)

        // User can scrub back to 50% without losing the route.
        session.seekRoute(0.5)
        assertEquals(MoveMode.ROUTE, session.state.value.mode)
        assertFalse(session.state.value.route!!.finished)
    }

    @Test
    fun notificationStructuralKeyTracksLiveAreaRadiusChanges() {
        val s100 = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.LINGER,
            name = "Plaza",
            position = LatLng(43.3183, -1.9812),
            lingerRadiusM = 100.0,
        )
        val s250 = s100.copy(lingerRadiusM = 250.0)
        val t100 = MockLocationService.NotificationText.of(s100, Units.METRIC, null)
        val t250 = MockLocationService.NotificationText.of(s250, Units.METRIC, null)
        assertNotEquals(t100.structuralKey, t250.structuralKey)
        assertTrue(t250.body.contains("250 m"))
    }

    @Test
    fun mockProvidersComputeRealisticIndoorOutdoorAndSanitizedMetadata() {
        val indoorWalk = MockProviders.computeFixMetadata(
            OutgoingFix(LatLng(40.0, -3.0), accuracyM = 12.0, altitudeM = 650.0, bearing = -45.0, speedMps = 1.0, indoors = true),
        )
        val outdoorDrive = MockProviders.computeFixMetadata(
            OutgoingFix(LatLng(40.0, -3.0), accuracyM = 5.0, altitudeM = 650.0, bearing = 405.0, speedMps = 18.0, indoors = false),
        )
        val corrupt = MockProviders.computeFixMetadata(
            OutgoingFix(LatLng(40.0, -3.0), accuracyM = Double.NaN, altitudeM = Double.POSITIVE_INFINITY, bearing = Double.NaN, speedMps = -3.0),
        )

        assertEquals(315f, indoorWalk.bearingDeg, 1e-4f)
        assertEquals(45f, outdoorDrive.bearingDeg, 1e-4f)
        assertTrue(indoorWalk.verticalAccuracyM!! > outdoorDrive.verticalAccuracyM!!)
        assertTrue(indoorWalk.bearingAccuracyDeg > outdoorDrive.bearingAccuracyDeg)
        assertTrue(indoorWalk.speedAccuracyMps > 0.5f)

        assertEquals(5f, corrupt.accuracyM, 1e-4f)
        assertNull(corrupt.altitudeM)
        assertNull(corrupt.verticalAccuracyM)
        assertEquals(0f, corrupt.bearingDeg, 1e-4f)
        assertEquals(0f, corrupt.speedMps, 1e-4f)
    }

    @Test
    fun staleInFlightOverpassRepliesAreStrictlyDiscardedAcrossModeAndSessionTransitions() {
        val session = MockSession()
        val a = LatLng(43.3183, -1.9812)
        val b = LatLng(43.3250, -1.9700)
        val office = Building(
            outline = listOf(
                LatLng(43.3181, -1.9815),
                LatLng(43.3181, -1.9809),
                LatLng(43.3185, -1.9809),
                LatLng(43.3185, -1.9815),
            ),
            name = "Office",
        )

        // 1. Building(A) -> Area(A): stale Overpass reply must NEVER overwrite Area Wander or buildingLookup.
        session.teleport("Spot A", a, linger = true, lingerConfig = LingerConfig(LingerMode.BUILDING, 100.0, LingerPace.NATURAL))
        val token1 = session.buildingLookupToken()
        session.updateLinger(LingerConfig(LingerMode.AREA, 200.0, LingerPace.ACTIVE))
        session.linger(a, office, answered = true, expectedToken = token1)
        session.linger(a, office, answered = true)
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertEquals(200.0, session.state.value.lingerRadiusM!!, 0.0)
        assertNull(session.state.value.building)
        assertEquals(BuildingLookupState.IDLE, session.state.value.buildingLookup)

        // 2. Area(A) -> Building(A): stale failure from token1 (e.g. cancelled HTTP #1) must NOT clobber fresh token2.
        session.updateLinger(LingerConfig(LingerMode.BUILDING, 200.0, LingerPace.NATURAL))
        val token2 = session.buildingLookupToken()
        assertNotEquals(token1, token2)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        session.linger(a, null, answered = false, expectedToken = token1)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        assertEquals(a, session.state.value.lingerAt)

        // 3. Tweaking pace while searching the same anchor keeps token2 alive so the in-flight fetch still lands.
        session.updateLinger(LingerConfig(LingerMode.BUILDING, 200.0, LingerPace.ACTIVE))
        assertEquals(token2, session.buildingLookupToken())
        session.linger(a, office, answered = true, expectedToken = token2)
        assertEquals(office, session.state.value.building)
        assertEquals(BuildingLookupState.FOUND, session.state.value.buildingLookup)

        // 4. Pause while searching: stale reply (with or without token) must NEVER mutate paused state or inject speed.
        session.teleport("Spot B", b, linger = true, lingerConfig = LingerConfig(LingerMode.BUILDING, 100.0, LingerPace.NATURAL))
        val tokenPause = session.buildingLookupToken()
        session.pause()
        session.linger(b, office, answered = true, expectedToken = tokenPause)
        session.linger(b, office, answered = true)
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertEquals(0.0, session.state.value.speedMps, 0.0)
        assertNull(session.state.value.building)

        // 5. Stop while searching: stale reply must NEVER revive stopped session.
        session.teleport("Spot B", b, linger = true, lingerConfig = LingerConfig(LingerMode.BUILDING, 100.0, LingerPace.NATURAL))
        val tokenStop = session.buildingLookupToken()
        session.stop()
        session.linger(b, office, answered = true, expectedToken = tokenStop)
        session.linger(b, office, answered = true)
        assertEquals(RunState.IDLE, session.state.value.run)
        assertFalse(session.state.value.active)

        // 6. Teleport elsewhere or start route while searching: stale reply strictly discarded.
        session.teleport("Spot A", a, linger = true, lingerConfig = LingerConfig(LingerMode.BUILDING, 100.0, LingerPace.NATURAL))
        val tokenRoute = session.buildingLookupToken()
        val route = SavedRoute("r", "Trip", path = listOf(RoutePoint(a.lat, a.lng), RoutePoint(b.lat, b.lng)), speedKmh = 20.0)
        session.startRoute(route)
        session.linger(a, office, answered = true, expectedToken = tokenRoute)
        session.linger(a, office, answered = true)
        assertEquals(MoveMode.ROUTE, session.state.value.mode)
        assertNull(session.state.value.building)
        assertNotNull(session.state.value.route)
    }

    @Test
    fun serviceStartCommandPlanHandlesColdStopStickyRestartAndStaleNotificationActions() {
        // Cold ACTION_STOP (via getService) shuts down without flashing a foreground notification.
        assertEquals(
            MockLocationService.StartCommandOutcome.SHUTDOWN_WITHOUT_FOREGROUND,
            MockLocationService.resolveStartCommand(
                action = MockLocationService.ACTION_STOP,
                inForeground = false,
                activeAfterAction = false,
                isStickyRestart = false,
            ),
        )
        // System START_STICKY restart with nothing to resume shuts down without entering foreground.
        assertEquals(
            MockLocationService.StartCommandOutcome.SHUTDOWN_WITHOUT_FOREGROUND,
            MockLocationService.resolveStartCommand(
                action = null,
                inForeground = false,
                activeAfterAction = false,
                isStickyRestart = true,
            ),
        )
        // System START_STICKY restart with restored session enters foreground and runs.
        assertEquals(
            MockLocationService.StartCommandOutcome.ENTER_FOREGROUND_AND_RUN,
            MockLocationService.resolveStartCommand(
                action = null,
                inForeground = false,
                activeAfterAction = true,
                isStickyRestart = true,
            ),
        )
        // Stale notification ACTION_PAUSE/ACTION_RESUME delivered via startForegroundService on cold service
        // must enter foreground briefly before shutting down to satisfy Android's FGS contract.
        assertEquals(
            MockLocationService.StartCommandOutcome.ENTER_FOREGROUND_THEN_SHUTDOWN,
            MockLocationService.resolveStartCommand(
                action = MockLocationService.ACTION_PAUSE,
                inForeground = false,
                activeAfterAction = false,
                isStickyRestart = false,
            ),
        )
        assertEquals(
            MockLocationService.StartCommandOutcome.ENTER_FOREGROUND_THEN_SHUTDOWN,
            MockLocationService.resolveStartCommand(
                action = MockLocationService.ACTION_RESUME,
                inForeground = false,
                activeAfterAction = false,
                isStickyRestart = false,
            ),
        )
        // Warm service where ACTION_RESUME stopped the session (e.g. revoked permission) shuts down cleanly.
        assertEquals(
            MockLocationService.StartCommandOutcome.SHUTDOWN_WITHOUT_FOREGROUND,
            MockLocationService.resolveStartCommand(
                action = MockLocationService.ACTION_RESUME,
                inForeground = true,
                activeAfterAction = false,
                isStickyRestart = false,
            ),
        )
    }

    @Test
    fun rapidPauseResumeStopAndRestartTransitionsRemainConsistent() {
        val session = MockSession()
        val spot = LatLng(43.3183, -1.9812)
        val areaCfg = LingerConfig(LingerMode.AREA, 150.0, LingerPace.ACTIVE)

        session.teleport("Plaza", spot, linger = true, lingerConfig = areaCfg)
        val t1 = session.buildingLookupToken()
        assertTrue(session.state.value.injecting)

        session.pause()
        val t2 = session.buildingLookupToken()
        assertTrue(t2 > t1)
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertFalse(session.state.value.injecting)
        assertNull(session.tick(1.0))

        // Duplicate pause is a no-op; resume restores active Area Wander.
        session.pause()
        assertEquals(t2, session.buildingLookupToken())
        session.resume()
        val t3 = session.buildingLookupToken()
        assertTrue(t3 > t2)
        assertEquals(RunState.RUNNING, session.state.value.run)
        assertEquals(MoveMode.LINGER, session.state.value.mode)
        assertNotNull(session.tick(1.0))

        // Stop followed immediately by fresh start resets all prior state cleanly.
        session.stop()
        assertEquals(RunState.IDLE, session.state.value.run)
        assertNull(session.state.value.lingerRadiusM)
        session.teleport("Plaza", spot, linger = true, lingerConfig = LingerConfig(LingerMode.BUILDING, 150.0, LingerPace.NATURAL))
        assertEquals(RunState.RUNNING, session.state.value.run)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        assertEquals(spot, session.state.value.lingerAt)
    }

    @Test
    fun altitudeHelpersAvoidMidRouteDropoutsAndBearingJitterStaysZeroWhenHalted() {
        val start = LatLng(43.3183, -1.9812)
        val fiveKmAway = LatLng(43.3633, -1.9812) // ~5 km continuous drive
        val sixtyKmAway = LatLng(43.8583, -1.9812) // ~60 km teleport

        // Continuous driving (>2 km, <50 km) refreshes geoid in background without resetting 3D altitude.
        assertTrue(MockLocationService.needsGeoidRefresh(start, fiveKmAway))
        assertFalse(MockLocationService.isTeleportJump(start, fiveKmAway))
        // True teleport (>50 km) resets cached ground/altitude cleanly.
        assertTrue(MockLocationService.isTeleportJump(start, sixtyKmAway))
        assertTrue(MockLocationService.isTeleportJump(null, start))

        // Cold-start / offline-backoff lookups for the same destination must NEVER self-cancel,
        // while >50 km teleports DO invalidate stale cache and cancel the stale in-flight lookup.
        assertFalse(MockLocationService.isStaleAltitudeCache(null, start))
        assertFalse(MockLocationService.isStaleAltitudeCache(start, fiveKmAway))
        assertTrue(MockLocationService.isStaleAltitudeCache(start, sixtyKmAway))
        assertFalse(MockLocationService.shouldCancelAltitudeLookup(start, start))
        assertFalse(MockLocationService.shouldCancelAltitudeLookup(start, fiveKmAway))
        assertTrue(MockLocationService.shouldCancelAltitudeLookup(start, sixtyKmAway))
        assertTrue(MockLocationService.shouldCancelAltitudeLookup(null, start))

        // Halted (red light / stop / stationary) emits strictly zero bearing wobble.
        assertEquals(123.4, MockLocationService.jitterBearing(123.4, speedMps = 0.0, wave = 2.0), 1e-9)
        assertEquals(123.4, MockLocationService.jitterBearing(123.4, speedMps = 0.2, wave = -2.0), 1e-9)

        // Walking has wider smooth wobble than driving; indoor walking widens slightly; wraps cleanly across 0/360.
        val walkOut = MockLocationService.jitterBearing(100.0, speedMps = 1.4, wave = 2.0, indoors = false)
        val walkIn = MockLocationService.jitterBearing(100.0, speedMps = 1.4, wave = 2.0, indoors = true)
        val drive = MockLocationService.jitterBearing(100.0, speedMps = 18.0, wave = 2.0, indoors = false)
        assertEquals(102.0, walkOut, 1e-6)
        assertEquals(103.5, walkIn, 1e-6)
        assertEquals(100.7, drive, 1e-6)
        assertEquals(358.0, MockLocationService.jitterBearing(0.0, speedMps = 1.4, wave = -2.0), 1e-6)
        assertEquals(0.0, MockLocationService.jitterBearing(Double.NaN, speedMps = 5.0, wave = 1.0), 1e-6)
    }

    @Test
    fun joystickOverlayClampingHandlesRotationFoldableCutoutsCruiseNotificationAndRelease() {
        // Portrait (1080x2400) overlay parked at bottom-right -> rotated landscape (2400x1080) with top/bottom insets.
        val (lx, ly) = JoystickOverlay.clampOverlayPosition(
            x = 800,
            y = 1900,
            viewW = 600,
            viewH = 850,
            boundsLeft = 80,
            boundsTop = 64,
            boundsRight = 2320,
            boundsBottom = 1020,
        )
        assertEquals(800, lx)
        assertEquals(170, ly) // 1020 - 850

        // Unfolded tablet -> narrow cover screen with display cutout: x clamps cleanly into left..right-viewW.
        val (fx, fy) = JoystickOverlay.clampOverlayPosition(
            x = 1600,
            y = 10,
            viewW = 600,
            viewH = 850,
            boundsLeft = 48,
            boundsTop = 96,
            boundsRight = 1040,
            boundsBottom = 2200,
        )
        assertEquals(440, fx) // 1040 - 600
        assertEquals(96, fy) // clamped below top cutout inset

        // Degenerate view larger than bounds pins cleanly to boundsLeft/boundsTop without inverting range.
        assertEquals(
            48 to 96,
            JoystickOverlay.clampOverlayPosition(500, 500, viewW = 2000, viewH = 2000, 48, 96, 900, 900),
        )
        val (estW, estH) = JoystickOverlay.estimatedSizePx(collapsed = false, density = Float.NaN)
        assertTrue(estW > 0 && estH > 0)

        // Cruise lock surfaces "Cruise · <speed>" in notification body and bumps structuralKey immediately.
        val joyBase = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.JOYSTICK,
            name = "Park",
            position = LatLng(43.3183, -1.9812),
            speedMps = 2.5,
            joystick = JoystickState(visible = true, speedKmh = 9.0, cruise = false),
        )
        val joyCruise = joyBase.copy(joystick = joyBase.joystick.copy(cruise = true))
        val nBase = MockLocationService.NotificationText.of(joyBase, Units.METRIC, null)
        val nCruise = MockLocationService.NotificationText.of(joyCruise, Units.METRIC, null)
        assertFalse(nBase.body.contains("Cruise"))
        assertTrue(nCruise.body.contains("Cruise · 9 km/h"))
        assertNotEquals(nBase.structuralKey, nCruise.structuralKey)

        // Releasing stick (as Stick's finally/onDispose does on cancel/minimize) stops motion immediately when cruise is off.
        val session = MockSession()
        session.teleport("Park", LatLng(43.3183, -1.9812))
        session.showJoystick(true)
        session.stick(1.0, 0.0, held = true)
        assertTrue(session.tick(0.5)!!.speedMps > 0.0)
        session.stick(0.0, 0.0, held = false)
        assertEquals(0.0, session.tick(0.5)!!.speedMps, 0.0)
    }

    @Test
    fun mockProvidersMonotonicTimestampsAndStationaryBearingContract() {
        // First fix uses raw clocks.
        assertEquals(1_000L to 50_000L, MockProviders.monotonicTimestamps(1_000L, 50_000L, 0L, 0L))
        // Same-tick rapid handoff or backward NTP step stays strictly monotonic.
        assertEquals(1_000L to 50_001L, MockProviders.monotonicTimestamps(900L, 50_000L, 1_000L, 50_000L))
        assertEquals(1_000L to 50_002L, MockProviders.monotonicTimestamps(950L, 49_000L, 1_000L, 50_001L))
        // Normal advancing clocks pass through unchanged.
        assertEquals(2_000L to 90_000L, MockProviders.monotonicTimestamps(2_000L, 90_000L, 1_000L, 50_002L))
        // A clock set back by hours is followed.
        assertEquals(5_000L to 90_000L, MockProviders.monotonicTimestamps(5_000L, 90_000L, 10_800_000L, 50_002L))

        // Stationary fresh pin omits bearing (no spurious 0 deg North cone); moving or explicit route stop keeps bearing.
        val stationary = MockProviders.computeFixMetadata(
            OutgoingFix(LatLng(43.3183, -1.9812), accuracyM = 5.0, altitudeM = null, bearing = 0.0, speedMps = 0.0),
        )
        val moving = MockProviders.computeFixMetadata(
            OutgoingFix(LatLng(43.3183, -1.9812), accuracyM = 5.0, altitudeM = null, bearing = 90.0, speedMps = 1.5),
        )
        val routeStopped = MockProviders.computeFixMetadata(
            OutgoingFix(LatLng(43.3183, -1.9812), accuracyM = 5.0, altitudeM = null, bearing = 180.0, speedMps = 0.0, hasBearing = true),
        )
        assertFalse(stationary.hasBearing)
        assertTrue(moving.hasBearing)
        assertTrue(routeStopped.hasBearing)
    }

    @Test
    fun routeJoystickCruiseHandoffsAndSpeedValidation() {
        val session = MockSession()
        // Eastbound route along equator (~90 deg bearing).
        val route = SavedRoute(
            "r", "East", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)), speedKmh = 36.0,
        )
        session.startRoute(route)
        session.tick(5.0)
        val routePos = session.state.value.position!!

        // Speed clamping & NaN guard.
        session.setRouteSpeed(Double.NaN)
        assertEquals(36.0, session.state.value.route!!.route.speedKmh, 0.0)
        session.setRouteSpeed(0.1)
        assertEquals(0.5, session.state.value.route!!.route.speedKmh, 0.0)
        session.setRouteSpeed(999.0)
        assertEquals(300.0, session.state.value.route!!.route.speedKmh, 0.0)
        session.setRouteSpeed(36.0)

        // Locking Cruise from Route seeds heading from route's East (~90 deg) bearing instead of stale 0 deg North.
        session.showJoystick(true)
        session.setCruise(true)
        assertEquals(MoveMode.JOYSTICK, session.state.value.mode)
        assertEquals(90.0, session.state.value.bearing, 0.5)
        session.tick(3.0)
        assertNotEquals(routePos, session.state.value.position)

        // Unlocking cruise without stick held clears speedMps immediately.
        session.setCruise(false)
        assertEquals(0.0, session.state.value.speedMps, 0.0)

        // Closing joystick after mid-route takeover restores clean paused-route state (not hybrid PINNED + route).
        session.showJoystick(false)
        assertEquals(MoveMode.ROUTE, session.state.value.mode)
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertEquals(0.0, session.state.value.speedMps, 0.0)
        assertFalse(session.state.value.route!!.playing)
        // It stands still where the joystick has led, instead of jumping back to the route.
        val left = session.state.value.position
        assertNotEquals(routePos, left)
        assertEquals(left, session.tick(1.0)?.position)
        assertEquals(left, session.state.value.position)
        val gone = session.state.value.route!!.let { it.travelled / (it.travelled + it.remaining) }
        session.seekRoute(0.9)
        session.tick(1.0)
        assertTrue("scrubbing still moves it", Geo.distance(left!!, session.state.value.position!!) > 10.0)
        session.seekRoute(gone)

        // Resuming route after joystick steering snaps position back to route immediately (before next tick).
        session.showJoystick(true)
        session.setJoystickSpeed(36.0)
        session.stick(0.0, 1.0, held = true)
        session.tick(4.0)
        val drifted = session.state.value.position!!
        assertTrue(Geo.distance(routePos, drifted) > 10.0)
        session.resumeRoute()
        assertEquals(MoveMode.ROUTE, session.state.value.mode)
        assertTrue(Geo.distance(routePos, session.state.value.position!!) < 0.5)
    }

    @Test
    fun clearLeftoversPredicateAndStickyRestartGuardsPreventStaleOrPausedRevival() {
        var cleared = 0
        // Active session prevents startup clearLeftovers() from removing test providers underneath it.
        assertFalse(MockProviders.runClearLeftoversIfAllowed({ false }) { cleared++ })
        assertEquals(0, cleared)
        assertTrue(MockProviders.runClearLeftoversIfAllowed({ true }) { cleared++ })
        assertEquals(1, cleared)

        // START_STICKY never revives a paused pin, null place, or invalid coordinates.
        val valid = Place("last", "Donostia", LatLng(43.3183, -1.9812))
        val broken = Place("last", "Broken", LatLng(Double.NaN, 0.0))
        assertTrue(MockLocationService.shouldRestoreStickyPlace(valid, lastPaused = false))
        assertFalse(MockLocationService.shouldRestoreStickyPlace(valid, lastPaused = true))
        assertFalse(MockLocationService.shouldRestoreStickyPlace(null, lastPaused = false))
        assertFalse(MockLocationService.shouldRestoreStickyPlace(broken, lastPaused = false))
    }

    @Test
    fun aRestartGoesOnFromWhereARouteOrTheJoystickHadGot() {
        val session = MockSession()
        val held = { MockLocationService.heldPlace(session.state.value) }
        assertNull(held())
        session.startRoute(SavedRoute("r", "Trip", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)), speedKmh = 36.0))
        session.tick(10.0)
        assertEquals(session.state.value.position, held()!!.at)
        assertTrue(MockLocationService.isTravelling(session.state.value))
        session.pause()
        assertFalse(MockLocationService.isTravelling(session.state.value))
        assertEquals(Place("last", "Trip", session.state.value.position!!), held())
        session.resume()
        repeat(400) { session.tick(1.0) }
        assertTrue(session.state.value.route!!.finished)
        assertFalse(MockLocationService.isTravelling(session.state.value))
        assertEquals("not back at the start", session.state.value.position, held()!!.at)
        session.teleport("Home", LatLng(1.0, 1.0))
        assertNull("a pin is remembered as the last place", held())
        session.showJoystick(true)
        session.stick(1.0, 0.0, held = true)
        assertTrue(MockLocationService.isTravelling(session.state.value))
        assertNotNull(held())
        session.tick(1.0)
        session.showJoystick(false)
        assertEquals("steered away from the last place", session.state.value.position, held()!!.at)
        session.pause()
        assertNull("a paused pin gives the real location back", held())
    }

    @Test
    fun aRouteKnowsHowMuchOfItIsBehind() {
        val path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01), RoutePoint(0.0, 0.03))
        val route = SavedRoute("r", "Trip", path = path, speedKmh = 36.0)
        val session = MockSession()
        val along = { session.routeProgress() }
        assertNull(along())
        session.startRoute(route)
        assertEquals(RouteProgress(0.0), along())
        session.tick(100.0)
        val saved = along()!!
        val there = session.state.value
        assertEquals(0.3, saved.distance, 0.01)

        val restarted = MockSession()
        restarted.startRoute(route, along = saved)
        val status = restarted.state.value.route!!
        assertTrue(Geo.distance(there.position!!, restarted.state.value.position!!) < 0.5)
        assertEquals(there.route!!.travelled, status.travelled, 0.01)
        assertEquals(there.route.remaining, status.remaining, 0.01)
        assertTrue(status.playing)

        session.pause()
        assertEquals("a paused route stays put", saved, along())
        session.resume()
        session.showJoystick(true)
        session.stick(1.0, 0.0, held = true)
        assertNull("steered off it", along())

        // Even one that was all but over still arrives, and nonsense starts at the start.
        restarted.startRoute(route, along = RouteProgress(1.0))
        assertFalse(restarted.state.value.route!!.finished)
        restarted.tick(1.0)
        assertTrue(restarted.state.value.route!!.finished)
        assertNull(restarted.routeProgress())
        for (odd in listOf(Double.NaN, -1.0)) {
            restarted.startRoute(route, along = RouteProgress(odd))
            assertEquals(0.0, restarted.state.value.route!!.travelled, 0.0)
        }

    }

    @Test
    fun aTripGoesOnInTheMiddleOfAWait() {
        val path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01))
        val ride = listOf(RoutePoint(0.0, 0.01), RoutePoint(0.0, 0.05))
        // About a quarter of an hour on foot, then the bus leaves after half an hour.
        val trip = TripBuilder().apply {
            road(TravelMode.WALK, path, listOf(1.4), emptySet())
            ride(TripLeg(TravelMode.BUS, 0, 0, line = "25"), ride, departs = 1_800.0, arrives = 2_400.0, calls = emptyList())
        }.build()!!
        val route = SavedRoute("r", "Bus", path = trip.path, trip = trip.trip, speedKmh = 5.0)
        assertNotNull("follows its timetable", route.realisticTrip)
        val session = MockSession()
        session.startRoute(route)
        for (at in listOf(1_000.0, 1_700.0, 2_100.0)) {
            session.startRoute(route)
            session.tick(at)
            val there = session.state.value.route!!
            val restarted = MockSession()
            restarted.startRoute(route, along = session.routeProgress())
            val status = restarted.state.value.route!!
            assertEquals("at $at s", there.etaSeconds, status.etaSeconds, 0.01)
            assertEquals(there.travelled, status.travelled, 0.01)
            assertEquals(there.activity, status.activity)
        }
        // At a speed of one's own, the distance counts.
        session.startRoute(route.copy(realistic = false), along = RouteProgress(0.5, 0.1))
        val half = session.state.value.route!!
        assertEquals(half.remaining, half.travelled, 1.0)
    }

    @Test
    fun aRunningRoutineFindsItsOwnWayBackAfterARestart() {
        val run = RoutineRun(Routine(name = "Day", steps = listOf(Step(Place("h", "Home", LatLng(1.0, 1.0))))), 0, null)
        assertTrue(MockLocationService.outlivesRestart(Prefs()))
        assertFalse(MockLocationService.outlivesRestart(Prefs(run = run)))
        assertTrue(MockLocationService.outlivesRestart(Prefs(run = run, lastPaused = true)))
    }

    @Test
    fun brokenProvidersAreTriedAgainAfterAWhile() {
        val broken = MockProviders.BrokenProviders()
        assertTrue(broken.due(0L).isEmpty())
        broken.add("gps", 1_000L)
        assertTrue(broken.due(1_000L).isEmpty())
        val later = 1_000L + MockProviders.BrokenProviders.RETRY_NANOS
        assertEquals(listOf("gps"), broken.due(later))
        assertTrue("handed out once", broken.due(later).isEmpty())
        broken.add("gps", later)
        broken.clear()
        assertTrue(broken.due(Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun midRouteLoopSpeedRealisticChangesUpdateStatusSynchronouslyAndNotificationShowsPausedAndLap() {
        val session = MockSession()
        val path = listOf(RoutePoint(43.3180, -1.9810), RoutePoint(43.3270, -1.9810)) // ~1000 m
        val planned = TripBuilder().apply {
            road(TravelMode.WALK, path, listOf(1.0), emptySet())
        }.build()!!
        val route = SavedRoute(
            id = "r1",
            name = "Bay Walk",
            path = planned.path,
            loop = LoopMode.ONCE,
            speedKmh = 36.0, // 10 m/s steady
            trip = planned.trip,
            realistic = true,
        )
        session.startRoute(route)

        // Pause at midpoint and toggle realistic -> steady speed: etaSeconds updates immediately without a tick.
        session.seekRoute(0.5)
        session.pause()
        val realisticEta = session.state.value.route!!.etaSeconds
        session.setRealistic(false)
        val steadyEtaAt36 = session.state.value.route!!.etaSeconds
        assertTrue("Expected faster steady ETA ($steadyEtaAt36) than realistic walk ETA ($realisticEta)", steadyEtaAt36 < realisticEta * 0.5)

        // Changing speed while paused updates etaSeconds synchronously.
        session.setRouteSpeed(72.0)
        val steadyEtaAt72 = session.state.value.route!!.etaSeconds
        assertEquals(steadyEtaAt36 / 2.0, steadyEtaAt72, 1.0)

        // Switching ONCE -> PING_PONG while paused immediately expands remaining distance to full return lap.
        val onceRemaining = session.state.value.route!!.remaining
        session.setLoop(LoopMode.PING_PONG)
        val pingPongRemaining = session.state.value.route!!.remaining
        assertTrue("Expected PING_PONG remaining ($pingPongRemaining) > 2x ONCE ($onceRemaining)", pingPongRemaining > onceRemaining * 2.5)
        assertFalse(session.state.value.route!!.playing)

        // Switching a finished ONCE route with pending arrival-linger lookup to LOOP cancels the stale lookup.
        session.resume()
        session.setLingerOnArrival(true)
        session.setLoop(LoopMode.ONCE)
        session.seekRoute(1.0)
        val finishedRoute = requireNotNull(session.state.value.route)
        assertTrue(finishedRoute.finished)
        assertFalse(finishedRoute.playing)
        val pendingLingerAt = requireNotNull(session.state.value.lingerAt)
        val staleToken = session.buildingLookupToken()
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        session.setLoop(LoopMode.LOOP)
        val resumedLoop = requireNotNull(session.state.value.route)
        assertFalse(resumedLoop.finished)
        assertTrue(resumedLoop.playing)
        assertNull(session.state.value.lingerAt)
        assertEquals(BuildingLookupState.IDLE, session.state.value.buildingLookup)
        assertNotEquals(staleToken, session.buildingLookupToken())
        // A late Overpass reply from the cancelled lookup must NOT hijack the resumed looping route.
        session.linger(pendingLingerAt, building = null, answered = true, expectedToken = staleToken)
        assertEquals(MoveMode.ROUTE, session.state.value.mode)

        // NotificationText surfaces Paused, Lap 2, and Arrived clearly and keys lap in structuralKey.
        val baseStatus = RouteStatus(
            route.copy(loop = LoopMode.LOOP),
            travelled = 400.0,
            remaining = 600.0,
            lap = 1,
            playing = true,
            finished = false,
        )
        val lap1State = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.ROUTE,
            name = "Bay Walk",
            position = path[0].latLng,
            route = baseStatus,
        )
        val lap2State = lap1State.copy(route = baseStatus.copy(lap = 2))
        val pausedState = lap2State.copy(run = RunState.PAUSED, route = baseStatus.copy(lap = 2, playing = false))
        val arrivedState = lap1State.copy(route = baseStatus.copy(remaining = 0.0, playing = false, finished = true))

        val n1 = MockLocationService.NotificationText.of(lap1State, Units.METRIC, null)
        val n2 = MockLocationService.NotificationText.of(lap2State, Units.METRIC, null)
        val nPaused = MockLocationService.NotificationText.of(pausedState, Units.METRIC, null)
        val nArrived = MockLocationService.NotificationText.of(arrivedState, Units.METRIC, null)

        assertFalse(n1.body.contains("Lap"))
        assertTrue(n2.body.contains("Lap 2 · 600 m left"))
        assertNotEquals(n1.structuralKey, n2.structuralKey)
        assertTrue(nPaused.body.contains("Paused · Lap 2 · 600 m left"))
        assertTrue(nArrived.body.contains("Arrived"))
    }

    @Test
    fun joystickCollapsePositionRestoresEdgeAnchorUnlessDraggedWhileExpanded() {
        // Collapsing without an expanded drag restores the docked MiniDot edge anchor.
        assertEquals(
            980 to 420,
            JoystickOverlay.resolveCollapsePosition(
                expandedX = 460,
                expandedY = 300,
                savedMiniAnchor = 980 to 420,
                draggedWhileExpanded = false,
            ),
        )
        // Dragging while expanded keeps the new user-chosen position on collapse.
        assertEquals(
            240 to 500,
            JoystickOverlay.resolveCollapsePosition(
                expandedX = 240,
                expandedY = 500,
                savedMiniAnchor = 980 to 420,
                draggedWhileExpanded = true,
            ),
        )
        // Missing anchor falls back to current expanded coordinates; expanded estimate reflects preset grid height.
        assertEquals(
            120 to 200,
            JoystickOverlay.resolveCollapsePosition(120, 200, savedMiniAnchor = null, draggedWhileExpanded = false),
        )
        assertEquals(356, JoystickOverlay.estimatedSizePx(collapsed = false, density = 1f).second)
    }

    @Test
    fun stickyRoutineAnchorAndMockActionReceiverAndProviderRollbackHandleRevocationAndStaleIntents() {
        val office = Place("office", "Office", LatLng(43.3183, -1.9812))
        val home = Place("home", "Home", LatLng(43.3200, -1.9850))
        val route = SavedRoute(
            id = "r",
            name = "Commute",
            path = listOf(RoutePoint(43.3183, -1.9812), RoutePoint(43.3200, -1.9850)),
        )
        val routine = Routine(
            id = "rt",
            name = "Workday",
            steps = listOf(Step(place = office, minutes = 60), Step(route = route)),
        )

        // Sticky routine anchor: staying (until != null) prefers step place or route end; mid-transit (until == null) prefers lastPlace or route start.
        assertEquals(office, MockLocationService.stickyRoutineAnchor(RoutineRun(routine, step = 0, until = 999_999L), home))
        assertEquals(home, MockLocationService.stickyRoutineAnchor(RoutineRun(routine, step = 0, until = null), home))
        val routeTransitAnchor = requireNotNull(MockLocationService.stickyRoutineAnchor(RoutineRun(routine, step = 1, until = null), null))
        assertEquals("Commute", routeTransitAnchor.name)
        assertEquals(43.3183, routeTransitAnchor.at.lat, 1e-6)
        val routeStayingAnchor = requireNotNull(MockLocationService.stickyRoutineAnchor(RoutineRun(routine, step = 1, until = 999_999L), home))
        assertEquals("Commute", routeStayingAnchor.name)
        assertEquals(43.3200, routeStayingAnchor.at.lat, 1e-6)
        assertNull(MockLocationService.stickyRoutineAnchor(RoutineRun(routine, step = 5, until = 999_999L), home))
        assertNull(MockLocationService.stickyRoutineAnchor(RoutineRun(Routine(id = "empty"), step = 0, until = null), home))

        // MockActionReceiver handles Stop, Pause (active vs stale), Resume (active, revoked, cold-start, empty), and unknown.
        var stops = 0
        var pauses = 0
        var resumes = 0
        var starts = 0
        var cancels = 0

        assertEquals(
            NotificationActionOutcome.HANDLED,
            MockActionReceiver.dispatchAction(
                action = MockLocationService.ACTION_STOP,
                sessionActive = true,
                hasMockAccess = { true },
                pauseSession = { pauses++ },
                resumeSession = { resumes++ },
                startLast = { starts++; true },
                stopSession = { stops++ },
                cancelNotification = { cancels++ },
            ),
        )
        assertEquals(1, stops)
        assertEquals(1, cancels)

        assertEquals(
            NotificationActionOutcome.DISMISSED_STALE,
            MockActionReceiver.dispatchAction(
                action = MockLocationService.ACTION_PAUSE,
                sessionActive = false,
                hasMockAccess = { true },
                pauseSession = { pauses++ },
                resumeSession = { resumes++ },
                startLast = { starts++; true },
                stopSession = { stops++ },
                cancelNotification = { cancels++ },
            ),
        )
        assertEquals(0, pauses)
        assertEquals(2, cancels)

        assertEquals(
            NotificationActionOutcome.DISMISSED_STALE,
            MockActionReceiver.dispatchAction(
                action = MockLocationService.ACTION_RESUME,
                sessionActive = true,
                hasMockAccess = { false },
                pauseSession = { pauses++ },
                resumeSession = { resumes++ },
                startLast = { starts++; true },
                stopSession = { stops++ },
                cancelNotification = { cancels++ },
            ),
        )
        assertEquals(2, stops)
        assertEquals(0, resumes)
        assertEquals(3, cancels)

        assertEquals(
            NotificationActionOutcome.HANDLED,
            MockActionReceiver.dispatchAction(
                action = MockLocationService.ACTION_RESUME,
                sessionActive = false,
                hasMockAccess = { true },
                pauseSession = { pauses++ },
                resumeSession = { resumes++ },
                startLast = { starts++; true },
                stopSession = { stops++ },
                cancelNotification = { cancels++ },
            ),
        )
        assertEquals(1, starts)
        assertEquals(3, cancels)

        assertEquals(
            NotificationActionOutcome.IGNORED,
            MockActionReceiver.dispatchAction(
                action = "com.example.UNKNOWN",
                sessionActive = false,
                hasMockAccess = { true },
                pauseSession = {},
                resumeSession = {},
                startLast = { false },
                stopSession = {},
                cancelNotification = { cancels++ },
            ),
        )
        assertEquals(3, cancels)

        // MockProviders.runAddProvider rolls back newly added provider if setTestProviderEnabled throws SecurityException,
        // then succeeds cleanly once mock access is re-granted.
        var removed = 0
        var activeMarked = 0
        var threwSecurity = false
        try {
            MockProviders.runAddProvider(
                removeQuietly = { removed++ },
                addProvider = {},
                enableProvider = { throw SecurityException("Mock access revoked") },
                onActive = { activeMarked++ },
            )
        } catch (_: SecurityException) {
            threwSecurity = true
        }
        assertTrue(threwSecurity)
        assertEquals(2, removed) // pre-clean + rollback
        assertEquals(0, activeMarked)

        MockProviders.runAddProvider(
            removeQuietly = { removed++ },
            addProvider = {},
            enableProvider = {},
            onActive = { activeMarked++ },
        )
        assertEquals(1, activeMarked)
    }

    @Test
    fun joystickLayoutSpecAdaptsForLargeFontAndBuildingRetryRecoversOffline() {
        // Normal font keeps the base width and 3 columns for 3/5/6 presets (2 columns for 2/4 presets).
        val normal6 = JoystickOverlay.layoutSpec(presetCount = 6, fontScale = 1.0f)
        assertEquals(JoystickOverlay.WIDTH_DP, normal6.widthDp)
        assertEquals(3, normal6.presetColumns)
        assertTrue(normal6.compactChips)
        val normal4 = JoystickOverlay.layoutSpec(presetCount = 4, fontScale = 1.0f)
        assertEquals(2, normal4.presetColumns)
        assertFalse(normal4.compactChips)

        // Large font (>= 1.35x) widens to 244 dp, caps at 2 stacked columns, and grows estimatedSizePx.
        val large6 = JoystickOverlay.layoutSpec(presetCount = 6, fontScale = 2.0f)
        assertEquals(JoystickOverlay.WIDE_WIDTH_DP, large6.widthDp)
        assertEquals(2, large6.presetColumns)
        assertTrue(large6.compactChips)
        val nanSpec = JoystickOverlay.layoutSpec(presetCount = 6, fontScale = Float.NaN)
        assertEquals(JoystickOverlay.WIDTH_DP, nanSpec.widthDp)

        val (normalW, normalH) = JoystickOverlay.estimatedSizePx(collapsed = false, density = 1f, fontScale = 1.0f)
        val (largeW, largeH) = JoystickOverlay.estimatedSizePx(collapsed = false, density = 1f, fontScale = 2.0f)
        assertTrue("Expected largeW ($largeW) > normalW ($normalW)", largeW > normalW)
        assertTrue("Expected largeH ($largeH) > normalH ($normalH)", largeH > normalH)

        // Building retry schedule ramps 0s -> 15s -> 60s -> 300s and keeps repeating 300s while offline.
        assertEquals(0L, MockLocationService.buildingRetryDelayMs(0))
        assertEquals(15_000L, MockLocationService.buildingRetryDelayMs(1))
        assertEquals(60_000L, MockLocationService.buildingRetryDelayMs(2))
        assertEquals(300_000L, MockLocationService.buildingRetryDelayMs(3))
        assertEquals(300_000L, MockLocationService.buildingRetryDelayMs(50))

        // retryOfflineBuildingLookup re-arms OFFLINE -> SEARCHING bumping token; no-op otherwise.
        val session = MockSession()
        val spot = LatLng(43.3183, -1.9812)
        session.teleport("Plaza", spot, linger = true, lingerConfig = LingerConfig(mode = LingerMode.BUILDING))
        val initialToken = session.buildingLookupToken()
        assertFalse(session.retryOfflineBuildingLookup()) // still SEARCHING
        session.linger(spot, building = null, answered = false, expectedToken = initialToken)
        assertEquals(BuildingLookupState.OFFLINE, session.state.value.buildingLookup)
        assertTrue(session.retryOfflineBuildingLookup())
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        assertNotEquals(initialToken, session.buildingLookupToken())
        // Once paused or answered NOT_FOUND, retryOfflineBuildingLookup is a no-op.
        val token2 = session.buildingLookupToken()
        session.linger(spot, building = null, answered = true, expectedToken = token2)
        assertEquals(BuildingLookupState.NOT_FOUND, session.state.value.buildingLookup)
        assertFalse(session.retryOfflineBuildingLookup())
    }

    @Test
    fun altitudeSmoothingResistsNaNProviderInstallRollsBackOnRevocationAndWakeLockCoversCruise() {
        // smoothAltitude ignores NaN/Infinity targets, recovers from non-finite current, snaps >200m, and smooths climbs.
        assertEquals(100.0, requireNotNull(MockLocationService.smoothAltitude(null, 100.0, 1.0)), 1e-6)
        assertEquals(100.0, requireNotNull(MockLocationService.smoothAltitude(100.0, Double.NaN, 1.0)), 1e-6)
        assertEquals(100.0, requireNotNull(MockLocationService.smoothAltitude(100.0, Double.POSITIVE_INFINITY, 1.0)), 1e-6)
        assertNull(MockLocationService.smoothAltitude(null, Double.NaN, 1.0))
        assertEquals(150.0, requireNotNull(MockLocationService.smoothAltitude(Double.NaN, 150.0, 1.0)), 1e-6)
        assertEquals(400.0, requireNotNull(MockLocationService.smoothAltitude(100.0, 400.0, 1.0)), 1e-6)
        assertEquals(110.0, requireNotNull(MockLocationService.smoothAltitude(100.0, 120.0, 1.0)), 1e-6)
        assertEquals(100.0, requireNotNull(MockLocationService.smoothAltitude(100.0, 120.0, Double.NaN)), 1e-6)

        // shouldHoldCpuAwake covers cruise lock, active route, moving speed, and pending linger lookup, but not idle pin.
        assertTrue(MockLocationService.shouldHoldCpuAwake(speedMps = 1.4, routePlaying = false, lingerPending = false, cruiseRunning = false))
        assertTrue(MockLocationService.shouldHoldCpuAwake(speedMps = 0.0, routePlaying = true, lingerPending = false, cruiseRunning = false))
        assertTrue(MockLocationService.shouldHoldCpuAwake(speedMps = 0.0, routePlaying = false, lingerPending = true, cruiseRunning = false))
        assertTrue(MockLocationService.shouldHoldCpuAwake(speedMps = 0.0, routePlaying = false, lingerPending = false, cruiseRunning = true))
        assertFalse(MockLocationService.shouldHoldCpuAwake(speedMps = 0.0, routePlaying = false, lingerPending = false, cruiseRunning = false))
        assertFalse(MockLocationService.shouldHoldCpuAwake(speedMps = Double.NaN, routePlaying = false, lingerPending = false, cruiseRunning = false))

        // runInstallProviders rolls back already-installed providers atomically if mid-install SecurityException occurs,
        // tolerates OEM RuntimeException on a single provider (fused), and recovers cleanly on re-grant.
        val installed = mutableSetOf<String>()
        var rollbacks = 0
        var revoked = false
        try {
            MockProviders.runInstallProviders(
                candidates = listOf("gps", "network", "fused"),
                addProvider = { p ->
                    if (p == "network") throw SecurityException("Revoked mid-install")
                    installed += p
                },
                rollbackAll = {
                    rollbacks++
                    installed.clear()
                },
            )
        } catch (_: SecurityException) {
            revoked = true
        }
        assertTrue(revoked)
        assertEquals(1, rollbacks)
        assertTrue(installed.isEmpty())

        // After re-grant, an OEM rejecting only "fused" still keeps "gps" and "network" active.
        val count = MockProviders.runInstallProviders(
            candidates = listOf("gps", "network", "fused"),
            addProvider = { p ->
                if (p == "fused") throw IllegalArgumentException("Fused not mockable")
                installed += p
            },
            rollbackAll = { rollbacks++ },
        )
        assertEquals(2, count)
        assertEquals(setOf("gps", "network"), installed)
        assertEquals(1, rollbacks)
    }

    @Test
    fun tilePresentationMapsActivePausedReadyAndEmptyStatesForApi28Through30Plus() {
        val activeRoute = PinpointTileService.TilePresentation.of(
            active = true,
            paused = false,
            name = "Bay Walk",
            mode = "Route",
        )
        assertTrue(activeRoute.active)
        assertEquals("Pinpoint", activeRoute.labelApi29)
        assertEquals("Bay Walk", activeRoute.subtitleApi29)
        assertEquals("Bay Walk", activeRoute.labelLegacy)
        assertEquals("On, Route", activeRoute.stateDescription)

        val paused = PinpointTileService.TilePresentation.of(
            active = true,
            paused = true,
            name = "Office",
            mode = "Pin",
        )
        assertTrue(paused.active)
        assertEquals("Paused · Office", paused.subtitleApi29)
        assertEquals("Paused · Office", paused.labelLegacy)
        assertEquals("Paused, Office", paused.stateDescription)

        val ready = PinpointTileService.TilePresentation.of(
            active = false,
            paused = false,
            name = "Home",
            mode = "Off",
        )
        assertFalse(ready.active)
        assertEquals("Home", ready.subtitleApi29)
        assertEquals("Home", ready.labelLegacy)
        assertEquals("Off", ready.stateDescription)

        val empty = PinpointTileService.TilePresentation.of(
            active = false,
            paused = false,
            name = "   ",
            mode = "Off",
        )
        assertFalse(empty.active)
        assertEquals("Choose a place", empty.subtitleApi29)
        assertEquals("Pinpoint", empty.labelLegacy)
        assertEquals("Off", empty.stateDescription)
    }

    @Test
    fun fixMetadataPlausibilityMslAltitudeMonotonicClockAndTrimMemoryBehaveConsistently() {
        val spot = LatLng(43.3183, -1.9812)

        // 1. 3D MSL + WGS84 fix: accuracy/verticalAccuracy clamps, bearing 360 wrap, speed/bearing accuracy bands.
        val driving = MockProviders.computeFixMetadata(
            OutgoingFix(
                position = spot,
                accuracyM = 5.0,
                altitudeM = 148.5,
                bearing = 360.0,
                speedMps = 20.0,
                indoors = false,
                hasBearing = true,
                mslAltitudeM = 100.0,
            ),
        )
        assertEquals(5.0f, driving.accuracyM, 1e-4f)
        assertEquals(148.5, requireNotNull(driving.altitudeM), 1e-6)
        assertEquals(100.0, requireNotNull(driving.mslAltitudeM), 1e-6)
        assertEquals(7.0f, requireNotNull(driving.verticalAccuracyM), 1e-4f)
        assertEquals(7.0f, requireNotNull(driving.mslAltitudeAccuracyM), 1e-4f)
        assertEquals(0.0f, driving.bearingDeg, 1e-4f)
        assertEquals(5.0f, driving.bearingAccuracyDeg, 1e-4f)
        assertTrue(driving.hasBearing)

        val walking = MockProviders.computeFixMetadata(
            OutgoingFix(spot, accuracyM = 0.2, altitudeM = 50.0, bearing = -45.0, speedMps = 1.4, indoors = false, hasBearing = true, mslAltitudeM = Double.NaN),
        )
        assertEquals(1.0f, walking.accuracyM, 1e-4f)
        assertEquals(1.5f, requireNotNull(walking.verticalAccuracyM), 1e-4f)
        assertNull(walking.mslAltitudeM)
        assertNull(walking.mslAltitudeAccuracyM)
        assertEquals(315.0f, walking.bearingDeg, 1e-4f)
        assertEquals(18.0f, walking.bearingAccuracyDeg, 1e-4f)

        val stationaryIndoor = MockProviders.computeFixMetadata(
            OutgoingFix(spot, accuracyM = 250.0, altitudeM = 50.0, bearing = 90.0, speedMps = 0.0, indoors = true, hasBearing = false, mslAltitudeM = 10.0),
        )
        assertEquals(100.0f, stationaryIndoor.accuracyM, 1e-4f)
        assertEquals(150.0f, requireNotNull(stationaryIndoor.verticalAccuracyM), 1e-4f)
        assertFalse(stationaryIndoor.hasBearing)
        assertEquals(0.0f, stationaryIndoor.speedMps, 1e-4f)
        assertTrue(stationaryIndoor.speedAccuracyMps > 0.15f)
        assertTrue(walking.speedAccuracyMps < driving.speedAccuracyMps)

        // Orphan MSL without WGS84 altitude must not be emitted.
        val noAlt = MockProviders.computeFixMetadata(
            OutgoingFix(spot, accuracyM = 5.0, altitudeM = null, bearing = 0.0, speedMps = 0.0, hasBearing = false, mslAltitudeM = 40.0),
        )
        assertNull(noAlt.altitudeM)
        assertNull(noAlt.mslAltitudeM)
        assertNull(noAlt.mslAltitudeAccuracyM)

        // 2. shouldReportBearing: active motion & playing-route brief halts report bearing; paused/arrived/stationary drop it.
        assertTrue(MockLocationService.shouldReportBearing(1.4, MoveMode.JOYSTICK, routePlaying = false))
        assertTrue(MockLocationService.shouldReportBearing(0.8, MoveMode.LINGER, routePlaying = false))
        assertTrue(MockLocationService.shouldReportBearing(0.0, MoveMode.ROUTE, routePlaying = true))
        assertFalse(MockLocationService.shouldReportBearing(0.0, MoveMode.ROUTE, routePlaying = false))
        assertFalse(MockLocationService.shouldReportBearing(0.0, MoveMode.PINNED, routePlaying = false))
        assertFalse(MockLocationService.shouldReportBearing(Double.NaN, MoveMode.PINNED, routePlaying = false))

        // 3. applyVerticalJitter keeps WGS84 - MSL == geoidOffset exact under jitter.
        val sample = MockLocationService.AltitudeSample(ellipsoidalM = 148.5, mslM = 100.0)
        val (jitEllip, jitMsl) = MockLocationService.applyVerticalJitter(sample, jitterEnabled = true) { it + 0.65 }
        assertEquals(149.15, requireNotNull(jitEllip), 1e-6)
        assertEquals(100.65, requireNotNull(jitMsl), 1e-6)
        assertEquals(48.5, requireNotNull(jitEllip) - requireNotNull(jitMsl), 1e-6)

        val (rawEllip, rawMsl) = MockLocationService.applyVerticalJitter(
            MockLocationService.AltitudeSample(ellipsoidalM = 80.0, mslM = null),
            jitterEnabled = true,
        ) { it + 1.0 }
        assertEquals(81.0, requireNotNull(rawEllip), 1e-6)
        assertNull(rawMsl)
        assertEquals(null to null, MockLocationService.applyVerticalJitter(null, jitterEnabled = true) { it })

        // 4. Process-wide MonotonicClock stays strictly monotonic across backward NTP & repeated elapsed nanos.
        val clock = MockProviders.MonotonicClock()
        val (t1, e1) = clock.next(rawTimeMs = 1_700_000_000_000L, rawElapsedNanos = 5_000_000_000L)
        val (t2, e2) = clock.next(rawTimeMs = 1_699_999_990_000L, rawElapsedNanos = 5_000_000_000L)
        val (t3, e3) = clock.next(rawTimeMs = 1_700_000_001_000L, rawElapsedNanos = 4_999_000_000L)
        assertEquals(t1, t2)
        assertEquals(e1 + 1L, e2)
        assertEquals(1_700_000_001_000L, t3)
        assertEquals(e2 + 1L, e3)

        // 5. MockSession.startRoute immediately refreshes frame-0 bearing & speedMps after a prior session.
        val session = MockSession()
        val northRoute = SavedRoute("n", "North", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.01, 0.0)), speedKmh = 36.0)
        val eastRoute = SavedRoute("e", "East", path = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.01)), speedKmh = 5.4)
        session.startRoute(northRoute)
        assertEquals(0.0, session.state.value.bearing, 1.0)
        assertEquals(10.0, session.state.value.speedMps, 0.1)
        session.startRoute(eastRoute)
        assertEquals(90.0, session.state.value.bearing, 1.0)
        assertEquals(1.5, session.state.value.speedMps, 0.1)

        // 6. PinpointApp.trimActionForLevel clears UI tiles at UI_HIDDEN and tiles+elevation at BACKGROUND+.
        assertEquals(PinpointApp.TrimAction.NONE, PinpointApp.trimActionForLevel(0))
        assertEquals(PinpointApp.TrimAction.NONE, PinpointApp.trimActionForLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN - 1))
        assertEquals(PinpointApp.TrimAction.TILES_ONLY, PinpointApp.trimActionForLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(PinpointApp.TrimAction.TILES_AND_ELEVATION, PinpointApp.trimActionForLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertEquals(PinpointApp.TrimAction.TILES_AND_ELEVATION, PinpointApp.trimActionForLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND + 40))
    }

    @Test
    fun joystickOverlayReclampsMiniAnchorAcrossRotationFoldSplitScreenAndTracksNightMode() {
        // Null anchor stays null.
        assertNull(JoystickOverlay.reclampMiniAnchor(null, density = 3f, 0, 100, 1080, 2300))

        // 1. Portrait right-edge docked anchor (1080x2400 @ 3x -> miniDot = 180x180).
        val portraitAnchor = 900 to 1900
        // 2. Rotate to landscape (2400x1080, safe top=72, bottom=1008): y=1900 clamps inside 1008 - 180 = 828.
        val landscapeAnchor = requireNotNull(
            JoystickOverlay.reclampMiniAnchor(portraitAnchor, density = 3f, boundsLeft = 96, boundsTop = 72, boundsRight = 2304, boundsBottom = 1008),
        )
        assertEquals(900, landscapeAnchor.first)
        assertEquals(828, landscapeAnchor.second)

        // 3. Fold to narrow cover screen (720x1600, safe 0..720 x 72..1520): x=900 clamps to 720 - 180 = 540.
        val coverAnchor = requireNotNull(
            JoystickOverlay.reclampMiniAnchor(landscapeAnchor, density = 3f, boundsLeft = 0, boundsTop = 72, boundsRight = 720, boundsBottom = 1520),
        )
        assertEquals(540, coverAnchor.first)
        assertEquals(828, coverAnchor.second)

        // 4. Split-screen compact pane (360x480 @ 2x -> miniDot = 120x120): clamps cleanly inside both axes.
        val splitAnchor = requireNotNull(
            JoystickOverlay.reclampMiniAnchor(coverAnchor, density = 2f, boundsLeft = 0, boundsTop = 40, boundsRight = 360, boundsBottom = 480),
        )
        assertEquals(240, splitAnchor.first)
        assertEquals(360, splitAnchor.second)

        // Collapsed estimatedSizePx stays compact even at 2.0x font scale, while expanded scales cleanly.
        assertEquals(180 to 180, JoystickOverlay.estimatedSizePx(collapsed = true, density = 3f, fontScale = 2.0f))
        val (expW, expH) = JoystickOverlay.estimatedSizePx(collapsed = false, density = 2f, fontScale = 2.0f)
        assertTrue(expW >= 500 && expH >= 800)

        // Night mode detection handles dark, light, and undefined masks.
        assertTrue(JoystickOverlay.isNightMode(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES }))
        assertFalse(JoystickOverlay.isNightMode(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_NO }))
        assertFalse(JoystickOverlay.isNightMode(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_UNDEFINED }))
    }

    @Test
    fun mockSessionRejectsInvalidCoordsSnapsLeadingInvalidRouteAndStepsTenThousandPointsFast() {
        val session = MockSession()

        // 1. Invalid coordinates in teleport() must NOT activate the session.
        session.teleport("Bad NaN", LatLng(Double.NaN, 0.0))
        assertEquals(RunState.IDLE, session.state.value.run)
        session.teleport("Bad Range", LatLng(95.0, 200.0))
        assertEquals(RunState.IDLE, session.state.value.run)

        // 2. All-invalid route path must NOT activate the session.
        val allInvalid = SavedRoute(
            id = "bad",
            name = "Broken",
            path = listOf(RoutePoint(Double.NaN, 0.0), RoutePoint(91.0, 0.0)),
        )
        session.startRoute(allInvalid)
        assertEquals(RunState.IDLE, session.state.value.run)

        // 3. Leading invalid point followed by valid points snaps position to the first valid point.
        val leadingBad = SavedRoute(
            id = "mixed",
            name = "Mixed",
            path = listOf(
                RoutePoint(Double.NaN, 0.0),
                RoutePoint(43.3183, -1.9812),
                RoutePoint(43.3220, -1.9700),
            ),
            speedKmh = 18.0,
        )
        session.startRoute(leadingBad)
        assertEquals(RunState.RUNNING, session.state.value.run)
        val startPos = requireNotNull(session.state.value.position)
        assertTrue(Geo.isValid(startPos.lat, startPos.lng))
        assertEquals(43.3183, startPos.lat, 1e-6)
        assertEquals(-1.9812, startPos.lng, 1e-6)

        // 4. 10,000-point route initializes and steps 200 ticks smoothly in linear/log time.
        val bigPath = List(10_000) { i -> RoutePoint(43.30 + i * 0.00002, -1.98 + i * 0.00001) }
        val bigRoute = SavedRoute(id = "big", name = "Marathon", path = bigPath, speedKmh = 36.0)
        val startNs = System.nanoTime()
        session.startRoute(bigRoute)
        assertEquals(RunState.RUNNING, session.state.value.run)
        repeat(200) {
            val fix = requireNotNull(session.tick(0.2))
            assertTrue(Geo.isValid(fix.position.lat, fix.position.lng))
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Expected 10k-point route start + 200 ticks < 1500 ms, took ${elapsedMs}ms", elapsedMs < 1_500L)
        assertTrue(requireNotNull(session.state.value.route).travelled > 350.0)
    }

    @Test
    fun terrainIsLookedUpOnceARouteWithItsOwnElevationEnds() {
        val alongTheRoute = MockLocationService.Ground(height = null, geoidOffset = 50.0)
        assertTrue(alongTheRoute.covers(needTerrain = false))
        assertFalse(alongTheRoute.covers(needTerrain = true))
        assertTrue(MockLocationService.Ground(height = 0.0, geoidOffset = 50.0).covers(needTerrain = true))
        val end = LatLng(40.0, -3.0)
        assertTrue(
            MockLocationService.shouldLookupAltitude(end, end, hasGround = alongTheRoute.covers(true), needTerrain = true, jumped = false),
        )
    }

    @Test
    fun updateLingerWhilePausedKeepsZeroSpeedAndDefersBuildingLookupUntilResume() {
        val session = MockSession()
        val spot = LatLng(43.3183, -1.9812)
        session.teleport("Plaza", spot, linger = true, lingerConfig = LingerConfig(LingerMode.AREA, 150.0, LingerPace.NATURAL))
        session.pause()
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertEquals(0.0, session.state.value.speedMps, 1e-9)

        // Adjusting area radius/pace while paused keeps speedMps == 0.0.
        session.updateLinger(LingerConfig(LingerMode.AREA, 300.0, LingerPace.ACTIVE))
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertEquals(0.0, session.state.value.speedMps, 1e-9)
        assertEquals(300.0, requireNotNull(session.state.value.lingerRadiusM), 1e-6)
        assertEquals(BuildingLookupState.IDLE, session.state.value.buildingLookup)

        // Switching to uncached Building mode while paused keeps speedMps == 0.0 and IDLE lookup (not stuck SEARCHING).
        session.updateLinger(LingerConfig(LingerMode.BUILDING, 300.0, LingerPace.NATURAL))
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertEquals(0.0, session.state.value.speedMps, 1e-9)
        assertEquals(spot, session.state.value.lingerAt)
        assertEquals(BuildingLookupState.IDLE, session.state.value.buildingLookup)

        // Resuming starts the deferred Building lookup cleanly.
        session.resume()
        assertEquals(RunState.RUNNING, session.state.value.run)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
    }

    @Test
    fun pauseResumeAndResumeRouteDuringJoystickOverRouteAndStopClearsCachedBuilding() {
        val session = MockSession()
        val route = SavedRoute(
            id = "jr",
            name = "Drive",
            path = listOf(RoutePoint(43.3183, -1.9812), RoutePoint(43.3283, -1.9812)),
            speedKmh = 36.0,
        )
        session.startRoute(route)
        session.tick(5.0)
        val routePos = requireNotNull(session.state.value.position)
        val routeTravelled = requireNotNull(session.state.value.route).travelled

        // Take over with joystick cruise and drift > 20m away from route.
        session.showJoystick(true)
        session.setJoystickSpeed(36.0)
        session.stick(0.0, 1.0, held = true)
        session.setCruise(true)
        session.tick(3.0)
        val driftedPos = requireNotNull(session.state.value.position)
        assertTrue(Geo.distance(routePos, driftedPos) > 20.0)

        // Pause freezes joystick without injecting or holding cruise.
        session.pause()
        assertEquals(RunState.PAUSED, session.state.value.run)
        assertEquals(MoveMode.JOYSTICK, session.state.value.mode)
        assertFalse(session.state.value.injecting)
        assertNull(session.tick(1.0))
        assertFalse(session.state.value.joystick.cruise)
        assertEquals(0.0, session.state.value.speedMps, 0.0)

        // Resume stays in joystick mode at driftedPos (does not snap back to route or auto-cruise).
        session.resume()
        assertEquals(RunState.RUNNING, session.state.value.run)
        assertEquals(MoveMode.JOYSTICK, session.state.value.mode)
        assertTrue(session.state.value.injecting)
        assertFalse(session.state.value.joystick.cruise)
        assertFalse(requireNotNull(session.state.value.route).playing)
        assertEquals(driftedPos, session.state.value.position)

        // Pause -> resumeRoute snaps back onto route and resumes advancing.
        session.pause()
        session.resumeRoute()
        assertEquals(RunState.RUNNING, session.state.value.run)
        assertEquals(MoveMode.ROUTE, session.state.value.mode)
        assertTrue(session.state.value.injecting)
        assertTrue(requireNotNull(session.state.value.route).playing)
        assertTrue(Geo.distance(routePos, requireNotNull(session.state.value.position)) < 0.5)
        session.tick(1.0)
        assertTrue(requireNotNull(session.state.value.route).travelled > routeTravelled)

        // cachedBuilding is reused across teleports at same anchor, but cleared by stop() and startRoute().
        val anchor = LatLng(43.3183, -1.9812)
        val office = Building(
            name = "Office",
            outline = listOf(
                LatLng(43.3182, -1.9813),
                LatLng(43.3182, -1.9811),
                LatLng(43.3184, -1.9811),
                LatLng(43.3184, -1.9813),
            ),
        )
        val cfg = LingerConfig(LingerMode.BUILDING)
        session.teleport("Office", anchor, linger = true, lingerConfig = cfg)
        session.linger(anchor, office, answered = true)
        session.teleport("Office", anchor, linger = true, lingerConfig = cfg)
        assertEquals(BuildingLookupState.FOUND, session.state.value.buildingLookup)
        assertEquals(office, session.state.value.building)
        assertNull(session.state.value.lingerAt)

        session.stop()
        session.teleport("Office", anchor, linger = true, lingerConfig = cfg)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        assertNull(session.state.value.building)
        assertEquals(anchor, session.state.value.lingerAt)

        session.linger(anchor, office, answered = true)
        session.startRoute(route)
        session.teleport("Office", anchor, linger = true, lingerConfig = cfg)
        assertEquals(BuildingLookupState.SEARCHING, session.state.value.buildingLookup)
        assertNull(session.state.value.building)
    }

    @Test
    fun shouldCancelAltitudeLookupCancelsSleepingTerrainBackoffWhenElevatedRouteNoLongerNeedsTerrain() {
        val spot = LatLng(43.3183, -1.9812)
        // Terrain lookup in flight/backoff when route already supplies elevation -> cancel immediately.
        assertTrue(
            MockLocationService.shouldCancelAltitudeLookup(
                lookupAt = spot,
                position = spot,
                needTerrain = false,
                hasGround = false,
                lookupNeedsTerrain = true,
            ),
        )
        // Non-terrain lookup at same spot when terrain is not needed -> keep running.
        assertFalse(
            MockLocationService.shouldCancelAltitudeLookup(
                lookupAt = spot,
                position = spot,
                needTerrain = false,
                hasGround = false,
                lookupNeedsTerrain = false,
            ),
        )
        // Terrain lookup still needed at same spot -> keep running.
        assertFalse(
            MockLocationService.shouldCancelAltitudeLookup(
                lookupAt = spot,
                position = spot,
                needTerrain = true,
                hasGround = false,
                lookupNeedsTerrain = true,
            ),
        )
    }
}
