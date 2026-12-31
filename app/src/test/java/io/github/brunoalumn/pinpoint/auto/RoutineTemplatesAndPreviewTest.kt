package io.github.brunoalumn.pinpoint.auto

import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripBuilder
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.core.toRoutePoint
import io.github.brunoalumn.pinpoint.data.PinpointStore
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.Executor

class RoutineTemplatesAndPreviewTest {
    @get:Rule val temp = TemporaryFolder()

    private val zone = ZoneId.of("Europe/Madrid")
    private val home = Place("fav-home", "Apartment 4B", LatLng(43.3183, -1.9812), tags = listOf("Home"))
    private val work = Place("fav-work", "Downtown HQ", Geo.destination(home.at, 90.0, 5_000.0), tags = listOf("Work"))
    private val gym = Place("fav-gym", "Iron Gym", Geo.destination(work.at, 0.0, 1_200.0))
    private val cafe = Place("fav-cafe", "Morning Roast", Geo.destination(home.at, 180.0, 800.0), tags = listOf("Food"))
    private val market = Place("fav-market", "Central Market", Geo.destination(cafe.at, 90.0, 600.0), tags = listOf("Errands"))

    @Test
    fun templatesInstantiateCleanPlaceholdersWithoutFavorites() {
        val workday = RoutineTemplates.all.first { it.id == "workday" }
        val draft = RoutineTemplates.instantiate(workday, emptyList())

        assertEquals("Workday commute", draft.routine.name)
        assertEquals("", draft.routine.id)
        assertEquals(3, draft.routine.steps.size)
        assertFalse(draft.routine.isReady)
        assertEquals(3, draft.missingCount)
        assertTrue(draft.matchedPlaces.isEmpty())
        assertEquals(listOf("Home", "Work", "Home"), draft.routine.steps.map { it.name })
        assertTrue(draft.routine.steps.all { !it.hasTarget })
    }

    @Test
    fun templatesMatchFavoritesByTagFirstAndReuseRepeatedSlots() {
        val workday = RoutineTemplates.all.first { it.id == "workday" }
        val draft = RoutineTemplates.instantiate(workday, listOf(home, work))

        assertTrue(draft.routine.isReady)
        assertEquals(0, draft.missingCount)
        assertEquals(listOf("Apartment 4B", "Downtown HQ"), draft.matchedPlaces)
        assertEquals("Apartment 4B", draft.routine.steps[0].name)
        assertEquals("Downtown HQ", draft.routine.steps[1].name)
        assertEquals("Apartment 4B", draft.routine.steps[2].name)
        assertEquals(home.at, draft.routine.steps[0].place?.at)
        assertEquals(home.at, draft.routine.steps[2].place?.at)
        assertNull(draft.routine.steps[0].hint)
    }

    @Test
    fun templatesFallBackToNameMatchAndNeverReuseSameFavoriteAcrossDistinctSlots() {
        val workdayGym = RoutineTemplates.all.first { it.id == "workday_gym" }
        val draft = RoutineTemplates.instantiate(workdayGym, listOf(home, work, gym))

        assertTrue(draft.routine.isReady)
        assertEquals("Iron Gym", draft.routine.steps[2].name)

        // City walk loop has 3 distinct slots: a single favorite tagged "Travel" must only fill one slot.
        val singleTravel = Place("only-1", "Old Town", home.at, tags = listOf("Travel", "Food", "Errands"))
        val loop = RoutineTemplates.all.first { it.id == "city_loop" }
        val loopDraft = RoutineTemplates.instantiate(loop, listOf(singleTravel))
        assertEquals(1, loopDraft.matchedPlaces.size)
        assertEquals(2, loopDraft.missingCount)
        assertTrue(loopDraft.routine.steps[0].hasTarget)
        assertFalse(loopDraft.routine.steps[1].hasTarget)
        assertFalse(loopDraft.routine.steps[2].hasTarget)
    }

    @Test
    fun duplicateCreatesUniqueCopyNamesAndPausesActiveSchedule() {
        val scheduled = Routine(
            id = "r1",
            name = "Workday",
            steps = listOf(Step(home, minutes = 20), Step(work, by = Travel.DRIVE, until = 17 * 60)),
            atEnd = AtEnd.STAY,
            schedule = Schedule(minute = 8 * 60, days = (1..5).toSet(), on = true),
        )

        val copy1 = RoutineTemplates.duplicate(scheduled, listOf("Workday"))
        assertEquals("", copy1.id)
        assertEquals("Workday (Copy)", copy1.name)
        assertEquals(scheduled.steps, copy1.steps)
        assertEquals(false, copy1.schedule?.on)
        assertEquals(8 * 60, copy1.schedule?.minute)
        assertEquals((1..5).toSet(), copy1.schedule?.days)

        val copy2 = RoutineTemplates.duplicate(copy1, listOf("Workday", "Workday (Copy)"))
        assertEquals("Workday (Copy 2)", copy2.name)

        val copy3 = RoutineTemplates.duplicate(scheduled, listOf("Workday", "workday (copy)", "Workday (Copy 2)"))
        assertEquals("Workday (Copy 3)", copy3.name)

        val longName = "A".repeat(80)
        val longCopy = RoutineTemplates.duplicate(scheduled.copy(name = longName), listOf(longName))
        assertTrue(longCopy.name.length <= 80)
        assertTrue(longCopy.name.endsWith(" (Copy)"))
    }

    @Test
    fun storeDuplicateRoutineInsertsNextToOriginalAndPersists() {
        val dir = temp.newFolder("store")
        val direct = Executor { it.run() }
        val store = PinpointStore(dir, direct)
        val first = store.saveRoutine(
            Routine(
                name = "Morning",
                steps = listOf(Step(home, minutes = 15)),
                schedule = Schedule(8 * 60, (1..5).toSet(), on = true),
            ),
        )
        val second = store.saveRoutine(Routine(name = "Evening", steps = listOf(Step(work, minutes = 20))))

        val copy = store.duplicateRoutine(first.id)
        assertNotNull(copy)
        assertNotEquals(first.id, copy!!.id)
        assertEquals("Morning (Copy)", copy.name)
        assertEquals(false, copy.schedule?.on)
        assertEquals(listOf(first.id, copy.id, second.id), store.library.value.routines.map { it.id })
        assertNull(store.duplicateRoutine("missing"))

        // Reloading from disk preserves the duplicate cleanly.
        val reloaded = PinpointStore(dir, direct)
        assertEquals(3, reloaded.library.value.routines.size)
        assertEquals("Morning (Copy)", reloaded.library.value.routines[1].name)
    }

    @Test
    fun dryRunPreviewSimulatesFullWorkdayCommute() {
        val start = ZonedDateTime.of(2026, 12, 21, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        val routine = Routine(
            id = "w1",
            name = "Workday",
            steps = listOf(
                Step(home, minutes = 20, linger = true),
                Step(work, by = Travel.DRIVE, until = 17 * 60 + 30, linger = true),
                Step(home, by = Travel.DRIVE, minutes = 0, linger = true),
            ),
            atEnd = AtEnd.STAY,
            schedule = Schedule(8 * 60, (1..5).toSet(), on = true),
        )

        val timeline = RoutinePreview.simulate(routine, start, zone, scheduledStart = true)
        assertEquals(3, timeline.steps.size)
        assertFalse(timeline.hasWarnings)
        assertNull(timeline.returnLeg)

        val s0 = timeline.steps[0]
        assertEquals(start, s0.arriveAtMs)
        assertEquals(20 * 60.0, s0.staySeconds, 0.01)
        assertEquals(start + 20 * 60_000L, s0.leaveAtMs)

        val s1 = timeline.steps[1]
        assertTrue(s1.travelMeters > 5_000.0) // road detour > straight line
        assertTrue(s1.travelSeconds > 300.0)
        assertFalse(s1.lateForUntil)
        val expectedLeaveWork = ZonedDateTime.of(2026, 12, 21, 17, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedLeaveWork, s1.leaveAtMs)

        val s2 = timeline.steps[2]
        assertNull(s2.leaveAtMs)
        assertEquals(0.0, s2.staySeconds, 0.01)
        assertEquals(s2.arriveAtMs, timeline.lastEventAtMs)
        assertTrue(s2.arriveAtMs > expectedLeaveWork)
    }

    @Test
    fun dryRunPreviewFlagsLateUntilArrivalAndMissingPlaces() {
        val start = ZonedDateTime.of(2026, 12, 21, 18, 0, 0, 0, zone).toInstant().toEpochMilli()
        val routine = Routine(
            name = "Late",
            steps = listOf(
                Step(home, minutes = 10),
                Step(work, by = Travel.DRIVE, until = 17 * 60 + 30),
                Step(place = null, by = Travel.WALK, minutes = 15, hint = "Gym"),
            ),
            atEnd = AtEnd.STOP,
        )

        val timeline = RoutinePreview.simulate(routine, start, zone)
        assertTrue(timeline.steps[1].lateForUntil)
        assertEquals(0.0, timeline.steps[1].staySeconds, 0.01)
        assertTrue(timeline.warnings.any { it.kind == PreviewWarningKind.LATE_FOR_UNTIL && it.stepIndex == 1 })
        assertTrue(timeline.warnings.any { it.kind == PreviewWarningKind.MISSING_PLACE && it.stepIndex == 2 })
        // AtEnd.STOP finishes after the final step's 15 min stay.
        assertEquals(timeline.steps[2].leaveAtMs, timeline.lastEventAtMs)
    }

    @Test
    fun dryRunPreviewComputesRepeatReturnLegAndWarnsOnZeroDurationLoop() {
        val start = ZonedDateTime.of(2026, 12, 21, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val loop = Routine(
            name = "Loop",
            steps = listOf(
                Step(cafe, minutes = 10),
                Step(market, by = Travel.WALK, minutes = 15),
            ),
            atEnd = AtEnd.REPEAT,
        )
        val timeline = RoutinePreview.simulate(loop, start, zone)
        val returnLeg = timeline.returnLeg
        assertNotNull(returnLeg)
        assertEquals("Morning Roast", returnLeg!!.toName)
        assertTrue(returnLeg.travelMeters > 600.0)
        assertTrue(returnLeg.travelSeconds > 0.0)
        assertEquals(returnLeg.arriveAtMs, timeline.lastEventAtMs)
        assertFalse(timeline.hasWarnings)

        val zeroLoop = Routine(
            name = "Instant",
            steps = listOf(Step(cafe, minutes = 0), Step(market, by = Travel.TELEPORT, minutes = 0)),
            atEnd = AtEnd.REPEAT,
        )
        val zeroTimeline = RoutinePreview.simulate(zeroLoop, start, zone)
        assertTrue(zeroTimeline.warnings.any { it.kind == PreviewWarningKind.REPEAT_ZERO_DURATION })
    }

    @Test
    fun dryRunPreviewUsesSavedRouteDurationAndDefaultStartSchedule() {
        val line = listOf(home.at.toRoutePoint("Home"), cafe.at.toRoutePoint("Cafe"))
        val planned = TripBuilder().apply { road(TravelMode.WALK, line, listOf(1.4), emptySet()) }.build()!!
        val savedRoute = SavedRoute("rt1", "Morning walk", path = planned.path, trip = planned.trip, realistic = true)
        val routine = Routine(
            name = "Scheduled walk",
            steps = listOf(Step(route = savedRoute, minutes = 10)),
            atEnd = AtEnd.STOP,
            schedule = Schedule(minute = 9 * 60, days = (1..7).toSet(), on = true),
        )

        val now = ZonedDateTime.of(2026, 12, 21, 7, 15, 42, 0, zone).toInstant().toEpochMilli()
        val (defaultStart, scheduled) = RoutinePreview.defaultStart(routine, now, zone)
        assertTrue(scheduled)
        assertEquals(ZonedDateTime.of(2026, 12, 21, 9, 0, 0, 0, zone).toInstant().toEpochMilli(), defaultStart)

        val timeline = RoutinePreview.simulate(routine, defaultStart, zone, scheduled)
        assertTrue(timeline.steps[0].isRoute)
        assertTrue(timeline.steps[0].travelMeters > 750.0)
        assertTrue(timeline.steps[0].travelSeconds > 400.0)
        assertFalse(timeline.steps[0].travelEstimated)

        // Manual routine falls back to now rounded down to the minute.
        val (manualStart, isSched) = RoutinePreview.defaultStart(routine.copy(schedule = null), now, zone)
        assertFalse(isSched)
        assertEquals(ZonedDateTime.of(2026, 12, 21, 7, 15, 0, 0, zone).toInstant().toEpochMilli(), manualStart)
    }

    @Test
    fun transitAddsWaitOverheadAndShortHopsSkipTravel() {
        val (nearMeters, nearSeconds) = RoutinePreview.estimateTravel(home.at, Geo.destination(home.at, 0.0, 20.0), Travel.WALK)
        assertEquals(0.0, nearMeters, 0.001)
        assertEquals(0.0, nearSeconds, 0.001)

        val (transitMeters, transitSeconds) = RoutinePreview.estimateTravel(home.at, work.at, Travel.TRANSIT)
        assertTrue(transitMeters > 5_000.0)
        val rawMovingSeconds = transitMeters / (22.0 / 3.6)
        assertTrue(transitSeconds >= rawMovingSeconds + 299.0)
    }

    @Test
    fun dryRunPreviewSurvivesNaNRouteCoordinatesAndDstFallbackOverlap() {
        val corruptPath = listOf(RoutePoint(Double.NaN, -1.98), RoutePoint(43.3183, -1.9812))
        val corruptTrip = Trip(listOf(TripLeg(TravelMode.WALK, 0, 1)), listOf(1.35))
        val corruptRoute = SavedRoute("bad", "Corrupt", path = corruptPath, trip = corruptTrip, realistic = true)
        val startMs = ZonedDateTime.of(2026, 10, 25, 2, 15, 0, 0, zone).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        val routine = Routine(
            name = "DST + Corrupt",
            steps = listOf(
                Step(route = corruptRoute, until = 2 * 60 + 45),
                Step(place = work, by = Travel.TELEPORT),
            ),
            atEnd = AtEnd.STAY,
        )

        val timeline = RoutinePreview.simulate(routine, startMs, zone)
        assertEquals(2, timeline.steps.size)
        assertEquals(0.0, timeline.steps[0].travelSeconds, 0.0)
        assertFalse(timeline.steps[0].lateForUntil)
        assertEquals(30.0 * 60.0, timeline.steps[0].staySeconds, 1e-6)
    }

    @Test
    fun templatesOnlyPickFavoritesNamedByAWholeWord() {
        val workday = RoutineTemplates.all.first { it.id == "workday" }
        fun picks(vararg names: String) =
            RoutineTemplates.instantiate(workday, names.mapIndexed { i, n -> Place("f$i", n, LatLng(40.0 + i, -3.0)) }).matchedPlaces
        assertEquals(emptyList<String>(), picks("Network Rail", "Homestead Lane"))
        assertEquals(setOf("My home", "The Office, Madrid"), picks("My home", "The Office, Madrid").toSet())
    }
}
