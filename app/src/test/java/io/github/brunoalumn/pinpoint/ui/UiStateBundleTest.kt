package io.github.brunoalumn.pinpoint.ui

import io.github.brunoalumn.pinpoint.net.RoutePlanner
import androidx.lifecycle.SavedStateHandle
import io.github.brunoalumn.pinpoint.auto.AtEnd
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.auto.Travel
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.toRoutePoint
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.data.Pace
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStateBundleTest {

    private val madrid = LatLng(40.4168, -3.7038)
    private val paris = LatLng(48.8566, 2.3522)
    private val lyon = LatLng(45.7640, 4.8357)

    @Test
    fun emptySavedStateHandleReturnsNull() {
        assertNull(UiStateBundle.restore(SavedStateHandle()))
    }

    @Test
    fun roundTripPreservesCompactUiState() {
        val handle = SavedStateHandle()
        val original = SavedUiState(
            screen = Screen.LIBRARY,
            tab = PanelTab.ROUTE,
            shelf = Shelf.ROUTINES,
            mapFavoriteTag = "Work",
            query = "Retiro Park",
            pin = Pin(madrid, "Puerta del Sol"),
            draftId = "route-42",
            draftName = "Morning Loop",
            draftStops = listOf(madrid.toRoutePoint(), paris.toRoutePoint()),
            draftSnap = false,
            draftLoop = LoopMode.PING_PONG,
            draftSpeedKmh = 18.5,
            draftRealistic = false,
            draftLinger = true,
            directionsOpen = true,
            directionsMode = DirectionsMode.CYCLE,
            waypoints = listOf(
                Endpoint("Start", madrid),
                null,
                Endpoint("Via", lyon),
                Endpoint("End", paris),
            ),
        )

        UiStateBundle.save(handle, original)
        val restored = requireNotNull(UiStateBundle.restore(handle))
        assertEquals(original, restored)
    }

    @Test
    fun routineScreenNeverRestoresWithNullRoutineDraft() {
        val handle = SavedStateHandle()
        UiStateBundle.save(handle, SavedUiState(screen = Screen.ROUTINE))
        assertEquals(Screen.MAP, requireNotNull(UiStateBundle.restore(handle)).screen)

        // Even if corrupted directly in the bundle, Screen.ROUTINE and unknown enum names fall back safely.
        handle["ui_screen"] = Screen.ROUTINE.name
        handle["ui_tab"] = "NON_EXISTENT_TAB"
        handle["ui_shelf"] = "NON_EXISTENT_SHELF"
        handle["ui_draft_loop"] = "NON_EXISTENT_LOOP"
        handle["ui_dir_mode"] = "NON_EXISTENT_MODE"
        val restored = requireNotNull(UiStateBundle.restore(handle))
        assertEquals(Screen.MAP, restored.screen)
        assertEquals(PanelTab.PIN, restored.tab)
        assertEquals(Shelf.FAVORITES, restored.shelf)
        assertEquals(LoopMode.ONCE, restored.draftLoop)
        assertEquals(DirectionsMode.WALK, restored.directionsMode)
    }

    @Test
    fun boundsStopsQuerySpeedAndRejectsInvalidCoordinates() {
        val handle = SavedStateHandle()
        val oversizedStops = List(120) { i -> LatLng(40.0 + i * 0.001, -3.7).toRoutePoint() }
        val longQuery = "a".repeat(2_000)

        UiStateBundle.save(
            handle,
            SavedUiState(
                query = longQuery,
                pin = Pin(LatLng(Double.NaN, -3.7), "Broken"),
                draftStops = listOf(LatLng(999.0, 0.0).toRoutePoint()) + oversizedStops,
                draftSpeedKmh = Double.POSITIVE_INFINITY,
                waypoints = listOf(
                    Endpoint("Bad", LatLng(95.0, 200.0)),
                    Endpoint("Good", paris),
                ),
            ),
        )

        val restored = requireNotNull(UiStateBundle.restore(handle))
        assertNull(restored.pin)
        assertEquals(UiStateBundle.MAX_SAVED_DRAFT_STOPS, restored.draftStops.size)
        assertEquals(UiStateBundle.MAX_SAVED_QUERY_CHARS, restored.query.length)
        assertEquals(Pace.WALK.kmh, restored.draftSpeedKmh, 1e-6)
        assertNull(restored.waypoints[0])
        assertEquals(Endpoint("Good", paris), restored.waypoints[1])

        // Incremental saveQuery also enforces the query length bound.
        UiStateBundle.saveQuery(handle, "b".repeat(1_000))
        val afterQuery = requireNotNull(UiStateBundle.restore(handle))
        assertEquals(UiStateBundle.MAX_SAVED_QUERY_CHARS, afterQuery.query.length)
        assertTrue(afterQuery.query.all { it == 'b' })
    }

    @Test
    fun sanitizeExportFileNameStripsDotfilesUnsafeCharsAndCapsLength() {
        assertEquals("Morning Run Madrid", sanitizeExportFileName("Morning Run · Madrid"))
        assertEquals("hidden", sanitizeExportFileName(".hidden"))
        assertEquals("route", sanitizeExportFileName("..."))
        assertEquals("secret", sanitizeExportFileName("../secret"))
        assertEquals("Route", sanitizeExportFileName("Route..."))
        assertEquals("route", sanitizeExportFileName("   ///   "))

        val longName = "A".repeat(120)
        assertEquals(64, sanitizeExportFileName(longName).length)
        assertFalse(sanitizeExportFileName("..foo").startsWith('.'))
    }

    @Test
    fun savedTrackRouteRehydratesFromLibraryAndOrphanedDraftIdsAreCleared() {
        val track = listOf(madrid.toRoutePoint(), lyon.toRoutePoint(), paris.toRoutePoint())
        val savedGpx = SavedRoute(
            id = "r1",
            name = "Alpine Hike",
            track = track,
            path = track,
            loop = LoopMode.ONCE,
            speedKmh = 6.0,
        )

        // 1. Saved GPX/Directions track route (track-only, no user stops): rehydrates full track from Library.
        val handle1 = SavedStateHandle()
        UiStateBundle.save(
            handle1,
            SavedUiState(
                draftId = savedGpx.id,
                draftName = savedGpx.name,
                draftStops = emptyList(),
                draftHasTrack = true,
                draftLoop = LoopMode.PING_PONG,
                draftSpeedKmh = 9.0,
            ),
        )
        val restored1 = requireNotNull(UiStateBundle.restore(handle1))
        val rehydrated = UiStateBundle.buildRestoredDraft(restored1, listOf(savedGpx))
        assertEquals("r1", rehydrated.id)
        assertEquals("Alpine Hike", rehydrated.name)
        assertEquals(track, rehydrated.track)
        assertEquals(track, rehydrated.path)
        assertEquals(LoopMode.PING_PONG, rehydrated.loop)
        assertEquals(9.0, rehydrated.speedKmh, 1e-6)

        // 2. If the saved route was deleted from Library (or never saved), empty draft NEVER keeps a stale id/name.
        val deletedDraft = UiStateBundle.buildRestoredDraft(restored1, emptyList())
        assertEquals("", deletedDraft.id)
        assertNull(deletedDraft.name)
        assertTrue(deletedDraft.isEmpty)

        // 3. Hybrid edited track (track + appended stops): never persists or restores saved route id/name.
        val handle2 = SavedStateHandle()
        UiStateBundle.save(
            handle2,
            SavedUiState(
                draftId = savedGpx.id,
                draftName = savedGpx.name,
                draftStops = listOf(madrid.toRoutePoint(), paris.toRoutePoint()),
                draftHasTrack = true,
            ),
        )
        val restored2 = requireNotNull(UiStateBundle.restore(handle2))
        val hybridDraft = UiStateBundle.buildRestoredDraft(restored2, listOf(savedGpx))
        assertEquals("", hybridDraft.id)
        assertNull(hybridDraft.name)
        assertEquals(2, hybridDraft.stops.size)

        // 4. Truncated stops (> MAX_SAVED_DRAFT_STOPS): drops saved id/name so a truncated draft cannot clobber Library.
        val handle3 = SavedStateHandle()
        UiStateBundle.save(
            handle3,
            SavedUiState(
                draftId = "r-big",
                draftName = "Huge Route",
                draftStops = List(60) { i -> LatLng(40.0 + i * 0.001, -3.7).toRoutePoint() },
            ),
        )
        val restored3 = requireNotNull(UiStateBundle.restore(handle3))
        assertEquals("", restored3.draftId)
        assertNull(restored3.draftName)
    }

    @Test
    fun routineDraftRoundTripsWithStrippedRouteStubsRehydrationAndDialogState() {
        val bigPath = List(500) { i -> LatLng(40.4 + i * 0.0001, -3.7).toRoutePoint() }
        val savedRoute = SavedRoute(
            id = "route-commute",
            name = "Morning Commute",
            track = bigPath,
            path = bigPath,
            loop = LoopMode.ONCE,
            speedKmh = 14.0,
        )
        val routineDraft = Routine(
            id = "rt-1",
            name = "Workday",
            steps = listOf(
                Step(place = Place("p1", "Home", madrid, tags = listOf("Home")), by = Travel.TELEPORT, minutes = 15),
                Step(route = savedRoute, by = Travel.CYCLE, minutes = 45, until = 17 * 60 + 30),
                Step(place = null, hint = "Gym", by = Travel.WALK, minutes = 60),
            ),
            atEnd = AtEnd.REPEAT,
            schedule = Schedule(minute = 8 * 60, days = setOf(1, 2, 3, 4, 5), on = true),
        )

        val handle = SavedStateHandle()
        UiStateBundle.save(
            handle,
            SavedUiState(
                screen = Screen.ROUTINE,
                routine = routineDraft,
                routineEdited = true,
                editingFavoriteId = "fav-99",
                layersSheetOpen = true,
                offlineDetail = OfflineDetail.MAX,
            ),
        )

        // Verify the Binder payload stayed compact (500-point polyline stripped to id/name stub).
        val rawJson = requireNotNull(handle.get<String>("ui_routine_json"))
        assertTrue("Expected compact routine JSON (< 2 KB), got ${rawJson.length} chars", rawJson.length < 2_048)

        val restored = requireNotNull(UiStateBundle.restore(handle))
        assertTrue(restored.routineEdited)
        assertEquals(Screen.ROUTINE, restored.screen)
        assertEquals("fav-99", restored.editingFavoriteId)
        assertTrue(restored.layersSheetOpen)
        assertEquals(OfflineDetail.MAX, restored.offlineDetail)
        val restoredRoutine = requireNotNull(restored.routine)
        assertEquals("Workday", restoredRoutine.name)
        assertEquals(3, restoredRoutine.steps.size)
        assertEquals(AtEnd.REPEAT, restoredRoutine.atEnd)
        assertEquals(emptyList<Any>(), restoredRoutine.steps[1].route?.path)

        // Rehydrating against Library restores the full 500-point route path.
        val rehydrated = UiStateBundle.rehydrateRoutine(restoredRoutine, listOf(savedRoute))
        assertEquals(500, rehydrated.steps[1].route?.path?.size)
        assertEquals("Morning Commute", rehydrated.steps[1].route?.name)

        // If the saved route was deleted from Library, rehydration clears the stale route cleanly.
        val afterDelete = UiStateBundle.rehydrateRoutine(restoredRoutine, emptyList())
        assertNull(afterDelete.steps[1].route)
        assertNotNull(afterDelete.steps[0].place)

        // Corrupted routine JSON falls back cleanly to Screen.MAP and routine = null.
        handle["ui_routine_json"] = "{not valid json"
        val corruptRestored = requireNotNull(UiStateBundle.restore(handle))
        assertNull(corruptRestored.routine)
        assertEquals(Screen.MAP, corruptRestored.screen)
    }

    @Test
    fun pinFavoriteIdRoundTripsAndSanitizesBlankOrOversizedValues() {
        val handle = SavedStateHandle()
        UiStateBundle.save(
            handle,
            SavedUiState(pin = Pin(madrid, "Office 2F", favoriteId = "fav-co-2")),
        )
        val restored = requireNotNull(UiStateBundle.restore(handle))
        assertEquals(Pin(madrid, "Office 2F", favoriteId = "fav-co-2"), restored.pin)

        // Blank favoriteId normalizes to null.
        UiStateBundle.save(
            handle,
            SavedUiState(pin = Pin(madrid, "Office 2F", favoriteId = "   ")),
        )
        assertNull(requireNotNull(UiStateBundle.restore(handle)).pin?.favoriteId)

        // Oversized favoriteId truncates safely to MAX_TAG_CHARS (64).
        UiStateBundle.save(
            handle,
            SavedUiState(pin = Pin(madrid, "Office 2F", favoriteId = "x".repeat(200))),
        )
        assertEquals(64, requireNotNull(UiStateBundle.restore(handle)).pin?.favoriteId?.length)
    }

    @Test
    fun aRoutineTooLongToKeepIsNotRestoredShortened() {
        val steps = List(41) { Step(place = Place("p$it", "Place $it", LatLng(it.toDouble(), 0.0))) }
        fun restored(count: Int): Routine? {
            val handle = SavedStateHandle()
            UiStateBundle.save(handle, SavedUiState(routine = Routine("r", "Long", steps.take(count))))
            return requireNotNull(UiStateBundle.restore(handle)).routine
        }
        assertEquals(40, restored(40)!!.steps.size)
        assertNull("saving it would lose the last step", restored(41))
    }

    @Test
    fun savedRoadRouteKeepsItsWayWithoutLookingItUpAgain() {
        val stops = listOf(madrid.toRoutePoint(), paris.toRoutePoint())
        val roads = listOf(madrid.toRoutePoint(), lyon.toRoutePoint(), LatLng(47.0, 3.0).toRoutePoint(), paris.toRoutePoint())
        val saved = SavedRoute(id = "r1", name = "Drive", stops = stops, path = roads, snap = true, loop = LoopMode.ONCE, speedKmh = 5.0)
        val left = SavedUiState(draftId = "r1", draftName = "Drive", draftStops = stops, draftSnap = true, draftLoop = LoopMode.ONCE, draftSpeedKmh = 5.0)
        fun restore(state: SavedUiState, routes: List<SavedRoute> = listOf(saved)): RouteDraft {
            val handle = SavedStateHandle()
            UiStateBundle.save(handle, state)
            return UiStateBundle.buildRestoredDraft(requireNotNull(UiStateBundle.restore(handle)), routes)
        }

        val same = restore(left.copy(draftLoop = LoopMode.PING_PONG, draftLinger = true, draftRealistic = false))
        assertEquals(roads, same.path)
        assertTrue(same.snapped)
        assertFalse(lacksWay(same))
        assertEquals(LoopMode.PING_PONG, same.loop)
        assertTrue(same.linger)
        assertFalse(same.realistic)

        // Anything that changes the way is looked up again.
        for (changed in listOf(
            restore(left.copy(draftStops = stops.reversed())),
            restore(left.copy(draftLoop = LoopMode.LOOP)),
            restore(left.copy(draftSpeedKmh = 50.0)),
            restore(left.copy(draftId = "")),
            restore(left, emptyList()),
            restore(left, listOf(saved.copy(path = RoutePlanner.straight(stops)))),
        )) {
            assertTrue(lacksWay(changed))
            assertFalse(changed.snapped)
        }
        // Straight lines need nothing looked up, and close a loop by themselves.
        val straight = restore(left.copy(draftSnap = false, draftLoop = LoopMode.LOOP))
        assertFalse(lacksWay(straight))
        assertEquals(RoutePlanner.straight(stops + stops.first()).map { it.latLng }, straight.path.map { it.latLng })

        // Single-stop unsaved draft has empty path and needs no road lookup.
        val singleStop = restore(SavedUiState(draftStops = listOf(madrid.toRoutePoint()), draftSnap = true))
        assertTrue(singleStop.path.isEmpty())
        assertFalse(lacksWay(singleStop))

        // Unsaved 2-stop road draft restores straight path + lacksWay == true so deferred replan picks it up.
        val unsavedTwoStops = restore(SavedUiState(draftStops = stops, draftSnap = true))
        assertEquals(RoutePlanner.straight(stops).map { it.latLng }, unsavedTwoStops.path.map { it.latLng })
        assertFalse(unsavedTwoStops.snapped)
        assertTrue(lacksWay(unsavedTwoStops))

        // Saved road route rehydrated by id with snap turned off keeps its path while clearing snapped.
        val savedStraight = restore(
            SavedUiState(draftId = "r1", draftName = "Drive", draftStops = emptyList(), draftHasTrack = true, draftSnap = false),
            listOf(saved.copy(stops = emptyList(), track = roads, path = roads)),
        )
        assertEquals(roads, savedStraight.path)
        assertFalse(savedStraight.snapped)
    }
}
