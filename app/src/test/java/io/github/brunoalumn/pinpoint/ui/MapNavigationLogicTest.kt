package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.MapLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
