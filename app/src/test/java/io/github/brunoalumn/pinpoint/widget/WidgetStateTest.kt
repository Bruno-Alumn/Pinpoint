package io.github.brunoalumn.pinpoint.widget

import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.Prefs
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.JoystickState
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RouteStatus
import io.github.brunoalumn.pinpoint.mock.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetStateTest {
    private val donostia = LatLng(43.3183, -1.9812)
    private val bilbao = LatLng(43.2630, -2.9350)
    private val tokyo = LatLng(35.6762, 139.6503)
    private val nyc = LatLng(40.7128, -74.0060)
    private val london = LatLng(51.5072, -0.1276)

    private val sampleFavorites = listOf(
        Place("f1", "Home", donostia, tags = listOf("Home", "Personal")),
        Place("f2", "Office", bilbao, tags = listOf("Work")),
        Place("f3", "Tokyo Station", tokyo, tags = listOf("Travel")),
        Place("f4", "Central Park", nyc),
        Place("f5", "Big Ben", london, tags = listOf("Travel")),
    )

    @Test
    fun `idle with no last place and no favorites shows EMPTY and opens app`() {
        val snap = WidgetState.snapshot(MockState(), Prefs(), emptyList())
        assertEquals(WidgetStatus.EMPTY, snap.status)
        assertEquals("OFF", snap.badgeLabel)
        assertEquals("Pinpoint", snap.title)
        assertEquals(WidgetPrimaryAction.OpenApp, snap.primaryAction)
        assertFalse(snap.showStop)
        assertNull(snap.routeProgress)
        assertTrue(snap.favorites.isEmpty())
        assertFalse(snap.hasMoreFavorites)
    }

    @Test
    fun `idle with last place shows READY and teleports to last place`() {
        val prefs = Prefs(lastPlace = Place("last", "San Sebastian", donostia), lastLinger = false)
        val snap = WidgetState.snapshot(MockState(), prefs, sampleFavorites)
        assertEquals(WidgetStatus.READY, snap.status)
        assertEquals("READY", snap.badgeLabel)
        assertEquals("San Sebastian", snap.title)
        assertEquals("Last place · Ready", snap.subtitle)
        assertEquals(WidgetPrimaryAction.TeleportLast, snap.primaryAction)
        assertFalse(snap.showStop)
        assertEquals(4, snap.favorites.size)
        assertTrue(snap.hasMoreFavorites)
        assertEquals("Home", snap.favorites[0].tag)
        assertTrue(snap.favorites.none { it.active })
    }

    @Test
    fun `idle with last place linger surfaces linger subtitle`() {
        val prefs = Prefs(lastPlace = Place("last", "Cafe", donostia), lastLinger = true)
        val snap = WidgetState.snapshot(MockState(), prefs, emptyList())
        assertEquals("Last place · Linger", snap.subtitle)
    }

    @Test
    fun `idle with no last place falls back to first favorite`() {
        val snap = WidgetState.snapshot(MockState(), Prefs(), sampleFavorites)
        assertEquals(WidgetStatus.READY, snap.status)
        assertEquals("Home", snap.title)
        assertEquals("Home · Ready", snap.subtitle)
        assertEquals(WidgetPrimaryAction.TeleportFavorite("f1"), snap.primaryAction)
    }

    @Test
    fun `running pin shows ACTIVE with Pause and Stop and highlights matching favorite`() {
        val state = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.PINNED,
            name = "Home",
            position = LatLng(donostia.lat + 0.00005, donostia.lng), // ~5.5 m away
            origin = donostia,
        )
        val snap = WidgetState.snapshot(state, Prefs(), sampleFavorites)
        assertEquals(WidgetStatus.ACTIVE, snap.status)
        assertEquals("LIVE", snap.badgeLabel)
        assertEquals("Home", snap.title)
        assertEquals("Pinned", snap.subtitle)
        assertEquals(WidgetPrimaryAction.Pause, snap.primaryAction)
        assertTrue(snap.showStop)
        assertNull(snap.routeProgress)
        assertTrue(snap.favorites[0].active)
        assertFalse(snap.favorites[1].active)
    }

    @Test
    fun `paused pin shows PAUSED with Resume and Stop and real GPS notice`() {
        val state = MockState(
            run = RunState.PAUSED,
            mode = MoveMode.PINNED,
            name = "Office",
            position = bilbao,
            origin = bilbao,
        )
        val snap = WidgetState.snapshot(state, Prefs(), sampleFavorites)
        assertEquals(WidgetStatus.PAUSED, snap.status)
        assertEquals("PAUSED", snap.badgeLabel)
        assertEquals("Paused · Real GPS active", snap.subtitle)
        assertEquals(WidgetPrimaryAction.Resume, snap.primaryAction)
        assertTrue(snap.showStop)
        assertTrue(snap.favorites[1].active)
    }

    @Test
    fun `active route computes progress percent and formats remaining distance in metric and imperial`() {
        val route = SavedRoute(
            id = "r1",
            name = "Morning Commute",
            path = listOf(RoutePoint(donostia.lat, donostia.lng), RoutePoint(bilbao.lat, bilbao.lng)),
            speedKmh = 40.0,
        )
        val state = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.ROUTE,
            name = "Morning Commute",
            position = donostia,
            route = RouteStatus(
                route = route,
                travelled = 1500.0,
                remaining = 2500.0,
                lap = 1,
                playing = true,
                finished = false,
                activity = "Driving",
            ),
        )
        val metric = WidgetState.snapshot(state, Prefs(settings = Settings(units = Units.METRIC)), emptyList())
        assertEquals(38, metric.routeProgress)
        assertEquals("Driving · 38% · ${io.github.brunoalumn.pinpoint.ui.Format.distance(2500.0, Units.METRIC)} left", metric.subtitle)

        val imperial = WidgetState.snapshot(state, Prefs(settings = Settings(units = Units.IMPERIAL)), emptyList())
        assertEquals(38, imperial.routeProgress)
        assertTrue(imperial.subtitle.contains("mi left"))
    }

    @Test
    fun `paused and finished routes report clean progress and subtitles`() {
        val route = SavedRoute(
            id = "r1",
            name = "Walk",
            path = listOf(RoutePoint(donostia.lat, donostia.lng), RoutePoint(bilbao.lat, bilbao.lng)),
            speedKmh = 5.0,
        )
        val pausedState = MockState(
            run = RunState.PAUSED,
            mode = MoveMode.ROUTE,
            name = "Walk",
            route = RouteStatus(route, travelled = 500.0, remaining = 500.0, lap = 1, playing = false, finished = false),
        )
        val pausedSnap = WidgetState.snapshot(pausedState, Prefs(), emptyList())
        assertEquals(50, pausedSnap.routeProgress)
        assertEquals("Paused · 50%", pausedSnap.subtitle)

        val finishedState = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.ROUTE,
            name = "Walk",
            route = RouteStatus(route, travelled = 1000.0, remaining = 0.0, lap = 1, playing = false, finished = true),
        )
        val finishedSnap = WidgetState.snapshot(finishedState, Prefs(), emptyList())
        assertEquals(100, finishedSnap.routeProgress)
        assertEquals("Arrived", finishedSnap.subtitle)
    }

    @Test
    fun `linger and joystick and routine modes produce clear subtitles`() {
        val inside = Building(listOf(donostia, bilbao, tokyo), "Office HQ")
        val lingerInside = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.LINGER,
            name = "Office HQ",
            position = LatLng(donostia.lat + 0.0005, donostia.lng),
            origin = donostia,
            building = inside,
        )
        val lingerSnap = WidgetState.snapshot(lingerInside, Prefs(), sampleFavorites)
        assertEquals("Lingering inside", lingerSnap.subtitle)
        // Linger matches against origin so wandering inside a building keeps the favorite highlighted.
        assertTrue(lingerSnap.favorites[0].active)

        val joystickCruise = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.JOYSTICK,
            name = "Downtown",
            position = tokyo,
            joystick = JoystickState(visible = true, speedKmh = 20.0, cruise = true),
        )
        val joySnap = WidgetState.snapshot(joystickCruise, Prefs(), emptyList())
        assertEquals("Cruise · 20 km/h", joySnap.subtitle)

        val joystickFine = joystickCruise.copy(joystick = JoystickState(visible = true, speedKmh = 9.5, cruise = false))
        val fineSnap = WidgetState.snapshot(joystickFine, Prefs(), emptyList())
        assertEquals("Joystick · 9.5 km/h", fineSnap.subtitle)
        assertNotEquals(
            WidgetState.syncKey(joystickFine, Prefs(), emptyList()),
            WidgetState.syncKey(joystickFine.copy(joystick = JoystickState(visible = true, speedKmh = 10.0)), Prefs(), emptyList()),
        )

        val routineSnap = WidgetState.snapshot(lingerInside, Prefs(), emptyList(), routineStatus = "Workday · Step 2/4")
        assertEquals("Workday · Step 2/4", routineSnap.subtitle)
    }

    @Test
    fun `non-finite route numbers never produce NaN`() {
        val route = SavedRoute("r", "Test", path = listOf(RoutePoint(donostia.lat, donostia.lng), RoutePoint(bilbao.lat, bilbao.lng)))
        val broken = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.ROUTE,
            name = "Test",
            route = RouteStatus(route, travelled = Double.NaN, remaining = Double.POSITIVE_INFINITY, lap = 1, playing = true, finished = false),
        )
        val snap = WidgetState.snapshot(broken, Prefs(), emptyList())
        assertEquals(0, snap.routeProgress)
        assertFalse(snap.subtitle.contains("NaN"))
    }

    @Test
    fun `resolveSizeDp uses portrait maxHeight and landscape minHeight`() {
        assertEquals(360 to 210, WidgetState.resolveSizeDp(minWidthDp = 360, minHeightDp = 128, maxWidthDp = 420, maxHeightDp = 210, landscape = false))
        assertEquals(420 to 128, WidgetState.resolveSizeDp(minWidthDp = 360, minHeightDp = 128, maxWidthDp = 420, maxHeightDp = 210, landscape = true))
        assertEquals(280 to 120, WidgetState.resolveSizeDp(0, 0, 0, 0, landscape = false))
    }

    @Test
    fun `layoutMode and visibleFavoriteCount adapt across compact medium and tall sizes`() {
        assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(180, 72))
        assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(320, 96))
        assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(160, 140))
        assertEquals(0, WidgetState.visibleFavoriteCount(320, 96))

        assertEquals(WidgetLayoutMode.MEDIUM, WidgetState.layoutMode(250, 120))
        assertEquals(2, WidgetState.visibleFavoriteCount(250, 120))
        assertEquals(3, WidgetState.visibleFavoriteCount(310, 120))

        assertEquals(WidgetLayoutMode.TALL, WidgetState.layoutMode(280, 180))
        assertEquals(4, WidgetState.visibleFavoriteCount(280, 180))
    }

    @Test
    fun `syncKey ignores high-frequency GPS jitter ticks but detects meaningful changes`() {
        val base = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.PINNED,
            name = "Home",
            position = donostia,
            bearing = 12.0,
            speedMps = 0.0,
            origin = donostia,
        )
        val jittered = base.copy(
            position = LatLng(donostia.lat + 0.00001, donostia.lng - 0.00001),
            bearing = 87.0,
            speedMps = 0.2,
        )
        val k1 = WidgetState.syncKey(base, Prefs(), sampleFavorites)
        val k2 = WidgetState.syncKey(jittered, Prefs(), sampleFavorites)
        assertEquals(k1, k2)

        val paused = base.copy(run = RunState.PAUSED)
        val k3 = WidgetState.syncKey(paused, Prefs(), sampleFavorites)
        assertNotEquals(k1, k3)

        val imperial = WidgetState.syncKey(base, Prefs(settings = Settings(units = Units.IMPERIAL)), sampleFavorites)
        assertNotEquals(k1, imperial)

        val joy = base.copy(mode = MoveMode.JOYSTICK, joystick = JoystickState(visible = true, speedKmh = 10.0, cruise = false))
        val joyCruise = joy.copy(joystick = joy.joystick.copy(cruise = true))
        assertNotEquals(
            WidgetState.syncKey(joy, Prefs(), sampleFavorites),
            WidgetState.syncKey(joyCruise, Prefs(), sampleFavorites),
        )

        val area100 = base.copy(mode = MoveMode.LINGER, lingerRadiusM = 100.0)
        val area250 = base.copy(mode = MoveMode.LINGER, lingerRadiusM = 250.0)
        assertEquals("Wandering area · 100 m", WidgetState.snapshot(area100, Prefs(), sampleFavorites).subtitle)
        assertEquals("Wandering area · 250 m", WidgetState.snapshot(area250, Prefs(), sampleFavorites).subtitle)
        assertNotEquals(
            WidgetState.syncKey(area100, Prefs(), sampleFavorites),
            WidgetState.syncKey(area250, Prefs(), sampleFavorites),
        )
    }
}
