package io.github.brunoalumn.pinpoint.widget

import io.github.brunoalumn.pinpoint.core.Building
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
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
    fun `layoutMode and favoriteSlots adapt across compact medium and tall sizes`() {
        assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(180, 72))
        assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(320, 96))
        assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(160, 140))
        assertEquals(0, WidgetState.favoriteSlots(320, WidgetState.layoutMode(320, 96)).size)

        assertEquals(WidgetLayoutMode.MEDIUM, WidgetState.layoutMode(250, 120))
        assertEquals(2, WidgetState.favoriteSlots(250, WidgetState.layoutMode(250, 120)).size)
        assertEquals(3, WidgetState.favoriteSlots(310, WidgetState.layoutMode(310, 120)).size)

        assertEquals(WidgetLayoutMode.TALL, WidgetState.layoutMode(280, 190))
        assertEquals(4, WidgetState.favoriteSlots(280, WidgetState.layoutMode(280, 190)).size)
    }

    @Test
    fun `a layout is only used where its rows fit`() {
        // A second row of favorites would be cut to half its height here.
        assertEquals(WidgetLayoutMode.MEDIUM, WidgetState.layoutMode(280, 170))
        assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(280, 108))
        // Larger text takes more room.
        assertEquals(WidgetLayoutMode.TALL, WidgetState.layoutMode(280, 215))
        assertEquals(WidgetLayoutMode.MEDIUM, WidgetState.layoutMode(280, 215, fontScale = 1.3f))
        // One name in a row stays readable where two would show a few letters each.
        assertEquals(listOf(0), WidgetState.favoriteSlots(250, WidgetLayoutMode.MEDIUM, 2f))
        assertEquals(listOf(0, 2), WidgetState.favoriteSlots(250, WidgetLayoutMode.TALL, 2f))
        assertEquals(listOf(0, 1), WidgetState.favoriteSlots(250, WidgetLayoutMode.MEDIUM, 1.3f))
        // Heights at which names were cut on a real widget host.
        for ((height, scale) in listOf(126 to 1.3f, 136 to 1.5f, 158 to 2f)) {
            assertEquals(WidgetLayoutMode.COMPACT, WidgetState.layoutMode(280, height, scale))
        }
        assertTrue(WidgetState.roomForSubtitle(WidgetLayoutMode.COMPACT, 56))
        assertFalse(WidgetState.roomForSubtitle(WidgetLayoutMode.COMPACT, 70, 1.5f))
        assertFalse(WidgetState.roomForSubtitle(WidgetLayoutMode.COMPACT, 84, 2f))
        assertTrue(WidgetState.roomForSubtitle(WidgetLayoutMode.COMPACT, 90, 2f))
        assertTrue(WidgetState.roomForSubtitle(WidgetLayoutMode.MEDIUM, 164, 2f))
        // A route's bar never takes the place of the favorites.
        assertFalse(WidgetState.roomForProgress(WidgetLayoutMode.MEDIUM, 120))
        assertTrue(WidgetState.roomForProgress(WidgetLayoutMode.MEDIUM, 126))
        assertFalse(WidgetState.roomForProgress(WidgetLayoutMode.TALL, 195))
        assertTrue(WidgetState.roomForProgress(WidgetLayoutMode.TALL, 202))
        assertFalse(WidgetState.roomForProgress(WidgetLayoutMode.COMPACT, 300))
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

        val returning = area100.copy(lingerReturning = true)
        assertEquals("Walking back · 100 m", WidgetState.snapshot(returning, Prefs(), sampleFavorites).subtitle)
        assertNotEquals(
            WidgetState.syncKey(area100, Prefs(), sampleFavorites),
            WidgetState.syncKey(returning, Prefs(), sampleFavorites),
        )

        val findingBuilding = base.copy(lingerAt = donostia)
        assertEquals("Finding building", WidgetState.snapshot(findingBuilding, Prefs(), sampleFavorites).subtitle)
        assertNotEquals(
            WidgetState.syncKey(base, Prefs(), sampleFavorites),
            WidgetState.syncKey(findingBuilding, Prefs(), sampleFavorites),
        )
    }

    @Test
    fun `idle area linger reflects configured radius and syncs on radius or mode changes`() {
        val prefsArea100 = Prefs(
            lastPlace = Place("last", "Park", donostia),
            lastLinger = true,
            settings = Settings(linger = LingerConfig(mode = LingerMode.AREA, radiusM = 100.0)),
        )
        val prefsArea250 = prefsArea100.copy(
            settings = Settings(linger = LingerConfig(mode = LingerMode.AREA, radiusM = 250.0)),
        )
        val prefsBuilding = prefsArea100.copy(
            settings = Settings(linger = LingerConfig(mode = LingerMode.BUILDING, radiusM = 250.0)),
        )
        assertEquals("Last place · Area · 100 m", WidgetState.snapshot(MockState(), prefsArea100, emptyList()).subtitle)
        assertEquals("Last place · Area · 250 m", WidgetState.snapshot(MockState(), prefsArea250, emptyList()).subtitle)
        assertEquals("Last place · Linger", WidgetState.snapshot(MockState(), prefsBuilding, emptyList()).subtitle)
        assertNotEquals(
            WidgetState.syncKey(MockState(), prefsArea100, emptyList()),
            WidgetState.syncKey(MockState(), prefsArea250, emptyList()),
        )
        assertNotEquals(
            WidgetState.syncKey(MockState(), prefsArea250, emptyList()),
            WidgetState.syncKey(MockState(), prefsBuilding, emptyList()),
        )
    }

    @Test
    fun `narrow widget sizes adapt header chrome compact subtitles and single-line labels`() {
        // 2x1 ultra-narrow: hide pin, badge, and primary pill label so title/subtitle stay visible.
        val narrow2x1 = WidgetState.headerChrome(150)
        assertFalse(narrow2x1.showPinIcon)
        assertFalse(narrow2x1.showBadge)
        assertFalse(narrow2x1.showPrimaryPillLabel)
        assertTrue(narrow2x1.compactText)

        // 3x1 narrow: keep semantic pin, hide badge and pill label, use compact subtitle.
        val narrow3x1 = WidgetState.headerChrome(210)
        assertTrue(narrow3x1.showPinIcon)
        assertFalse(narrow3x1.showBadge)
        assertFalse(narrow3x1.showPrimaryPillLabel)
        assertTrue(narrow3x1.compactText)

        // 4x1+ wide: show full chrome and full subtitle.
        val wide = WidgetState.headerChrome(280)
        assertTrue(wide.showPinIcon)
        assertTrue(wide.showBadge)
        assertTrue(wide.showPrimaryPillLabel)
        assertFalse(wide.compactText)

        val returningArea = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.LINGER,
            name = "Central\nPark   North",
            position = donostia,
            origin = donostia,
            lingerRadiusM = 100.0,
            lingerReturning = true,
        )
        val snap = WidgetState.snapshot(returningArea, Prefs(), listOf(Place("f1", "My\nSpot", donostia, tags = listOf("Work\tHQ"))))
        assertEquals("Central Park North", snap.title)
        assertEquals("My Spot", snap.favorites.first().name)
        assertEquals("Work HQ", snap.favorites.first().tag)
        assertEquals("Walking back · 100 m", WidgetState.subtitleForWidth(snap, 160))
        assertEquals("Walking back · 100 m", WidgetState.subtitleForWidth(snap, 280))

        val idleArea = WidgetState.snapshot(
            MockState(),
            Prefs(
                lastPlace = Place("last", "Park", donostia),
                lastLinger = true,
                settings = Settings(linger = LingerConfig(LingerMode.AREA, 250.0)),
            ),
            emptyList(),
        )
        assertEquals("Area · 250 m", WidgetState.subtitleForWidth(idleArea, 180))
        assertEquals("Last place · Area · 250 m", WidgetState.subtitleForWidth(idleArea, 300))

        val pausedPin = WidgetState.snapshot(
            MockState(run = RunState.PAUSED, mode = MoveMode.PINNED, name = "Home", position = donostia),
            Prefs(),
            emptyList(),
        )
        assertEquals("Paused · Real GPS", WidgetState.subtitleForWidth(pausedPin, 180))
        assertEquals("Paused · Real GPS active", WidgetState.subtitleForWidth(pausedPin, 280))
    }

    @Test
    fun `widget actions open app cleanly when mock permission is missing and handle stale resume`() {
        val home = Place("f1", "Home", donostia)
        var startLastCalls = 0
        var teleportCalls = 0
        var resumeCalls = 0
        var stopCalls = 0
        var pauseCalls = 0

        // Missing permission on TELEPORT_LAST: opens app without touching startLast or teleport.
        val deniedLast = WidgetState.executeAction(
            action = PinpointWidget.ACTION_TELEPORT_LAST,
            favoriteId = null,
            sessionActive = false,
            hasMockAccess = { false },
            startLast = { startLastCalls++; true },
            firstFavorite = { home },
            findFavorite = { home },
            teleportPlace = { teleportCalls++; true },
            pauseSession = { pauseCalls++ },
            resumeSession = { resumeCalls++ },
            stopSession = { stopCalls++ },
        )
        assertEquals(WidgetActionOutcome.OPEN_APP, deniedLast)
        assertEquals(0, startLastCalls)
        assertEquals(0, teleportCalls)

        // Missing permission on TELEPORT_FAVORITE: opens app without flashing a doomed FGS.
        val deniedFav = WidgetState.executeAction(
            action = PinpointWidget.ACTION_TELEPORT_FAVORITE,
            favoriteId = "f1",
            sessionActive = false,
            hasMockAccess = { false },
            startLast = { startLastCalls++; true },
            firstFavorite = { home },
            findFavorite = { home },
            teleportPlace = { teleportCalls++; true },
            pauseSession = { pauseCalls++ },
            resumeSession = { resumeCalls++ },
            stopSession = { stopCalls++ },
        )
        assertEquals(WidgetActionOutcome.OPEN_APP, deniedFav)
        assertEquals(0, teleportCalls)

        // Missing permission on RESUME while paused session is still active: stops stale session and opens app!
        val deniedResume = WidgetState.executeAction(
            action = PinpointWidget.ACTION_RESUME,
            favoriteId = null,
            sessionActive = true,
            hasMockAccess = { false },
            startLast = { startLastCalls++; true },
            firstFavorite = { home },
            findFavorite = { home },
            teleportPlace = { teleportCalls++; true },
            pauseSession = { pauseCalls++ },
            resumeSession = { resumeCalls++ },
            stopSession = { stopCalls++ },
        )
        assertEquals(WidgetActionOutcome.OPEN_APP, deniedResume)
        assertEquals(1, stopCalls)
        assertEquals(0, resumeCalls)

        // Granted permission on cold-start RESUME falls back from startLast -> firstFavorite.
        val coldResume = WidgetState.executeAction(
            action = PinpointWidget.ACTION_RESUME,
            favoriteId = null,
            sessionActive = false,
            hasMockAccess = { true },
            startLast = { startLastCalls++; false },
            firstFavorite = { home },
            findFavorite = { home },
            teleportPlace = { teleportCalls++; true },
            pauseSession = { pauseCalls++ },
            resumeSession = { resumeCalls++ },
            stopSession = { stopCalls++ },
        )
        assertEquals(WidgetActionOutcome.HANDLED, coldResume)
        assertEquals(1, startLastCalls)
        assertEquals(1, teleportCalls)

        // PAUSE, STOP, and unknown actions behave cleanly.
        assertEquals(
            WidgetActionOutcome.HANDLED,
            WidgetState.executeAction(
                action = PinpointWidget.ACTION_PAUSE,
                favoriteId = null,
                sessionActive = true,
                hasMockAccess = { false },
                startLast = { false },
                firstFavorite = { null },
                findFavorite = { null },
                teleportPlace = { false },
                pauseSession = { pauseCalls++ },
                resumeSession = { resumeCalls++ },
                stopSession = { stopCalls++ },
            ),
        )
        assertEquals(1, pauseCalls)
        assertEquals(
            WidgetActionOutcome.IGNORED,
            WidgetState.executeAction(
                action = "com.example.UNKNOWN",
                favoriteId = null,
                sessionActive = false,
                hasMockAccess = { true },
                startLast = { false },
                firstFavorite = { null },
                findFavorite = { null },
                teleportPlace = { false },
                pauseSession = {},
                resumeSession = {},
                stopSession = {},
            ),
        )
    }

    @Test
    fun `font scale adapts header chrome syncKey and paused joystick subtitle`() {
        // 280dp at 1.0x shows full chrome; at 1.5x (effective 187dp) hides badge/pill label/pin for readability.
        val normal = WidgetState.headerChrome(280, fontScale = 1.0f)
        assertTrue(normal.showPinIcon && normal.showBadge && normal.showPrimaryPillLabel && !normal.compactText)
        val scaled15 = WidgetState.headerChrome(280, fontScale = 1.5f)
        assertFalse(scaled15.showPinIcon)
        assertFalse(scaled15.showBadge)
        assertFalse(scaled15.showPrimaryPillLabel)
        assertTrue(scaled15.compactText)

        // 420dp at 2.0x (effective 210dp) keeps pin icon but drops badge & "Teleport" pill label.
        val scaled20 = WidgetState.headerChrome(420, fontScale = 2.0f)
        assertTrue(scaled20.showPinIcon)
        assertFalse(scaled20.showBadge)
        assertFalse(scaled20.showPrimaryPillLabel)
        assertTrue(scaled20.compactText)

        // Paused joystick stops injecting mock fixes and aligns with "Paused · Real GPS active".
        val pausedJoy = MockState(
            run = RunState.PAUSED,
            mode = MoveMode.JOYSTICK,
            name = "Downtown",
            position = donostia,
            joystick = JoystickState(visible = true, speedKmh = 10.0),
        )
        val snap = WidgetState.snapshot(pausedJoy, Prefs(), emptyList())
        assertEquals("Paused · Real GPS active", snap.subtitle)
        assertEquals("Paused · Real GPS", WidgetState.subtitleForWidth(snap, 280, fontScale = 2.0f))

        // syncKey detects fontScale changes and unnamed lastPlace coordinate changes.
        val prefsA = Prefs(lastPlace = Place("last", "", donostia))
        val prefsB = Prefs(lastPlace = Place("last", "", bilbao))
        assertNotEquals(
            WidgetState.syncKey(MockState(), prefsA, emptyList(), fontScale = 1.0f),
            WidgetState.syncKey(MockState(), prefsB, emptyList(), fontScale = 1.0f),
        )
        assertNotEquals(
            WidgetState.syncKey(MockState(), prefsA, emptyList(), fontScale = 1.0f),
            WidgetState.syncKey(MockState(), prefsA, emptyList(), fontScale = 1.5f),
        )
    }

    @Test
    fun `widget header and favorite accessibility descriptions reflect open action and active state`() {
        val activeState = MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, name = "Home", position = donostia)
        val snap = WidgetState.snapshot(
            activeState,
            Prefs(),
            listOf(Place("home", "Home", donostia), Place("work", "Work", bilbao)),
        )
        assertTrue(WidgetState.headerContentDescription(snap).endsWith(". Open Pinpoint"))
        assertTrue(WidgetState.headerContentDescription(snap).contains("Home"))
        assertEquals("Home, active", WidgetState.favoriteContentDescription(snap.favorites[0]))
        assertEquals("Teleport to favorite Work", WidgetState.favoriteContentDescription(snap.favorites[1]))
    }

    @Test
    fun `looping route lap rollover updates syncKey and widget subtitles`() {
        val route = SavedRoute(
            id = "loop",
            name = "Loop Trail",
            path = listOf(RoutePoint(donostia.lat, donostia.lng), RoutePoint(bilbao.lat, bilbao.lng)),
            speedKmh = 60.0,
        )
        val lap1 = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.ROUTE,
            name = "Loop Trail",
            position = donostia,
            route = RouteStatus(route, travelled = 400.0, remaining = 600.0, lap = 1, playing = true, finished = false),
        )
        val lap2 = lap1.copy(route = lap1.route!!.copy(lap = 2))
        val pausedLap2 = lap2.copy(run = RunState.PAUSED, route = lap2.route!!.copy(playing = false))

        assertNotEquals(
            WidgetState.syncKey(lap1, Prefs(), emptyList()),
            WidgetState.syncKey(lap2, Prefs(), emptyList()),
        )
        val snapLap2 = WidgetState.snapshot(lap2, Prefs(), emptyList())
        assertTrue(snapLap2.subtitle.contains("Lap 2 · 40%"))
        assertEquals("Lap 2 · 40%", WidgetState.subtitleForWidth(snapLap2, 180))

        val snapPausedLap2 = WidgetState.snapshot(pausedLap2, Prefs(), emptyList())
        assertEquals("Paused · Lap 2 · 40%", snapPausedLap2.subtitle)
        assertEquals("Paused · Lap 2 · 40%", WidgetState.subtitleForWidth(snapPausedLap2, 180))

        // Tall widget favorite tags hide at >= 1.4x font scale so 2x2 chips never clip Row 2.
        assertTrue(WidgetState.headerChrome(320, fontScale = 1.0f).showFavoriteTags)
        assertTrue(WidgetState.headerChrome(320, fontScale = 1.3f).showFavoriteTags)
        assertFalse(WidgetState.headerChrome(320, fontScale = 1.4f).showFavoriteTags)
        assertFalse(WidgetState.headerChrome(320, fontScale = 2.0f).showFavoriteTags)
    }

    @Test
    fun `only progress may wait for a refresh`() {
        val key = WidgetState.syncKey(MockState(), Prefs(), emptyList())
        val further = key.copy(routeProgressBucket = 10, routeRemainingBucket = 3)
        assertEquals(0L, WidgetState.refreshGapMs(null, key, screenOn = false))
        assertEquals(0L, WidgetState.refreshGapMs(key, further.copy(routeFinished = true), screenOn = false))
        val dark = WidgetState.refreshGapMs(key, further, screenOn = false)
        assertTrue(dark > WidgetState.refreshGapMs(key, further, screenOn = true))
    }

    @Test
    fun `a routine does not repeat the place in the title`() {
        val at = MockState(run = RunState.RUNNING, name = "Seine walk", mode = MoveMode.PINNED, position = donostia)
        fun line(status: String) = WidgetState.snapshot(at, Prefs(), emptyList(), routineStatus = status).subtitle
        assertEquals("Until 8:14 AM", line("At Seine walk until 8:14 AM"))
        assertEquals("On the way to Louvre", line("On the way to Louvre"))
        assertEquals(line("Along Seine walk"), WidgetState.snapshot(at, Prefs(), emptyList()).subtitle)
    }

    @Test
    fun `executeAction fallback matrix, fontScale clamping, favoriteSlots breakpoints, and 30m active radius`() {
        val home = Place("f1", "Home", donostia)
        fun runAction(
            action: String?,
            favoriteId: String? = null,
            sessionActive: Boolean = false,
            granted: Boolean = true,
            startLastResult: Boolean = false,
            firstFav: Place? = home,
            foundFav: Place? = home,
            teleportResult: Boolean = true,
        ): Triple<WidgetActionOutcome, Int, Int> {
            var startCalls = 0
            var teleportCalls = 0
            var resumeCalls = 0
            var stopCalls = 0
            val out = WidgetState.executeAction(
                action = action,
                favoriteId = favoriteId,
                sessionActive = sessionActive,
                hasMockAccess = { granted },
                startLast = { startCalls++; startLastResult },
                firstFavorite = { firstFav },
                findFavorite = { foundFav },
                teleportPlace = { teleportCalls++; teleportResult },
                pauseSession = {},
                resumeSession = { resumeCalls++ },
                stopSession = { stopCalls++ },
            )
            return Triple(out, startCalls + resumeCalls * 10, teleportCalls + stopCalls * 10)
        }

        // ACTION_TELEPORT_LAST matrix.
        assertEquals(Triple(WidgetActionOutcome.HANDLED, 1, 0), runAction(PinpointWidget.ACTION_TELEPORT_LAST, startLastResult = true))
        assertEquals(Triple(WidgetActionOutcome.HANDLED, 1, 1), runAction(PinpointWidget.ACTION_TELEPORT_LAST, startLastResult = false, firstFav = home, teleportResult = true))
        assertEquals(Triple(WidgetActionOutcome.OPEN_APP, 1, 0), runAction(PinpointWidget.ACTION_TELEPORT_LAST, startLastResult = false, firstFav = null))
        assertEquals(Triple(WidgetActionOutcome.OPEN_APP, 1, 1), runAction(PinpointWidget.ACTION_TELEPORT_LAST, startLastResult = false, firstFav = home, teleportResult = false))

        // ACTION_TELEPORT_FAVORITE matrix.
        assertEquals(Triple(WidgetActionOutcome.OPEN_APP, 0, 0), runAction(PinpointWidget.ACTION_TELEPORT_FAVORITE, favoriteId = null))
        assertEquals(Triple(WidgetActionOutcome.OPEN_APP, 0, 0), runAction(PinpointWidget.ACTION_TELEPORT_FAVORITE, favoriteId = "missing", foundFav = null))
        assertEquals(Triple(WidgetActionOutcome.OPEN_APP, 0, 1), runAction(PinpointWidget.ACTION_TELEPORT_FAVORITE, favoriteId = "f1", teleportResult = false))
        assertEquals(Triple(WidgetActionOutcome.HANDLED, 0, 1), runAction(PinpointWidget.ACTION_TELEPORT_FAVORITE, favoriteId = "f1", teleportResult = true))

        // ACTION_RESUME / ACTION_STOP / null.
        assertEquals(Triple(WidgetActionOutcome.HANDLED, 10, 0), runAction(PinpointWidget.ACTION_RESUME, sessionActive = true))
        assertEquals(Triple(WidgetActionOutcome.HANDLED, 1, 0), runAction(PinpointWidget.ACTION_RESUME, sessionActive = false, startLastResult = true))
        assertEquals(Triple(WidgetActionOutcome.OPEN_APP, 1, 0), runAction(PinpointWidget.ACTION_RESUME, sessionActive = false, startLastResult = false, firstFav = null))
        assertEquals(Triple(WidgetActionOutcome.OPEN_APP, 0, 0), runAction(PinpointWidget.ACTION_RESUME, sessionActive = false, granted = false))
        assertEquals(Triple(WidgetActionOutcome.HANDLED, 0, 10), runAction(PinpointWidget.ACTION_STOP, granted = false))
        assertEquals(Triple(WidgetActionOutcome.IGNORED, 0, 0), runAction(null))

        // NaN / extreme fontScale clamping.
        for (badScale in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, -2f)) {
            assertEquals(WidgetState.layoutMode(180, 110, 1.0f), WidgetState.layoutMode(180, 110, badScale))
            assertEquals(WidgetState.headerChrome(240, 1.0f), WidgetState.headerChrome(240, badScale))
            assertEquals(WidgetState.favoriteSlots(240, WidgetLayoutMode.MEDIUM, 1.0f), WidgetState.favoriteSlots(240, WidgetLayoutMode.MEDIUM, badScale))
            assertEquals(WidgetState.roomForSubtitle(WidgetLayoutMode.COMPACT, 60, 1.0f), WidgetState.roomForSubtitle(WidgetLayoutMode.COMPACT, 60, badScale))
        }
        assertEquals(WidgetState.headerChrome(240, 2.0f), WidgetState.headerChrome(240, 4.0f))
        assertEquals(10, WidgetState.syncKey(MockState(), Prefs(), emptyList(), fontScale = Float.NaN).fontScaleTenths)
        assertEquals(10, WidgetState.syncKey(MockState(), Prefs(), emptyList(), fontScale = Float.POSITIVE_INFINITY).fontScaleTenths)
        assertEquals(5, WidgetState.syncKey(MockState(), Prefs(), emptyList(), fontScale = 0.1f).fontScaleTenths)
        assertEquals(30, WidgetState.syncKey(MockState(), Prefs(), emptyList(), fontScale = 5.0f).fontScaleTenths)

        // favoriteSlots exact breakpoints at 1.0x and 1.5x.
        assertEquals(listOf(0), WidgetState.favoriteSlots(159, WidgetLayoutMode.MEDIUM, 1.0f))
        assertEquals(listOf(0, 1), WidgetState.favoriteSlots(160, WidgetLayoutMode.MEDIUM, 1.0f))
        assertEquals(listOf(0, 1), WidgetState.favoriteSlots(289, WidgetLayoutMode.MEDIUM, 1.0f))
        assertEquals(listOf(0, 1, 2), WidgetState.favoriteSlots(290, WidgetLayoutMode.MEDIUM, 1.0f))
        assertEquals(listOf(0, 2), WidgetState.favoriteSlots(159, WidgetLayoutMode.TALL, 1.0f))
        assertEquals(listOf(0, 1, 2, 3), WidgetState.favoriteSlots(160, WidgetLayoutMode.TALL, 1.0f))
        assertEquals(listOf(0), WidgetState.favoriteSlots(239, WidgetLayoutMode.MEDIUM, 1.5f))
        assertEquals(listOf(0, 1), WidgetState.favoriteSlots(240, WidgetLayoutMode.MEDIUM, 1.5f))
        assertEquals(listOf(0, 1), WidgetState.favoriteSlots(434, WidgetLayoutMode.MEDIUM, 1.5f))
        assertEquals(listOf(0, 1, 2), WidgetState.favoriteSlots(435, WidgetLayoutMode.MEDIUM, 1.5f))
        assertEquals(listOf(0, 2), WidgetState.favoriteSlots(239, WidgetLayoutMode.TALL, 1.5f))
        assertEquals(listOf(0, 1, 2, 3), WidgetState.favoriteSlots(240, WidgetLayoutMode.TALL, 1.5f))

        // 30m active-favorite radius and PINNED vs LINGER anchor selection.
        val inside30m = io.github.brunoalumn.pinpoint.core.Geo.destination(donostia, 90.0, 29.5)
        val outside30m = io.github.brunoalumn.pinpoint.core.Geo.destination(donostia, 90.0, 30.5)
        val favList = listOf(home)
        val inSnap = WidgetState.snapshot(MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, position = inside30m), Prefs(), favList)
        assertTrue(inSnap.favorites[0].active)
        assertEquals("f1", WidgetState.syncKey(MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, position = inside30m), Prefs(), favList).activeFavoriteId)

        val outSnap = WidgetState.snapshot(MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, position = outside30m), Prefs(), favList)
        assertFalse(outSnap.favorites[0].active)
        assertNull(WidgetState.syncKey(MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, position = outside30m), Prefs(), favList).activeFavoriteId)

        val far50m = io.github.brunoalumn.pinpoint.core.Geo.destination(donostia, 90.0, 50.0)
        assertFalse(WidgetState.snapshot(MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, origin = donostia, position = far50m), Prefs(), favList).favorites[0].active)
        assertTrue(WidgetState.snapshot(MockState(run = RunState.RUNNING, mode = MoveMode.LINGER, origin = donostia, position = far50m), Prefs(), favList).favorites[0].active)
        assertTrue(WidgetState.snapshot(MockState(run = RunState.RUNNING, mode = MoveMode.LINGER, origin = null, position = inside30m), Prefs(), favList).favorites[0].active)
        assertFalse(WidgetState.snapshot(MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, position = LatLng(Double.NaN, 0.0)), Prefs(), favList).favorites[0].active)
    }
}
