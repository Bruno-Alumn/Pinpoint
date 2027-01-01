package io.github.brunoalumn.pinpoint.ui

import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.map.DirectionMarker
import io.github.brunoalumn.pinpoint.map.DirectionMarkerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectionsStopsTest {

    private val paris = Endpoint("Paris", LatLng(48.8566, 2.3522))
    private val dijon = Endpoint("Dijon", LatLng(47.3220, 5.0415))
    private val beaune = Endpoint("Beaune", LatLng(47.0260, 4.8400))
    private val lyon = Endpoint("Lyon", LatLng(45.7640, 4.8357))
    private val valence = Endpoint("Valence", LatLng(44.9334, 4.8924))
    private val marseille = Endpoint("Marseille", LatLng(43.2965, 5.3698))

    @Test
    fun addStopInsertsBeforeDestinationAndAvoidsStackingEmptyRows() {
        val two = listOf<Endpoint?>(paris, lyon)
        val three = DirectionsStops.addStop(two)
        assertEquals(listOf(paris, null, lyon), three)

        // Cannot stack a second empty intermediate stop before filling the first.
        assertFalse(DirectionsStops.canAddStop(three))
        assertEquals(three, DirectionsStops.addStop(three))

        // Filling the empty stop re-enables adding more stops up to MAX_STOPS.
        val filledThree = DirectionsStops.setAt(three, 1, dijon)
        assertTrue(DirectionsStops.canAddStop(filledThree))
        assertEquals(listOf(paris, dijon, null, lyon), DirectionsStops.addStop(filledThree))
    }

    @Test
    fun addStopAppendsWhenDestinationIsEmptyAndEnforcesMaxStops() {
        val noDest = listOf<Endpoint?>(paris, null)
        assertEquals(listOf(paris, null, null), DirectionsStops.addStop(noDest))

        val full = listOf<Endpoint?>(paris, dijon, beaune, lyon, valence, marseille)
        assertEquals(DirectionsStops.MAX_STOPS, full.size)
        assertFalse(DirectionsStops.canAddStop(full))
        assertEquals(full, DirectionsStops.addStop(full))
    }

    @Test
    fun tapAtFillsFirstEmptySlotThenUpdatesDestination() {
        val empty = DirectionsStops.default()
        val withOrigin = DirectionsStops.tapAt(empty, paris)
        assertEquals(listOf(paris, null), withOrigin)

        val withDest = DirectionsStops.tapAt(withOrigin, lyon)
        assertEquals(listOf(paris, lyon), withDest)

        // After adding an empty intermediate stop, map tap fills that middle slot!
        val withBlankStop = DirectionsStops.addStop(withDest)
        val withMiddle = DirectionsStops.tapAt(withBlankStop, dijon)
        assertEquals(listOf(paris, dijon, lyon), withMiddle)

        // Once all slots are filled, a map tap moves the destination.
        assertEquals(listOf(paris, dijon, marseille), DirectionsStops.tapAt(withMiddle, marseille))
    }

    @Test
    fun moveRemoveAndReversePreserveInvariants() {
        val stops = listOf<Endpoint?>(paris, dijon, lyon, marseille)

        // Move intermediate stop up to become origin.
        assertEquals(listOf(dijon, paris, lyon, marseille), DirectionsStops.move(stops, 1, 0))
        // Move intermediate stop down to become destination.
        assertEquals(listOf(paris, dijon, marseille, lyon), DirectionsStops.move(stops, 2, 3))
        // Out of bounds / no-op moves do nothing.
        assertEquals(stops, DirectionsStops.move(stops, 1, 1))
        assertEquals(stops, DirectionsStops.move(stops, -1, 0))
        assertEquals(stops, DirectionsStops.move(stops, 0, 99))

        // Reverse flips entire order.
        assertEquals(listOf(marseille, lyon, dijon, paris), DirectionsStops.reverse(stops))

        // Remove down to 2 stops works; cannot drop below 2 stops.
        val three = DirectionsStops.removeAt(stops, 1)
        assertEquals(listOf(paris, lyon, marseille), three)
        val two = DirectionsStops.removeAt(three, 0)
        assertEquals(listOf(lyon, marseille), two)
        assertEquals(two, DirectionsStops.removeAt(two, 0))
    }

    @Test
    fun resolveOnOpenPreservesMultiStopPlanFromRouteTabAndResetsFromPinTab() {
        val existing = listOf<Endpoint?>(paris, dijon, lyon)

        // Reopening Directions from Route tab keeps intermediate stops intact.
        val fromRoute = DirectionsStops.resolveOnOpen(
            tab = PanelTab.ROUTE,
            pin = null,
            mapCenter = marseille.at,
            favoriteAtCenter = null,
            here = null,
            current = existing,
            following = false,
        )
        assertEquals(existing, fromRoute)

        // Reopening Directions from Route tab with empty origin fills origin from live mock while keeping stops.
        val fromRouteEmptyOrigin = DirectionsStops.resolveOnOpen(
            tab = PanelTab.ROUTE,
            pin = null,
            mapCenter = marseille.at,
            favoriteAtCenter = null,
            here = paris,
            current = listOf(null, dijon, lyon),
            following = false,
        )
        assertEquals(listOf(paris, dijon, lyon), fromRouteEmptyOrigin)

        // Opening Directions from a dropped pin starts a fresh 2-stop plan to that pin.
        val fromPin = DirectionsStops.resolveOnOpen(
            tab = PanelTab.PIN,
            pin = Pin(marseille.at, "Marseille"),
            mapCenter = lyon.at,
            favoriteAtCenter = null,
            here = paris,
            current = existing,
            following = false,
        )
        assertEquals(listOf(paris, marseille), fromPin)
    }

    @Test
    fun readyCoordsAndNameMatchingHandlePartialAndUnnamedStops() {
        val unnamed = Endpoint(null, dijon.at)
        val incomplete = listOf<Endpoint?>(paris, null, lyon)
        assertNull(DirectionsStops.readyCoords(incomplete))

        val complete = listOf<Endpoint?>(paris, unnamed, lyon)
        assertEquals(listOf(paris.at, dijon.at, lyon.at), DirectionsStops.readyCoords(complete))

        assertEquals(listOf(dijon.at), DirectionsStops.unnamed(complete))
        val named = DirectionsStops.nameMatching(complete, dijon.at, "Dijon")
        assertEquals(listOf(paris, dijon, lyon), named)
        // Does not overwrite already-named endpoints.
        assertEquals(named, DirectionsStops.nameMatching(named, paris.at, "Other"))
    }

    @Test
    fun mapMarkersAssignOriginNumberedStopsAndDestinationAccurately() {
        val partial = listOf<Endpoint?>(null, dijon, null, lyon)
        assertEquals(
            listOf(
                DirectionMarker(dijon.at, DirectionMarkerKind.STOP, stopNumber = 1),
                DirectionMarker(lyon.at, DirectionMarkerKind.DESTINATION, stopNumber = 0),
            ),
            DirectionsStops.mapMarkers(partial),
        )

        val full = listOf<Endpoint?>(paris, dijon, beaune, lyon)
        assertEquals(
            listOf(
                DirectionMarker(paris.at, DirectionMarkerKind.ORIGIN, stopNumber = 0),
                DirectionMarker(dijon.at, DirectionMarkerKind.STOP, stopNumber = 1),
                DirectionMarker(beaune.at, DirectionMarkerKind.STOP, stopNumber = 2),
                DirectionMarker(lyon.at, DirectionMarkerKind.DESTINATION, stopNumber = 0),
            ),
            DirectionsStops.mapMarkers(full),
        )
    }

    @Test
    fun displayCopyAndBarHeightAdaptToStopCount() {
        assertEquals("Paris to Lyon", DirectionsStops.routeName(listOf(paris, lyon), "Dropped pin"))
        assertEquals("Paris to Lyon via Dijon", DirectionsStops.routeName(listOf(paris, dijon, lyon), "Dropped pin"))
        assertEquals("Paris to Marseille (2 stops)", DirectionsStops.routeName(listOf(paris, dijon, lyon, marseille), "Dropped pin"))

        assertEquals("Via A-6", DirectionsStops.roadOptionTitle(listOf(paris, lyon), "Drive", "A-6"))
        assertEquals("Drive", DirectionsStops.roadOptionTitle(listOf(paris, lyon), "Drive", ""))
        assertEquals("Via Dijon", DirectionsStops.roadOptionTitle(listOf(paris, dijon, lyon), "Drive", "A-6"))
        assertEquals("Via Dijon, Beaune", DirectionsStops.roadOptionTitle(listOf(paris, dijon, beaune, lyon), "Drive", "A-6"))
        assertEquals("Via Dijon + 2 more", DirectionsStops.roadOptionTitle(listOf(paris, dijon, beaune, lyon, marseille), "Drive", "A-6"))

        assertEquals("Choose a stop", DirectionsStops.idlePrompt(listOf(paris, null, lyon)).first)
        assertEquals("Choose where to start", DirectionsStops.idlePrompt(listOf(null, lyon)).first)
        assertEquals("Choose where to go", DirectionsStops.idlePrompt(listOf(paris, null)).first)
        assertEquals("Choose two places", DirectionsStops.idlePrompt(DirectionsStops.default()).first)

        assertEquals("Choose a stop", DirectionsStops.slotHint(1, 3))
        assertEquals("Choose stop 2", DirectionsStops.slotHint(2, 4))

        assertEquals(128.dp, directionsBarHeight(2))
        assertEquals(173.dp, directionsBarHeight(3))
        assertEquals(218.dp, directionsBarHeight(4))
        // Capped at 4 visible rows before scrolling.
        assertEquals(directionsBarHeight(4), directionsBarHeight(6))
    }

    @Test
    fun namingOrderPrioritizesNewestDeduplicatesAndHandlesDuplicateCoords() {
        val unnamedParis = Endpoint(null, paris.at)
        val unnamedLyon = Endpoint(null, lyon.at)
        val stops = listOf<Endpoint?>(unnamedParis, dijon, unnamedLyon, unnamedParis)

        assertEquals(listOf(lyon.at, paris.at), DirectionsStops.namingOrder(stops, newest = lyon.at))
        assertEquals(listOf(paris.at, lyon.at), DirectionsStops.namingOrder(stops, newest = null))
        assertEquals(emptyList<LatLng>(), DirectionsStops.namingOrder(listOf(paris, lyon), newest = null))

        // Duplicate coordinate slots: naming fills all unnamed matches while preserving named slots.
        val namedBoth = DirectionsStops.nameMatching(listOf(unnamedParis, dijon, unnamedParis), paris.at, "Paris")
        assertEquals(listOf(paris, dijon, paris), namedBoth)
        val keepExisting = DirectionsStops.nameMatching(listOf(paris.copy(name = "Home"), unnamedParis), paris.at, "Paris")
        assertEquals(listOf(paris.copy(name = "Home"), paris), keepExisting)
    }

    @Test
    fun resolveOnOpenNormalizeAndRoadOptionTitleHandleEdgeCases() {
        // Focused live mock collapses an existing multi-stop plan to [here, dest] or [here, null] when within 5 m.
        assertEquals(
            listOf(paris, lyon),
            DirectionsStops.resolveOnOpen(
                tab = PanelTab.PIN,
                pin = null,
                mapCenter = paris.at,
                favoriteAtCenter = null,
                here = paris,
                current = listOf(beaune, dijon, lyon),
                following = true,
            ),
        )
        assertEquals(
            listOf(paris, null),
            DirectionsStops.resolveOnOpen(
                tab = PanelTab.PIN,
                pin = null,
                mapCenter = paris.at,
                favoriteAtCenter = null,
                here = paris,
                current = listOf(beaune, dijon, paris),
                following = true,
            ),
        )
        // Pin tab with no live mock keeps existing origin when >5 m away and drops it when same spot.
        assertEquals(
            listOf(paris, marseille),
            DirectionsStops.resolveOnOpen(
                tab = PanelTab.PIN,
                pin = Pin(marseille.at, "Marseille"),
                mapCenter = lyon.at,
                favoriteAtCenter = null,
                here = null,
                current = listOf(paris, lyon),
                following = false,
            ),
        )
        assertEquals(
            listOf(null, marseille),
            DirectionsStops.resolveOnOpen(
                tab = PanelTab.PIN,
                pin = Pin(marseille.at, "Marseille"),
                mapCenter = lyon.at,
                favoriteAtCenter = null,
                here = null,
                current = listOf(marseille, lyon),
                following = false,
            ),
        )
        // Route tab keeps an existing origin, or fills null origin with live mock while clearing same-spot destination.
        assertEquals(
            listOf(beaune, dijon, lyon),
            DirectionsStops.resolveOnOpen(
                tab = PanelTab.ROUTE,
                pin = null,
                mapCenter = paris.at,
                favoriteAtCenter = null,
                here = paris,
                current = listOf(beaune, dijon, lyon),
                following = false,
            ),
        )
        assertEquals(
            listOf(lyon, dijon, null),
            DirectionsStops.resolveOnOpen(
                tab = PanelTab.ROUTE,
                pin = null,
                mapCenter = paris.at,
                favoriteAtCenter = null,
                here = lyon,
                current = listOf(null, dijon, lyon),
                following = false,
            ),
        )

        assertEquals(listOf(null, null), DirectionsStops.normalize(emptyList()))
        assertEquals(listOf(paris, null), DirectionsStops.normalize(listOf(paris)))
        assertEquals(DirectionsStops.MAX_STOPS, DirectionsStops.normalize(List(8) { paris }).size)

        assertEquals("1 stop", DirectionsStops.roadOptionTitle(listOf(paris, Endpoint(null, dijon.at), lyon), "Drive", "A-6"))
        assertEquals(
            "2 stops",
            DirectionsStops.roadOptionTitle(listOf(paris, Endpoint(null, dijon.at), Endpoint(null, beaune.at), lyon), "Drive", "A-6"),
        )
        assertEquals(
            "Via Beaune + 1 more",
            DirectionsStops.roadOptionTitle(listOf(paris, Endpoint(null, dijon.at), beaune, lyon), "Drive", "A-6"),
        )
    }
}
