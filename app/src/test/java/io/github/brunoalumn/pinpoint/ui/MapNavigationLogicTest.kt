package io.github.brunoalumn.pinpoint.ui

import androidx.compose.runtime.saveable.SaverScope
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.net.NoWay
import io.github.brunoalumn.pinpoint.net.RoutePlanner
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineStatus
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.toRoutePoint
import io.github.brunoalumn.pinpoint.data.BackupDocument
import io.github.brunoalumn.pinpoint.data.HistoryEntry
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.PinpointBackup
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.data.Units
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MapNavigationLogicTest {

    private val paris = LatLng(48.8566, 2.3522)
    private val lyon = LatLng(45.7640, 4.8357)
    private val marseille = LatLng(43.2965, 5.3698)

    @Test
    fun backStepCollapsesRouteOptionsFirstThenStepsOutInOrder() {
        assertEquals(
            MapBackStep.CLOSE_ROUTE_OPTIONS,
            nextMapBackStep(
                routeOptionsOpen = true,
                directionsOpen = true,
                hasSelectedStop = true,
                tab = PanelTab.ROUTE,
                hasPin = true,
                routeProfileOpen = true,
            ),
        )
        assertEquals(
            MapBackStep.CLOSE_ROUTE_PROFILE,
            nextMapBackStep(
                routeOptionsOpen = false,
                directionsOpen = true,
                hasSelectedStop = true,
                tab = PanelTab.ROUTE,
                hasPin = true,
                routeProfileOpen = true,
                lingerOptionsOpen = true,
            ),
        )
        assertEquals(
            MapBackStep.CLOSE_LINGER_OPTIONS,
            nextMapBackStep(
                routeOptionsOpen = false,
                directionsOpen = true,
                hasSelectedStop = true,
                tab = PanelTab.PIN,
                hasPin = true,
                routeProfileOpen = false,
                lingerOptionsOpen = true,
            ),
        )
        assertEquals(
            MapBackStep.CLOSE_DIRECTIONS,
            nextMapBackStep(routeOptionsOpen = false, directionsOpen = true, hasSelectedStop = true, tab = PanelTab.ROUTE, hasPin = true),
        )
        assertEquals(
            MapBackStep.DESELECT_STOP,
            nextMapBackStep(routeOptionsOpen = false, directionsOpen = false, hasSelectedStop = true, tab = PanelTab.ROUTE, hasPin = true),
        )
        assertEquals(
            MapBackStep.LEAVE_ROUTE_TAB,
            nextMapBackStep(routeOptionsOpen = false, directionsOpen = false, hasSelectedStop = false, tab = PanelTab.ROUTE, hasPin = true),
        )
        assertEquals(
            MapBackStep.CLEAR_PIN,
            nextMapBackStep(routeOptionsOpen = false, directionsOpen = false, hasSelectedStop = false, tab = PanelTab.PIN, hasPin = true),
        )
        assertNull(
            nextMapBackStep(routeOptionsOpen = false, directionsOpen = false, hasSelectedStop = false, tab = PanelTab.PIN, hasPin = false),
        )
    }

    @Test
    fun statusBarFollowsMapLayerOnMapAndWideLayoutsAndAppThemeOnPhoneOverlays() {
        // Light theme on Satellite or Dark map -> light status icons (dark backdrop).
        assertTrue(isStatusBarDark(appDark = false, layer = MapLayer.SATELLITE, screen = Screen.MAP, wide = false))
        assertTrue(isStatusBarDark(appDark = false, layer = MapLayer.DARK, screen = Screen.MAP, wide = false))
        // Light theme on Standard or Terrain map -> dark status icons (light backdrop).
        assertFalse(isStatusBarDark(appDark = false, layer = MapLayer.STANDARD, screen = Screen.MAP, wide = false))
        assertFalse(isStatusBarDark(appDark = false, layer = MapLayer.TERRAIN, screen = Screen.MAP, wide = false))

        // Dark theme on Standard or Terrain map -> dark status icons over light map tiles.
        assertFalse(isStatusBarDark(appDark = true, layer = MapLayer.STANDARD, screen = Screen.MAP, wide = false))
        assertFalse(isStatusBarDark(appDark = true, layer = MapLayer.TERRAIN, screen = Screen.MAP, wide = false))
        assertTrue(isStatusBarDark(appDark = true, layer = MapLayer.SATELLITE, screen = Screen.MAP, wide = false))

        // Full-screen phone overlays cover the status bar with the app's background color.
        for (overlay in listOf(Screen.SEARCH, Screen.LIBRARY, Screen.ROUTINE, Screen.SETTINGS)) {
            assertFalse(isStatusBarDark(appDark = false, layer = MapLayer.SATELLITE, screen = overlay, wide = false))
            assertTrue(isStatusBarDark(appDark = true, layer = MapLayer.STANDARD, screen = overlay, wide = false))
        }

        // On wide foldables/tablets, docked overlay panels sit below the status bar so the map stays behind it.
        for (overlay in listOf(Screen.SEARCH, Screen.LIBRARY, Screen.ROUTINE, Screen.SETTINGS)) {
            assertTrue(isStatusBarDark(appDark = false, layer = MapLayer.SATELLITE, screen = overlay, wide = true))
            assertFalse(isStatusBarDark(appDark = true, layer = MapLayer.STANDARD, screen = overlay, wide = true))
        }
    }

    @Test
    fun navBarFollowsMapLayerOnMapAndWideLayoutsAndAppThemeOnPhoneOverlays() {
        // Light theme over Satellite or Dark map -> light gesture pill / nav icons.
        assertTrue(isNavBarDark(appDark = false, layer = MapLayer.SATELLITE, screen = Screen.MAP, wide = false))
        assertTrue(isNavBarDark(appDark = false, layer = MapLayer.DARK, screen = Screen.MAP, wide = false))
        // Dark theme over Standard or Terrain map -> dark gesture pill / nav icons.
        assertFalse(isNavBarDark(appDark = true, layer = MapLayer.STANDARD, screen = Screen.MAP, wide = false))
        assertFalse(isNavBarDark(appDark = true, layer = MapLayer.TERRAIN, screen = Screen.MAP, wide = false))
        // Full-screen phone overlays follow the app theme.
        for (overlay in listOf(Screen.SEARCH, Screen.LIBRARY, Screen.ROUTINE, Screen.SETTINGS)) {
            assertFalse(isNavBarDark(appDark = false, layer = MapLayer.SATELLITE, screen = overlay, wide = false))
            assertTrue(isNavBarDark(appDark = true, layer = MapLayer.STANDARD, screen = overlay, wide = false))
            // Wide layouts expose the map along the bottom edge behind the floating rail.
            assertTrue(isNavBarDark(appDark = false, layer = MapLayer.SATELLITE, screen = overlay, wide = true))
            assertFalse(isNavBarDark(appDark = true, layer = MapLayer.STANDARD, screen = overlay, wide = true))
        }
    }

    @Test
    fun dockModeResolvesDistinctStatesForSmoothCrossfades() {
        assertEquals(DockMode.DIRECTIONS, resolveDockMode(directionsOpen = true, tab = PanelTab.PIN, hasActiveRoute = false))
        assertEquals(DockMode.DIRECTIONS, resolveDockMode(directionsOpen = true, tab = PanelTab.ROUTE, hasActiveRoute = true))
        assertEquals(DockMode.PIN, resolveDockMode(directionsOpen = false, tab = PanelTab.PIN, hasActiveRoute = true))
        assertEquals(DockMode.ROUTE_EDITOR, resolveDockMode(directionsOpen = false, tab = PanelTab.ROUTE, hasActiveRoute = false))
        assertEquals(DockMode.ROUTE_PLAYER, resolveDockMode(directionsOpen = false, tab = PanelTab.ROUTE, hasActiveRoute = true))
    }

    @Test
    fun activeMapLayerResolvesAutoFromThemeAndPreservesExplicitChoice() {
        assertEquals(MapLayer.STANDARD, activeMapLayer(null, appDark = false))
        assertEquals(MapLayer.DARK, activeMapLayer(null, appDark = true))
        assertEquals(MapLayer.SATELLITE, activeMapLayer(MapLayer.SATELLITE, appDark = false))
        assertEquals(MapLayer.TERRAIN, activeMapLayer(MapLayer.TERRAIN, appDark = true))
    }

    @Test
    fun directionsFromFocusedLiveDockStartsAtMockPositionInsteadOfSettingItAsDestination() {
        val here = Endpoint("Paris", paris)
        val (from, to) = resolveDirectionsEnds(
            tab = PanelTab.PIN,
            pin = null,
            mapCenter = paris,
            favoriteAtCenter = "Paris",
            here = here,
            currentEnds = null to null,
            following = true,
        )
        assertEquals(here, from)
        assertNull(to)
    }

    @Test
    fun directionsFromMapCenterOrDroppedPinSetsDestinationAndPrefillsMockOrigin() {
        val here = Endpoint("Paris", paris)

        // Panned away to Lyon on Map Center while mocking at Paris -> Paris to Lyon.
        val (fromCenter, toCenter) = resolveDirectionsEnds(
            tab = PanelTab.PIN,
            pin = null,
            mapCenter = lyon,
            favoriteAtCenter = "Lyon",
            here = here,
            currentEnds = null to null,
            following = false,
        )
        assertEquals(here, fromCenter)
        assertEquals(Endpoint("Lyon", lyon), toCenter)

        // Dropped pin in Marseille while mocking at Paris -> Paris to Marseille.
        val (fromPin, toPin) = resolveDirectionsEnds(
            tab = PanelTab.PIN,
            pin = Pin(marseille, "Marseille"),
            mapCenter = lyon,
            favoriteAtCenter = null,
            here = here,
            currentEnds = null to null,
            following = false,
        )
        assertEquals(here, fromPin)
        assertEquals(Endpoint("Marseille", marseille), toPin)
    }

    @Test
    fun directionsAvoidsSameSpotOriginAndDestination() {
        val here = Endpoint("Paris", paris)
        val (from, to) = resolveDirectionsEnds(
            tab = PanelTab.PIN,
            pin = Pin(paris, "Paris"),
            mapCenter = paris,
            favoriteAtCenter = null,
            here = here,
            currentEnds = null to null,
            following = false,
        )
        assertNull(from)
        assertEquals(Endpoint("Paris", paris), to)
    }

    @Test
    fun parseTypedQueryDetectsProseCoordinatesWithoutBreakingPlainSearchOrShortLinks() {
        val direct = parseTypedQuery("40.4168, -3.7038")
        assertEquals(40.4168, requireNotNull(direct).latLng.lat, 1e-4)

        val prose = parseTypedQuery("Meet me at 40.4168, -3.7038 near Sol!")
        assertEquals(40.4168, requireNotNull(prose).latLng.lat, 1e-4)
        assertEquals(-3.7038, prose.latLng.lng, 1e-4)

        assertNull(parseTypedQuery("https://maps.app.goo.gl/abc123"))
        assertNull(parseTypedQuery("123 Main Street, Madrid"))
        assertNull(parseTypedQuery("   "))
    }

    @Test
    fun libraryMockStateConflatesHighFrequencyMotionTicksWhilePreservingStationaryAndOriginState() {
        val origin = LatLng(40.4168, -3.7038)
        val movingTick1 = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.LINGER,
            origin = origin,
            position = LatLng(40.4169, -3.7039),
            speedMps = 1.3,
        )
        val movingTick2 = movingTick1.copy(position = LatLng(40.4170, -3.7040), speedMps = 1.4)

        // Distinct moving positions map to equal LibraryMockState so LibraryScreen skips 5 Hz recompositions.
        assertEquals(LibraryMockState.from(movingTick1), LibraryMockState.from(movingTick2))
        assertEquals(origin, LibraryMockState.from(movingTick1).origin)
        assertNull(LibraryMockState.from(movingTick1).stationaryPosition)

        // Stationary pin keeps exact position for active favorite highlighting.
        val pinned = MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, origin = origin, position = origin, speedMps = 0.0)
        assertEquals(origin, LibraryMockState.from(pinned).stationaryPosition)
    }

    @Test
    fun routeDraftPlayableRejectsZeroMetreAndDuplicateStops() {
        assertFalse(RouteDraft().playable)
        assertFalse(RouteDraft(path = listOf(paris.toRoutePoint())).playable)
        // Two stops at the exact same spot produce a 0-metre path and must not be playable.
        assertFalse(RouteDraft(path = listOf(paris.toRoutePoint(), paris.toRoutePoint())).playable)
        // Distinct stops >= 1 m apart are playable.
        assertTrue(RouteDraft(path = listOf(paris.toRoutePoint(), lyon.toRoutePoint())).playable)
    }

    @Test
    fun directionsWaypointsMaxHeightAdaptsForShortLandscapeViewports() {
        assertEquals(116.dp, directionsWaypointsMaxHeight(360.dp))
        assertEquals(116.dp, directionsWaypointsMaxHeight(479.dp))
        assertEquals(176.dp, directionsWaypointsMaxHeight(480.dp))
        assertEquals(176.dp, directionsWaypointsMaxHeight(840.dp))
    }

    @Test
    fun backupSkippedWarningSurfacesCorruptSalvageCountsCleanly() {
        assertNull(backupSkippedWarning(BackupDocument(format = PinpointBackup.FORMAT, version = PinpointBackup.CURRENT_VERSION)))
        val partial = backupSkippedWarning(
            BackupDocument(
                format = PinpointBackup.FORMAT,
                version = PinpointBackup.CURRENT_VERSION,
                skippedItems = 2,
                skippedSettings = 1,
            ),
        )
        assertTrue(requireNotNull(partial).contains("The rest can still be restored"))
    }

    @Test
    fun classifySharedUriAndSelfFileProviderGuardWorkAcrossOpaqueAndTypedUris() {
        // Explicit route formats go straight to ROUTE_FILE.
        assertEquals(SharedUriKind.ROUTE_FILE, classifySharedUri("content://com.app/track.gpx", "application/gpx+xml"))
        assertEquals(SharedUriKind.ROUTE_FILE, classifySharedUri("content://com.app/doc/789", "application/octet-stream", "morning.kml"))
        assertEquals(SharedUriKind.ROUTE_FILE, classifySharedUri("content://com.app/route.geojson", "application/geo+json"))
        assertEquals(SharedUriKind.ROUTE_FILE, classifySharedUri("content://com.app/doc/101", "application/octet-stream", "loop.geojson"))

        // Generic JSON and opaque URIs inspect the first 2 KB to distinguish Pinpoint backups from GeoJSON/XML.
        assertEquals(SharedUriKind.INSPECT_JSON, classifySharedUri("content://com.app/file/123", "application/json"))
        assertEquals(SharedUriKind.INSPECT_JSON, classifySharedUri("content://com.app/doc/456", "application/octet-stream", "pinpoint-backup.json"))
        assertEquals(SharedUriKind.INSPECT_JSON, classifySharedUri("content://com.app/pinpoint.json?v=1", null))
        assertEquals(SharedUriKind.INSPECT_JSON, classifySharedUri("content://com.app/opaque/999", "application/octet-stream", null))

        assertTrue(isSelfFileProviderUri("io.github.brunoalumn.pinpoint.fileprovider", "io.github.brunoalumn.pinpoint"))
        assertFalse(isSelfFileProviderUri("com.whatsapp.provider.media", "io.github.brunoalumn.pinpoint"))
        assertFalse(isSelfFileProviderUri(null, "io.github.brunoalumn.pinpoint"))
    }

    @Test
    fun classifyJsonPrefixDisambiguatesPinpointBackupsGeoJsonAndXml() {
        // Pinpoint backups (including one whose favorite is literally named "Point").
        val backup = """{"format":"pinpoint-backup","version":1,"favorites":[{"name":"Point","lat":48.85,"lng":2.35}]}"""
        assertEquals(SharedUriKind.BACKUP_JSON, classifyJsonPrefix(backup))
        assertEquals(SharedUriKind.BACKUP_JSON, classifyJsonPrefix("\uFEFF  $backup"))
        assertEquals(SharedUriKind.BACKUP_JSON, classifyJsonPrefix("""{"favorites":[],"routines":[]}"""))

        // GeoJSON variants saved under .json or shared with application/json MIME type.
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("""{"type":"FeatureCollection","features":[]}"""))
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("""{"type": "Feature", "geometry": {"type": "LineString", "coordinates": [[2.35, 48.85]]}}"""))
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("""{"type":"MultiLineString","coordinates":[[[2.35,48.85],[2.36,48.86]]]}"""))
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("""{"type":"Point","coordinates":[2.35,48.85]}"""))
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("\uFEFF {\"features\":[{\"geometry\":{\"coordinates\":[]}}]}"))

        // Opaque GPX/KML XML or empty input routes to the route parser.
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("""<?xml version="1.0"?><gpx version="1.1"></gpx>"""))
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("""<kml xmlns="http://www.opengis.net/kml/2.2"></kml>"""))
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix("   "))
    }

    @Test
    fun filterSearchRecentMatchesLocallyDeduplicatesFavoritesAndHidesRoutesWhenPicking() {
        val fav = Place("f1", "San Sebastián", paris)
        val recentDup = HistoryEntry("h1", "San Sebastian", paris, usedAt = 300L)
        val recentUnique = HistoryEntry("h2", "San Sebastián Port", lyon, usedAt = 200L)
        val recentRoute = HistoryEntry(
            id = "h3",
            name = "San Sebastián Loop",
            at = marseille,
            usedAt = 100L,
            route = SavedRoute(id = "r1", name = "San Sebastián Loop", path = listOf(paris.toRoutePoint(), lyon.toRoutePoint())),
        )
        val history = listOf(recentDup, recentUnique, recentRoute)

        // Normal search deduplicates recentDup (co-located with fav) while keeping unique place + route.
        val browsing = filterSearchRecent(history, "San Sebastian", listOf(fav), picking = false)
        assertEquals(listOf("h2", "h3"), browsing.map { it.id })

        // Picking mode hides routes so only selectable places remain.
        val picking = filterSearchRecent(history, "San Sebastian", listOf(fav), picking = true)
        assertEquals(listOf("h2"), picking.map { it.id })
    }

    @Test
    fun shouldPreferSharedTextRescuesMapLinksWithPreviewThumbnailsWithoutOverridingRouteFiles() {
        val mapsLink = "https://maps.app.goo.gl/abc123"
        assertTrue(shouldPreferSharedText("image/png", hasStream = true, text = mapsLink))
        assertTrue(shouldPreferSharedText("image/*", hasStream = true, text = mapsLink))
        assertTrue(shouldPreferSharedText("text/plain", hasStream = true, text = mapsLink))

        // Real route & backup streams must NEVER be overridden by text extras.
        assertFalse(shouldPreferSharedText("text/xml", hasStream = true, text = "track.gpx"))
        assertFalse(shouldPreferSharedText("application/gpx+xml", hasStream = true, text = mapsLink))
        assertFalse(shouldPreferSharedText("application/json", hasStream = true, text = mapsLink))
        assertFalse(shouldPreferSharedText("application/geo+json", hasStream = true, text = mapsLink))
        assertFalse(shouldPreferSharedText("application/octet-stream", hasStream = true, text = mapsLink))
        assertFalse(shouldPreferSharedText("image/png", hasStream = false, text = mapsLink))
        assertFalse(shouldPreferSharedText("image/png", hasStream = true, text = "   "))
    }

    @Test
    fun extractGeoZoomParsesAndClampsOptionalGeoUriZoom() {
        assertEquals(17.0, requireNotNull(extractGeoZoom("geo:43.3183,-1.9812?z=17")), 1e-6)
        assertEquals(11.5, requireNotNull(extractGeoZoom("geo:0,0?q=43.3183,-1.9812(Sol)&z=11.5")), 1e-6)
        assertEquals(16.0, requireNotNull(extractGeoZoom("geo:0,0?q=San Sebastian&z=16")), 1e-6)
        assertEquals(19.0, requireNotNull(extractGeoZoom("geo:43.3183,-1.9812?z=28")), 1e-6)
        assertEquals(3.0, requireNotNull(extractGeoZoom("geo:43.3183,-1.9812?z=0")), 1e-6)

        assertNull(extractGeoZoom("geo:43.3183,-1.9812"))
        assertNull(extractGeoZoom("geo:43.3183,-1.9812?z=abc"))
        assertNull(extractGeoZoom("https://example.com/?z=15"))
        assertNull(extractGeoZoom("43.3183, -1.9812"))
    }

    @Test
    fun routePlayerArrivalClockAndMiddleLabelReflectPausedAwayAndPingPongLeg() {
        // Wall-clock ETA is shown ONLY while actively running toward a positive finite arrival.
        assertTrue(shouldShowArrivalClock(finished = false, etaSeconds = 180.0, paused = false, away = false))
        assertFalse(shouldShowArrivalClock(finished = false, etaSeconds = 180.0, paused = true, away = false))
        assertFalse(shouldShowArrivalClock(finished = false, etaSeconds = 180.0, paused = false, away = true))
        assertFalse(shouldShowArrivalClock(finished = true, etaSeconds = 180.0, paused = false, away = false))
        assertFalse(shouldShowArrivalClock(finished = false, etaSeconds = 0.0, paused = false, away = false))
        assertFalse(shouldShowArrivalClock(finished = false, etaSeconds = Double.NaN, paused = false, away = false))

        // Middle label reflects scrubbing, LOOP lap, and PING_PONG outbound vs returning leg.
        assertEquals("500 m left", playerMiddleLabel(true, 500.0, Units.METRIC, LoopMode.PING_PONG, 2, 0.75f))
        assertNull(playerMiddleLabel(false, 500.0, Units.METRIC, LoopMode.ONCE, 1, 0.3f))
        assertEquals("Lap 2", playerMiddleLabel(false, 500.0, Units.METRIC, LoopMode.LOOP, 2, 0.4f))
        assertEquals("Lap 1 · Outbound", playerMiddleLabel(false, 500.0, Units.METRIC, LoopMode.PING_PONG, 1, 0.25f))
        assertEquals("Lap 1 · Outbound", playerMiddleLabel(false, 500.0, Units.METRIC, LoopMode.PING_PONG, 1, 0.50f))
        assertEquals("Lap 1 · Returning", playerMiddleLabel(false, 500.0, Units.METRIC, LoopMode.PING_PONG, 1, 0.51f))
    }

    @Test
    fun shouldStackPinActionsAndFullDayLabelsSupportLargeFontAndTalkBack() {
        assertFalse(shouldStackPinActions(availableWidthDp = 360f, fontScale = 1.0f))
        assertFalse(shouldStackPinActions(availableWidthDp = 360f, fontScale = 1.4f))
        assertTrue(shouldStackPinActions(availableWidthDp = 360f, fontScale = 1.45f))
        assertTrue(shouldStackPinActions(availableWidthDp = 360f, fontScale = 2.0f))
        assertTrue(shouldStackPinActions(availableWidthDp = 280f, fontScale = 1.0f))
        assertFalse(shouldStackPinActions(availableWidthDp = Float.NaN, fontScale = Float.NaN))

        assertEquals(Format.DAYS.size, Format.FULL_DAYS.size)
        assertEquals("Monday", Format.FULL_DAYS.first())
        assertEquals("Sunday", Format.FULL_DAYS.last())
    }

    @Test
    fun decodePrefixBytesHandlesUtf8Utf16LeAndUtf16BeBomsForJsonClassification() {
        val backupJson = """{"format":"pinpoint-backup","version":1,"favorites":[]}"""
        val utf16LeBackup = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + backupJson.toByteArray(Charsets.UTF_16LE)
        assertEquals(SharedUriKind.BACKUP_JSON, classifyJsonPrefix(decodePrefixBytes(utf16LeBackup)))

        val geoJson = """{"type":"FeatureCollection","features":[]}"""
        val utf16BeGeo = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + geoJson.toByteArray(Charsets.UTF_16BE)
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix(decodePrefixBytes(utf16BeGeo)))

        val gpx = """<?xml version="1.0"?><gpx version="1.1"></gpx>"""
        val utf8BomGpx = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + gpx.toByteArray(Charsets.UTF_8)
        assertEquals(SharedUriKind.ROUTE_FILE, classifyJsonPrefix(decodePrefixBytes(utf8BomGpx)))

        // Odd trailing byte on UTF-16LE buffer does not throw or corrupt earlier tokens.
        assertEquals(SharedUriKind.BACKUP_JSON, classifyJsonPrefix(decodePrefixBytes(utf16LeBackup, utf16LeBackup.size - 1)))
        assertEquals("", decodePrefixBytes(ByteArray(0)))
    }

    @Test
    fun routineTimeColumnWidthAndClockSplittingPrevent2xFontClipping() {
        // 12-hour mode: inline at 1.0x/1.3x, stacked meridiem at >= 1.45x with compact width.
        assertEquals(64f, routineTimeColumnWidthDp(1.0f, is24Hour = false), 1e-3f)
        assertTrue(routineTimeColumnWidthDp(1.3f, is24Hour = false) >= 80f)
        assertEquals(84f, routineTimeColumnWidthDp(2.0f, is24Hour = false), 1e-3f)
        // 24-hour mode scales cleanly without excess width.
        assertEquals(52f, routineTimeColumnWidthDp(1.0f, is24Hour = true), 1e-3f)
        assertEquals(84f, routineTimeColumnWidthDp(2.0f, is24Hour = true), 1e-3f)
        assertEquals(64f, routineTimeColumnWidthDp(Float.NaN, is24Hour = false), 1e-3f)

        // Clock splitting handles ASCII space, narrow NBSP (\u202F), +1d day offsets, and 24h strings.
        assertEquals("8:00 AM" to null, splitClockLabel("8:00 AM", stackMeridiem = false))
        assertEquals("8:00" to "AM", splitClockLabel("8:00 AM", stackMeridiem = true))
        assertEquals("5:30" to "PM", splitClockLabel("5:30\u202FPM", stackMeridiem = true))
        assertEquals("12:30 PM" to "+1d", splitClockLabel("12:30 PM +1d", stackMeridiem = false))
        assertEquals("12:30" to "PM +1d", splitClockLabel("12:30 PM +1d", stackMeridiem = true))
        assertEquals("17:30" to null, splitClockLabel("17:30", stackMeridiem = true))
        assertEquals("17:30" to "+1d", splitClockLabel("17:30 +1d", stackMeridiem = true))
    }

    @Test
    fun shouldWrapSegmentedHandlesLargeFontCompactWidthsAndInvalidInputs() {
        // Normal 1.0x font on 360dp (316dp tray) & 411dp (365dp tray) phones: standard 2–4 option controls stay single-row.
        assertFalse(shouldWrapSegmented(2, maxLabelChars = 5, hasIcons = true, availableWidthDp = 316f, fontScale = 1.0f))
        assertFalse(shouldWrapSegmented(3, maxLabelChars = 8, hasIcons = false, availableWidthDp = 316f, fontScale = 1.0f))
        assertFalse(shouldWrapSegmented(3, maxLabelChars = 8, hasIcons = false, availableWidthDp = 365f, fontScale = 1.0f))
        assertFalse(shouldWrapSegmented(4, maxLabelChars = 6, hasIcons = false, availableWidthDp = 316f, fontScale = 1.0f))
        assertFalse(shouldWrapSegmented(4, maxLabelChars = 7, hasIcons = true, availableWidthDp = 316f, fontScale = 1.0f))
        assertFalse(shouldWrapSegmented(4, maxLabelChars = 7, hasIcons = true, availableWidthDp = 365f, fontScale = 1.0f))

        // At 2.0x font scale (including 411dp phones / 365dp tray): Overview / Streets / Maximum, 50–500 MB,
        // Drive / Transit / Walk / Cycle, Calm / Natural / Active, and Once / Loop / Ping-pong wrap cleanly.
        assertTrue(shouldWrapSegmented(3, maxLabelChars = 8, hasIcons = false, availableWidthDp = 316f, fontScale = 2.0f))
        assertTrue(shouldWrapSegmented(3, maxLabelChars = 8, hasIcons = false, availableWidthDp = 365f, fontScale = 2.0f))
        assertTrue(shouldWrapSegmented(4, maxLabelChars = 6, hasIcons = false, availableWidthDp = 316f, fontScale = 2.0f))
        assertTrue(shouldWrapSegmented(4, maxLabelChars = 6, hasIcons = false, availableWidthDp = 340f, fontScale = 2.0f))
        assertTrue(shouldWrapSegmented(4, maxLabelChars = 7, hasIcons = true, availableWidthDp = 316f, fontScale = 2.0f))
        assertTrue(shouldWrapSegmented(3, maxLabelChars = 7, hasIcons = false, availableWidthDp = 340f, fontScale = 2.0f))
        assertTrue(shouldWrapSegmented(3, maxLabelChars = 9, hasIcons = true, availableWidthDp = 316f, fontScale = 1.35f))

        // Compact 320dp phone (280dp tray) wraps 4-option icon controls even at 1.0x.
        assertTrue(shouldWrapSegmented(4, maxLabelChars = 7, hasIcons = true, availableWidthDp = 280f, fontScale = 1.0f))

        // Short 2-option (Pin / Route) and short 3-option (1 Hz / 2 Hz / 5 Hz) stay single-row even at 2.0x.
        assertFalse(shouldWrapSegmented(2, maxLabelChars = 5, hasIcons = true, availableWidthDp = 316f, fontScale = 2.0f))
        assertFalse(shouldWrapSegmented(3, maxLabelChars = 4, hasIcons = false, availableWidthDp = 290f, fontScale = 2.0f))

        // Guards degenerate / non-finite arguments safely.
        assertFalse(shouldWrapSegmented(1, maxLabelChars = 20, hasIcons = true, availableWidthDp = 200f, fontScale = 2.0f))
        assertFalse(shouldWrapSegmented(3, maxLabelChars = 8, hasIcons = false, availableWidthDp = Float.NaN, fontScale = 2.0f))
        assertFalse(shouldWrapSegmented(3, maxLabelChars = 8, hasIcons = false, availableWidthDp = 0f, fontScale = 2.0f))
    }

    @Test
    fun foldPostureStartHingeEdgeAndRightPaneStartRespectRtlBookSplit() {
        // Asymmetric vertical hinge on 840dp book foldable: left page = 360dp, hinge = 360..380dp, right page = 460dp.
        val fold = FoldPosture(verticalLeft = 360.dp, verticalRight = 380.dp)
        assertTrue(fold.hasBookSplit(840.dp))

        // LTR: start page is left (360dp), clearance to far side of hinge is 380dp.
        assertEquals(360.dp, fold.startHingeEdge(840.dp, rtl = false))
        assertEquals(380.dp, fold.startPaneClearance(840.dp, rtl = false))
        assertEquals(380.dp, rightPaneStart(840.dp, startInset = 0.dp, fold = fold, rtl = false))

        // RTL: start page is right (840 - 380 = 460dp), clearance past hinge from right edge is 840 - 360 = 480dp.
        assertEquals(460.dp, fold.startHingeEdge(840.dp, rtl = true))
        assertEquals(480.dp, fold.startPaneClearance(840.dp, rtl = true))
        assertEquals(480.dp, rightPaneStart(840.dp, startInset = 0.dp, fold = fold, rtl = true))

        // Flat posture returns null hinge edges and identical pane start in LTR and RTL.
        assertNull(FoldPosture.Flat.startHingeEdge(840.dp, rtl = true))
        assertEquals(
            rightPaneStart(840.dp, startInset = 12.dp, fold = FoldPosture.Flat, rtl = false),
            rightPaneStart(840.dp, startInset = 12.dp, fold = FoldPosture.Flat, rtl = true),
        )
    }

    @Test
    fun routineRangeArrowMirrorsDirectionForRtl() {
        assertEquals("→", routineRangeArrow(rtl = false))
        assertEquals("←", routineRangeArrow(rtl = true))
    }

    @Test
    fun dockSessionStateAndLivePillSnapshotStayEqualAcrossHighFrequencyJitterTicks() {
        val origin = paris
        val tick1 = MockState(
            run = RunState.RUNNING,
            mode = MoveMode.LINGER,
            name = "Office",
            origin = origin,
            position = LatLng(origin.lat + 0.00001, origin.lng),
            bearing = 15.0,
            speedMps = 1.15,
            lingerRadiusM = 50.0,
        )
        val tick2 = tick1.copy(
            position = LatLng(origin.lat + 0.00002, origin.lng + 0.00001),
            bearing = 88.0,
            speedMps = 1.18, // still rounds to 4 km/h in live pill and stays "Walking" in Linger dock
        )
        val tick3 = tick1.copy(
            position = LatLng(origin.lat + 0.00003, origin.lng),
            bearing = 140.0,
            speedMps = 1.50, // different speed, still walking inside area; Linger dock doesn't render raw speed
        )

        // Position/bearing/speed micro-changes during Linger produce equal dock & pill projections (zero recomposition).
        assertEquals(DockSessionState.from(tick1, Units.METRIC), DockSessionState.from(tick2, Units.METRIC))
        assertEquals(DockSessionState.from(tick1, Units.METRIC), DockSessionState.from(tick3, Units.METRIC))
        assertEquals(
            LivePillSnapshot.from(tick1, null, Units.METRIC),
            LivePillSnapshot.from(tick2, null, Units.METRIC),
        )

        // Real UI transitions (resting, paused, returning outside zone, or routine text change) emit distinct snapshots.
        val resting = tick2.copy(speedMps = 0.0)
        assertNotEquals(DockSessionState.from(tick2, Units.METRIC), DockSessionState.from(resting, Units.METRIC))

        val paused = tick2.copy(run = RunState.PAUSED)
        assertNotEquals(DockSessionState.from(tick2, Units.METRIC), DockSessionState.from(paused, Units.METRIC))
        assertNotEquals(
            LivePillSnapshot.from(tick2, null, Units.METRIC),
            LivePillSnapshot.from(paused, null, Units.METRIC),
        )

        val outsideZone = tick2.copy(position = LatLng(origin.lat + 0.002, origin.lng))
        assertTrue(DockSessionState.from(outsideZone, Units.METRIC).lingerReturning)
        assertFalse(DockSessionState.from(tick2, Units.METRIC).lingerReturning)

        // While a routine status string is shown, live speed ticks keep LivePillSnapshot unchanged.
        val routineStatus = RoutineStatus(Routine(id = "r1", name = "Day"), step = 0, text = "At Office until 17:00", staying = true)
        val movingA = tick1.copy(mode = MoveMode.ROUTE, speedMps = 5.0)
        val movingB = tick1.copy(mode = MoveMode.ROUTE, speedMps = 12.0, bearing = 210.0)
        assertEquals(
            LivePillSnapshot.from(movingA, routineStatus, Units.METRIC),
            LivePillSnapshot.from(movingB, routineStatus, Units.METRIC),
        )
    }

    @Test
    fun shouldPreferSharedTextRespectsTurkishLocaleAndCoordinatesStayDotDecimalInGermanLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val mapsLink = "https://maps.app.goo.gl/istanbul"
            assertTrue(shouldPreferSharedText("IMAGE/PNG", hasStream = true, text = mapsLink))
            assertTrue(shouldPreferSharedText("TEXT/PLAIN", hasStream = true, text = mapsLink))
            assertFalse(shouldPreferSharedText("APPLICATION/GPX+XML", hasStream = true, text = mapsLink))

            Locale.setDefault(Locale.GERMANY)
            assertEquals("48.8566, 2.3522", Format.coordinates(paris, digits = 4))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun shouldWrapStepActionsAndCachedRouteLengthMetersWorkAcrossScaleAndEdits() {
        assertFalse(shouldWrapStepActions(availableWidthDp = 320f, fontScale = 1.0f))
        assertFalse(shouldWrapStepActions(availableWidthDp = 280f, fontScale = 1.0f))
        assertTrue(shouldWrapStepActions(availableWidthDp = 279f, fontScale = 1.0f))
        assertTrue(shouldWrapStepActions(availableWidthDp = 340f, fontScale = 1.35f))
        assertTrue(shouldWrapStepActions(availableWidthDp = 340f, fontScale = 2.0f))
        assertFalse(shouldWrapStepActions(availableWidthDp = Float.NaN, fontScale = Float.NaN))

        val cache = HashMap<String, Pair<List<RoutePoint>, Double>>()
        val pathA = listOf(paris.toRoutePoint(), lyon.toRoutePoint())
        val pathB = listOf(paris.toRoutePoint(), marseille.toRoutePoint())
        val routeA = SavedRoute(id = "r1", name = "Short", path = pathA)

        val lenA1 = cachedRouteLengthMeters(cache, routeA)
        val lenA2 = cachedRouteLengthMeters(cache, routeA)
        assertEquals(lenA1, lenA2, 1e-6)
        assertTrue(lenA1 > 300_000.0)
        assertEquals(1, cache.size)

        // Updating route path invalidates cache entry by path identity and recomputes new length.
        val lenB = cachedRouteLengthMeters(cache, routeA.copy(path = pathB))
        assertTrue(lenB > lenA1)
        assertEquals(1, cache.size)

        // Empty-id transient routes compute without polluting cache.
        val transientLen = cachedRouteLengthMeters(cache, SavedRoute(id = "", name = "Temp", path = pathA))
        assertEquals(lenA1, transientLen, 1e-6)
        assertEquals(1, cache.size)
    }

    @Test
    fun onlyRoutesChangedByHandCountAsUnsaved() {
        fun drawn(vararg at: LatLng, id: String = "") = RouteDraft(id = id, stops = at.map { it.toRoutePoint() })
        val saved = listOf(drawn(paris, lyon, id = "r").toRoute("Trip"))
        assertFalse(isUnsaved(RouteDraft(), saved, null))
        assertTrue(isUnsaved(drawn(paris, lyon), emptyList(), null))
        assertFalse(isUnsaved(drawn(paris, lyon, id = "r"), saved, null))
        assertTrue(isUnsaved(drawn(paris, lyon, marseille, id = "r"), saved, saved.single().toDraft()))
        // Opened from history or a file and left as it was.
        assertFalse(isUnsaved(drawn(paris, marseille), saved, drawn(paris, marseille)))
    }

    @Test
    fun shortNamesAreSearchedWhereTwoLettersAreAWholeName() {
        for (name in listOf("東京", "서울", "なら", "Oslo", "Ulm")) assertTrue(name, isWorthSearching(name, submitted = false))
        for (name in listOf("", "O", "Au", "津")) assertFalse(name, isWorthSearching(name, submitted = false))
        for (name in listOf("Au", "津", "Y")) assertTrue(name, isWorthSearching(name, submitted = true))
        assertFalse(isWorthSearching("", submitted = true))
    }

    @Test
    fun aRouteSavedInStraightLinesDoesNotClaimToFollowRoads() {
        val stops = listOf(paris.toRoutePoint(), lyon.toRoutePoint())
        val straight = RoutePlanner.straight(stops)
        val saved = SavedRoute(id = "r", name = "Trip", stops = stops, path = straight, snap = true)
        assertFalse(saved.toDraft().snapped)
        assertTrue(saved.copy(path = straight + stops.last()).toDraft().snapped)
        assertFalse(saved.copy(path = straight + stops.last(), snap = false).toDraft().snapped)
        // Closed loops have one more leg.
        assertFalse(saved.copy(path = RoutePlanner.straight(stops + stops.first()), loop = LoopMode.LOOP).toDraft().snapped)
    }

    @Test
    fun aDrawnRouteSaysWhyItDoesNotFollowRoads() {
        val stops = listOf(paris.toRoutePoint(), lyon.toRoutePoint())
        val draft = RouteDraft(stops = stops, path = RoutePlanner.straight(stops))
        assertEquals("Finding the way…", routeDetail(draft, planning = true, noWay = null))
        assertEquals("Straight lines, roads are out of reach", routeDetail(draft, false, NoWay.OUT_OF_REACH))
        assertEquals("Straight lines, no road route found", routeDetail(draft, false, NoWay.NO_ROAD))
        assertEquals("Straight lines, too many stops to follow roads", routeDetail(draft, false, NoWay.TOO_MANY_STOPS))
        assertEquals("2 stops along roads", routeDetail(draft.copy(snapped = true), false, null))
        assertEquals("2 stops in straight lines", routeDetail(draft.copy(snap = false), false, null))
        assertEquals("1 stop placed", routeDetail(draft.copy(stops = stops.take(1)), false, null))
        assertEquals("Imported track", routeDetail(draft.copy(stops = emptyList(), track = stops), false, null))
    }

    @Test
    fun aRouteWaitingForItsRoadsLooksForThemAgain() {
        val stops = listOf(paris.toRoutePoint(), lyon.toRoutePoint())
        val straight = RoutePlanner.straight(stops)
        val saved = SavedRoute(id = "r", name = "Trip", stops = stops, path = straight, snap = true)
        assertTrue(lacksWay(saved.toDraft()))
        assertFalse("found", lacksWay(saved.copy(path = straight + stops.last()).toDraft()))
        assertFalse("meant to be straight", lacksWay(saved.copy(snap = false).toDraft()))
        assertFalse("nothing to connect", lacksWay(RouteDraft(stops = stops.take(1))))
    }

    @Test
    fun routesTooLargeForSavedStateGoToAFile() {
        val many = List(UiStateBundle.MAX_SAVED_DRAFT_STOPS + 1) { paris.toRoutePoint() }
        assertTrue(needsFile(RouteDraft(stops = many)))
        assertFalse(needsFile(RouteDraft(stops = many.drop(1))))
        assertTrue(needsFile(RouteDraft(track = many.take(2))))
    }

    @Test
    fun emptiedDraftForgetsTheRouteItCameFrom() {
        val stop = LatLng(40.0, -3.0).toRoutePoint()
        val open = RouteDraft(id = "r", name = "Commute", stops = listOf(stop), loop = LoopMode.LOOP, speedKmh = 20.0)
        assertEquals("r", open.orBlank().id)
        assertEquals("Commute", RouteDraft(id = "r", name = "Commute", track = listOf(stop, stop)).orBlank().name)
        val emptied = open.copy(stops = emptyList()).orBlank()
        assertEquals("", emptied.id)
        assertNull(emptied.name)
        assertEquals("what was set stays", LoopMode.LOOP, emptied.loop)
        assertEquals(20.0, emptied.speedKmh, 0.0)
    }

    @Test
    fun aDrawingIsToldFromARouteOfARoutine() {
        val a = LatLng(40.0, -3.0).toRoutePoint()
        val b = LatLng(40.1, -3.0).toRoutePoint()
        val draft = RouteDraft(stops = listOf(a, b), path = listOf(a, b))
        assertTrue(draft.isPlayedAs(draft.toRoute("Mine")))
        assertTrue("its speed was changed on the way", draft.isPlayedAs(draft.toRoute("Mine").copy(speedKmh = 60.0)))
        assertFalse(draft.isPlayedAs(SavedRoute("", "To work", track = listOf(a, b), path = listOf(a, b))))
    }

    @Test
    fun linesAreComparedByPlaceOnly() {
        val a = LatLng(40.0, -3.0).toRoutePoint()
        val b = LatLng(40.1, -3.0).toRoutePoint()
        val line = listOf(a, b)
        assertTrue(samePlaces(line, line))
        assertTrue(samePlaces(emptyList(), emptyList()))
        assertTrue("names and heights do not matter", samePlaces(line, listOf(a.copy(name = "Home", ele = 5.0), b)))
        assertFalse(samePlaces(line, listOf(b, a)))
        assertFalse(samePlaces(line, listOf(a)))
        assertFalse(samePlaces(line, listOf(a, b, a)))
        assertFalse(samePlaces(line, listOf(a, b.copy(lng = -3.1))))
    }

    @Test
    fun aPinGoesAlongWithTheFavoriteItShows() {
        val old = LatLng(40.0, -3.0)
        val home = Place("f1", "Home", LatLng(40.1, -3.1))
        val before = home.copy(name = "Flat", at = old)
        assertEquals(Pin(home.at, "Home", "f1"), Pin(old, "Some street 5", "f1").following(before, home))
        assertEquals("only the tags", Pin(home.at, "Home", "f1"), Pin(home.at, null, "f1").following(home, home))
    }

    @Test
    fun aWayBeingLookedUpServesThereAndBackToo() {
        val a = LatLng(40.0, -3.0).toRoutePoint()
        val b = LatLng(40.1, -3.0).toRoutePoint()
        val asked = RouteDraft(stops = listOf(a, b), loop = LoopMode.ONCE)
        assertTrue(stillAnswers(asked, asked.copy(loop = LoopMode.PING_PONG)))
        assertTrue(stillAnswers(asked.copy(loop = LoopMode.PING_PONG), asked))
        assertTrue(stillAnswers(asked, asked.copy(linger = true)))
        assertFalse("the way back is missing", stillAnswers(asked, asked.copy(loop = LoopMode.LOOP)))
        assertFalse(stillAnswers(asked, asked.copy(snap = false)))
        assertFalse(stillAnswers(asked, asked.copy(stops = listOf(b, a))))
    }

    @Test
    fun theStepJustChangedStaysOpen() {
        val done = Step(Place("", "Home", LatLng(40.0, -3.0)))
        val missing = Step()
        assertEquals("one was added", 5, expandedStep(List(6) { done }, 4, countBefore = 5, missingBefore = 0))
        assertEquals("another place for the fifth", 4, expandedStep(List(5) { done }, 4, countBefore = 5, missingBefore = 0))
        assertEquals("on to the next without a place", 2, expandedStep(listOf(done, done, missing), 1, countBefore = 3, missingBefore = 2))
        assertEquals("nothing was picked", 0, expandedStep(listOf(done, done, missing), 0, countBefore = 3, missingBefore = 1))
        assertEquals("a template", 1, expandedStep(listOf(done, missing, missing), null, countBefore = 0, missingBefore = 0))
        assertEquals("all of a template found", 0, expandedStep(listOf(done, done), null, countBefore = 0, missingBefore = 0))
        assertEquals("the first place", 0, expandedStep(listOf(done), null, countBefore = 0, missingBefore = 0))
        assertEquals("the last was removed", 1, expandedStep(listOf(done, done), 2, countBefore = 3, missingBefore = 0))
        assertNull(expandedStep(emptyList(), 0, countBefore = 1, missingBefore = 0))
        assertNull("all closed", expandedStep(listOf(done, done), null, countBefore = 2, missingBefore = 0))
    }

    @Test
    fun aPinFromASearchKeepsItsNameUntilTheFavoriteIsRenamedOrMoved() {
        val at = LatLng(48.86, 2.33)
        val before = Place("f1", "Work", at)
        val searched = Pin(at, "Musée du Louvre")
        assertEquals("only the tags", searched, searched.following(before, before.copy(tags = listOf("Paris"))))
        assertEquals(Pin(at, "Museum", "f1"), searched.following(before, before.copy(name = "Museum")))
        val moved = LatLng(48.87, 2.34)
        assertEquals(Pin(moved, "Work", "f1"), searched.following(before, before.copy(at = moved)))
    }

    @Test
    fun aPinShowsItsOwnFavoriteBeforeOneThatLiesThere() {
        val at = LatLng(48.86, 2.33)
        val own = Place("f1", "Home", at)
        val there = Place("f2", "Work", at)
        assertEquals(own, Pin(at, null, "f1").favoriteIn(listOf(there, own), there))
        assertEquals(there, Pin(at, "Musée").favoriteIn(listOf(own, there), there))
        assertEquals("its own was removed", there, Pin(at, null, "f1").favoriteIn(listOf(there), there))
        assertNull(Pin(at).favoriteIn(listOf(own), null))
    }

    @Test
    fun aWayForAnotherKindOfTravelIsLookedUpAgain() {
        val a = LatLng(40.0, -3.0).toRoutePoint()
        val b = LatLng(40.1, -3.0).toRoutePoint()
        val walk = RouteDraft(stops = listOf(a, b), snap = true, speedKmh = 5.0, path = listOf(a, b))
        val drive = walk.copy(speedKmh = 60.0)
        assertFalse("footpaths are no way to drive", stillAnswers(walk, drive))
        assertTrue("a little faster on foot", stillAnswers(walk, walk.copy(speedKmh = 5.5)))
        assertTrue(needsNewWay(walk, drive))
        // Back on foot, but what was found meanwhile had been turned down.
        assertTrue(needsNewWay(walk, walk))
        val found = walk.copy(path = listOf(a, LatLng(40.05, -3.1).toRoutePoint(), b), snapped = true)
        assertFalse(needsNewWay(found, found))
        assertTrue(needsNewWay(found, found.copy(loop = LoopMode.LOOP)))
        assertFalse("straight lines stay as they are", needsNewWay(walk.copy(snap = false), drive.copy(snap = false)))
    }

    @Test
    fun theRoutineEditorIsLeftAndFoundAtTheSamePlace() {
        val done = Step(Place("", "Home", LatLng(40.0, -3.0)))
        val editor = RoutineEditorState.of(Routine(steps = List(3) { done }))
        assertEquals(0, editor.open)
        editor.onStepsChanged(List(4) { done })
        assertEquals("the one just added", 3, editor.open)

        val saved = with(RoutineEditorState.Saver) { SaverScope { true }.save(editor) }!!
        val again = RoutineEditorState.Saver.restore(saved)!!
        again.onStepsChanged(List(4) { done })
        assertEquals("nothing changed while folding", 3, again.open)

        again.open = null
        val closed = RoutineEditorState.Saver.restore(with(RoutineEditorState.Saver) { SaverScope { true }.save(again) }!!)!!
        assertNull(closed.open)
        assertNull(RoutineEditorState.of(null).open)
        assertEquals("the first to fill in", 1, RoutineEditorState.of(Routine(steps = listOf(done, Step()))).open)
    }

    @Test
    fun mapTapPrefersSearchPickerAndIgnoresTapsWhileOpeningOrOtherScreensDocked() {
        // Active Search picker beside the map on a wide screen wins over directions and route editing.
        assertEquals(
            MapTapAction.PICK_PLACE,
            resolveMapTapAction(picking = true, screen = Screen.SEARCH, opening = false, directionsOpen = true, tab = PanelTab.ROUTE, routeActive = false, hitStop = true),
        )
        assertEquals(
            MapTapAction.PICK_PLACE,
            resolveMapTapAction(picking = true, screen = Screen.SEARCH, opening = false, directionsOpen = false, tab = PanelTab.PIN, routeActive = true, hitStop = false),
        )
        // While a shared link is resolving, map taps are ignored even if picking is still set.
        assertNull(
            resolveMapTapAction(picking = true, screen = Screen.SEARCH, opening = true, directionsOpen = false, tab = PanelTab.PIN, routeActive = false, hitStop = false),
        )
        assertNull(
            resolveMapTapAction(picking = false, screen = Screen.MAP, opening = true, directionsOpen = false, tab = PanelTab.PIN, routeActive = false, hitStop = false),
        )
        // When another screen is docked beside the map on a foldable, taps do not drop pins or edit hidden routes.
        for (docked in listOf(Screen.SEARCH, Screen.LIBRARY, Screen.ROUTINE, Screen.SETTINGS)) {
            assertNull(
                resolveMapTapAction(picking = false, screen = docked, opening = false, directionsOpen = true, tab = PanelTab.ROUTE, routeActive = false, hitStop = true),
            )
            assertNull(
                resolveMapTapAction(picking = false, screen = docked, opening = false, directionsOpen = false, tab = PanelTab.PIN, routeActive = false, hitStop = false),
            )
        }
        // On Screen.MAP, directions > route editing (select stop > add stop) > pin drop.
        assertEquals(
            MapTapAction.DIRECTIONS_END,
            resolveMapTapAction(picking = false, screen = Screen.MAP, opening = false, directionsOpen = true, tab = PanelTab.ROUTE, routeActive = false, hitStop = true),
        )
        assertEquals(
            MapTapAction.SELECT_STOP,
            resolveMapTapAction(picking = false, screen = Screen.MAP, opening = false, directionsOpen = false, tab = PanelTab.ROUTE, routeActive = false, hitStop = true),
        )
        assertEquals(
            MapTapAction.ADD_STOP,
            resolveMapTapAction(picking = false, screen = Screen.MAP, opening = false, directionsOpen = false, tab = PanelTab.ROUTE, routeActive = false, hitStop = false),
        )
        assertNull(
            resolveMapTapAction(picking = false, screen = Screen.MAP, opening = false, directionsOpen = false, tab = PanelTab.ROUTE, routeActive = true, hitStop = true),
        )
        assertEquals(
            MapTapAction.DROP_PIN,
            resolveMapTapAction(picking = false, screen = Screen.MAP, opening = false, directionsOpen = false, tab = PanelTab.PIN, routeActive = true, hitStop = false),
        )
    }

    @Test
    fun reverseGeocodeOnlyNamesUnnamedUnmovedFavorite() {
        val unnamed = Place("f1", UNNAMED, paris)
        assertTrue(shouldApplyFavoriteName(listOf(unnamed), "f1", paris))
        assertTrue(shouldApplyFavoriteName(listOf(unnamed.copy(tags = listOf("Work"))), "f1", paris))
        assertFalse(shouldApplyFavoriteName(listOf(unnamed.copy(name = "Home")), "f1", paris))
        assertFalse(shouldApplyFavoriteName(listOf(unnamed.copy(at = lyon)), "f1", paris))
        assertFalse(shouldApplyFavoriteName(emptyList(), "f1", paris))
        assertFalse(shouldApplyFavoriteName(listOf(Place("f2", UNNAMED, paris)), "f1", paris))
    }

    @Test
    fun savedHybridTrackWithSingleSnappedStopStaysSnappedAndMergesPlaybackChangesAcrossRestore() {
        val p1 = paris.toRoutePoint()
        val p2 = lyon.toRoutePoint()
        val p3 = marseille.toRoutePoint()
        val roadMid = LatLng(44.5, 5.1).toRoutePoint()

        // Saved track + 1 snapped stop: toDraft() keeps snapped = true (regression for stops.size > 1 bug).
        val savedHybrid = SavedRoute(
            id = "h1",
            name = "Hybrid",
            stops = listOf(p3),
            track = listOf(p1, p2),
            path = listOf(p1, p2, roadMid, p3),
            snap = true,
            loop = LoopMode.ONCE,
            speedKmh = 5.0,
        )
        val restoredHybrid = savedHybrid.toDraft()
        assertTrue(restoredHybrid.snapped)
        assertFalse(lacksWay(restoredHybrid))
        assertEquals("Hybrid", routeDetail(restoredHybrid, planning = false, noWay = null))

        // Unsnapped hybrid track + 1 stop still needs road lookup.
        val unsnappedHybrid = restoredHybrid.copy(
            path = listOf(p1, p2) + RoutePlanner.straight(listOf(p2, p3)).drop(1),
            snapped = false,
        )
        assertTrue(lacksWay(unsnappedHybrid))
        assertTrue(needsNewWay(unsnappedHybrid, unsnappedHybrid))
        assertFalse(needsNewWay(unsnappedHybrid, unsnappedHybrid.copy(snap = false)))
        assertFalse(needsNewWay(restoredHybrid, restoredHybrid.copy(loop = LoopMode.PING_PONG)))

        // Track-only ONCE draft never needs road lookup.
        val trackOnly = RouteDraft(track = listOf(p1, p2), path = listOf(p1, p2), snap = true, snapped = false)
        assertFalse(lacksWay(trackOnly))

        // mergeRestoredDraft preserves playback-option toggles made on the placeholder while loading from disk.
        val placeholder = RouteDraft()
        val toggledLoop = placeholder.copy(loop = LoopMode.LOOP, linger = true)
        val merged = requireNotNull(mergeRestoredDraft(restoredHybrid, placeholder, toggledLoop))
        assertEquals(LoopMode.LOOP, merged.loop)
        assertTrue(merged.linger)
        assertEquals(restoredHybrid.track, merged.track)
        assertFalse("changing ONCE -> LOOP invalidates old snapped path for deferred replan", merged.snapped)
        assertTrue(lacksWay(merged))

        // Changing only linger/realistic preserves the snapped path without replanning.
        val toggledLinger = placeholder.copy(linger = true, realistic = false)
        val mergedLinger = requireNotNull(mergeRestoredDraft(restoredHybrid, placeholder, toggledLinger))
        assertTrue(mergedLinger.snapped)
        assertEquals(restoredHybrid.path, mergedLinger.path)
        assertTrue(mergedLinger.linger)
        assertFalse(mergedLinger.realistic)

        // Changing snap off or on during disk load resets snapped and straightens/queues road lookup.
        val toggledSnapOff = placeholder.copy(snap = false)
        val mergedSnapOff = requireNotNull(mergeRestoredDraft(restoredHybrid, placeholder, toggledSnapOff))
        assertFalse(mergedSnapOff.snap)
        assertFalse(mergedSnapOff.snapped)
        assertFalse(lacksWay(mergedSnapOff))
        val straightLoaded = restoredHybrid.copy(snap = false, snapped = false, path = listOf(p1, p2) + RoutePlanner.straight(listOf(p2, p3)).drop(1))
        val toggledSnapOn = placeholder.copy(snap = false).let { base ->
            requireNotNull(mergeRestoredDraft(straightLoaded, base, base.copy(snap = true)))
        }
        assertTrue(toggledSnapOn.snap)
        assertFalse(toggledSnapOn.snapped)
        assertTrue(lacksWay(toggledSnapOn))

        // If the user started drawing new stops before disk load returned, the user's new draft wins.
        val userEdited = placeholder.copy(stops = listOf(p1))
        assertNull(mergeRestoredDraft(restoredHybrid, placeholder, userEdited))
    }

    @Test
    fun currentLocationProviderRespectsCoarseOnlyPermissionAndSdkLevel() {
        val gpsAndNet = listOf("gps", "network", "passive")
        val gpsOnly = listOf("gps", "passive")
        val withFused = listOf("fused", "gps", "network", "passive")

        // Coarse-only never selects GPS (which throws SecurityException without ACCESS_FINE_LOCATION).
        assertEquals("network", selectCurrentLocationProvider(gpsAndNet, hasFine = false, sdkInt = 30))
        assertEquals("network", selectCurrentLocationProvider(gpsAndNet, hasFine = false, sdkInt = 35))
        assertNull(selectCurrentLocationProvider(gpsOnly, hasFine = false, sdkInt = 30))
        assertNull(selectCurrentLocationProvider(gpsOnly, hasFine = false, sdkInt = 35))
        assertEquals("fused", selectCurrentLocationProvider(withFused, hasFine = false, sdkInt = 31))
        assertEquals("network", selectCurrentLocationProvider(withFused, hasFine = false, sdkInt = 30))

        // Fine permission prefers fused on API 31+, GPS otherwise, and never passive.
        assertEquals("fused", selectCurrentLocationProvider(withFused, hasFine = true, sdkInt = 31))
        assertEquals("gps", selectCurrentLocationProvider(withFused, hasFine = true, sdkInt = 30))
        assertEquals("gps", selectCurrentLocationProvider(gpsOnly, hasFine = true, sdkInt = 35))
        assertNull(selectCurrentLocationProvider(listOf("passive"), hasFine = true, sdkInt = 35))

        // Narrower docks stack pin actions at 1.25x-1.44x while 360dp@1.4x remains inline.
        assertTrue(shouldStackPinActions(308f, 1.35f))
        assertTrue(shouldStackPinActions(330f, 1.4f))
        assertFalse(shouldStackPinActions(360f, 1.4f))
    }

    @Test
    fun sessionBarStacksOnlyWhenItsTextWouldNotFitBesideTheButtons() {
        assertFalse("dock beside the map on a foldable", shouldStackSessionBar(285f, 1f))
        assertFalse("phone", shouldStackSessionBar(360f, 1.4f))
        assertTrue(shouldStackSessionBar(360f, 1.45f))
        assertTrue(shouldStackSessionBar(285f, 1.3f))
        assertTrue(shouldStackSessionBar(230f, 0.85f))
    }
}
