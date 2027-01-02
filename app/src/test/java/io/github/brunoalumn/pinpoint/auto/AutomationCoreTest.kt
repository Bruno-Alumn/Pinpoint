package io.github.brunoalumn.pinpoint.auto

import android.app.ApplicationExitInfo
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.core.LoopMode
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.TripBuilder
import io.github.brunoalumn.pinpoint.core.toRoutePoint
import io.github.brunoalumn.pinpoint.data.Library
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.MockSession
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.Suggestion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class AutomationCoreTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val monday = ZonedDateTime.of(2026, 12, 21, 8, 0, 0, 0, zone)
    private val home = Place("1", "Home", LatLng(43.3183, -1.9812))
    private val work = Place("2", "Work", Geo.destination(home.at, 90.0, 1_000.0))

    @Test fun `schedule guards invalid days, negative minutes and DST spring-forward shift`() {
        assertNull(Schedule(8 * 60, days = setOf(0, 8), on = true).next(monday))
        val neg = Schedule(-30, days = (1..7).toSet(), on = true).next(monday)
        assertNotNull(neg)
        assertEquals(23, neg!!.hour)
        assertEquals(30, neg.minute)

        // Negative minutes on a stay clamps to 0 rather than returning a past timestamp.
        val nowMs = monday.toInstant().toEpochMilli()
        assertEquals(nowMs, Step(home, minutes = -15).leaveAt(nowMs, zone))

        // On spring-forward Sunday (2027-03-28 00:00 in Europe/Madrid), 02:30 jumps to 03:30 on Sunday.
        // A Mon-Fri schedule at 02:30 MUST land on Monday 02:30, NOT Monday 03:30!
        val springSunday = ZonedDateTime.of(2027, 3, 28, 0, 0, 0, 0, zone)
        val nextWeekday = Schedule(2 * 60 + 30, days = (1..5).toSet(), on = true).next(springSunday)!!
        assertEquals(1, nextWeekday.dayOfWeek.value)
        assertEquals(2, nextWeekday.hour)
        assertEquals(30, nextWeekday.minute)
    }

    @Test fun `command trims extras and rejects empty routines`() {
        val empty = Routine("e", "Empty", steps = emptyList())
        val lib = Library(favorites = listOf(home), routines = listOf(empty))
        fun parse(action: String, vararg extras: Pair<String, String>) =
            Command.parse(Command.PREFIX + action, lib, mapOf(*extras)::get)

        val emptyCmd = parse("ROUTINE", "name" to "Empty")
        assertTrue(emptyCmd is Command.Invalid)

        val trimmed = parse("GO", "to" to " Home ", "by" to "  drive  ", "linger" to "  true ") as Command.Run
        assertEquals(Travel.DRIVE, trimmed.routine.steps.single().by)
        assertTrue(trimmed.routine.steps.single().linger)

        assertEquals(Command.Pause, parse("PAUSE"))
        assertEquals(Command.Resume, parse("RESUME"))
        assertEquals(Command.Stop, parse("STOP"))
    }

    private inner class FakeStage(private val scope: TestScope) : Stage {
        val session = MockSession()
        var online = true
        var throwRuntime = false
        var directionsCalls = 0
        var failures = 0
        var run: RoutineRun? = null
        var alarm: Long? = null

        override val state get() = session.state
        override val zone get() = this@AutomationCoreTest.zone
        override fun now() = monday.toInstant().toEpochMilli() + scope.currentTime
        override fun teleport(place: Place, linger: Boolean): Boolean {
            session.teleport(place.name, place.at, linger)
            return true
        }
        override fun play(route: SavedRoute, listed: Boolean, along: RouteProgress?): Boolean {
            if (route.path.size < 2) return false
            session.startRoute(route)
            return true
        }
        override fun stop() = session.stop()
        override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
            directionsCalls++
            delay(200)
            if (throwRuntime) throw IllegalStateException("bad payload")
            if (!online) throw IOException("offline")
            val line = listOf(from.toRoutePoint(), to.toRoutePoint())
            val trip = TripBuilder().apply { road(TravelMode.WALK, line, listOf(1.35), emptySet()) }.build()!!
            return listOf(Suggestion(mode, trip))
        }
        override fun wakeAt(time: Long?) { alarm = time }
        override fun remember(run: RoutineRun?) { this.run = run }
        override fun failed(routine: Routine) { failures++ }
    }

    @Test fun `skip works while paused and restart does not get wiped by prior routine`() = runTest {
        val stage = FakeStage(this)
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                stage.session.tick(1.0)
            }
        }
        val runner = RoutineRunner(stage, backgroundScope)
        val r1 = Routine("r1", "One", listOf(Step(home, minutes = 30, linger = false), Step(work, by = Travel.WALK, linger = false)))
        val r2 = Routine("r2", "Two", listOf(Step(work, minutes = 30, linger = false), Step(home, by = Travel.WALK, linger = false)))

        runner.start(r1)
        advanceTimeBy(60_000)
        runCurrent()
        stage.session.pause()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, runner.status.value!!.step)

        // Skipping while paused must advance instead of hanging forever.
        runner.skip()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals("On the way to Work", runner.status.value!!.text)

        // Starting a new routine immediately replaces r1 without r1's cleanup wiping r2.
        runner.start(r2)
        advanceTimeBy(5_000)
        runCurrent()
        assertNotNull(runner.status.value)
        assertEquals("r2", runner.status.value!!.routine.id)
        assertNotNull(stage.run)
        assertEquals("r2", stage.run!!.routine.id)

        runner.cancel()
        clock.cancel()
    }

    @Test fun `resuming empty-path route fails cleanly and runtime error in directions falls back`() = runTest {
        val stage = FakeStage(this)
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                stage.session.tick(1.0)
            }
        }
        val runner = RoutineRunner(stage, backgroundScope)

        val brokenRoute = Routine("bad", "Bad", listOf(Step(route = SavedRoute("x", "Empty", path = emptyList()))))
        runner.start(brokenRoute, from = 0, until = monday.plusMinutes(5).toInstant().toEpochMilli())
        runCurrent()
        assertEquals(1, stage.failures)
        assertNull(runner.status.value)

        // RuntimeException during directions falls back to straight line without crashing runner.
        stage.throwRuntime = true
        val walk = Routine("w", "Walk", listOf(Step(home, minutes = 1, linger = false), Step(work, by = Travel.WALK, linger = false)))
        runner.start(walk)
        advanceTimeBy(15 * 60_000L)
        runCurrent()
        assertTrue(Geo.distance(stage.state.value.position!!, work.at) < 5.0)

        runner.cancel()
        clock.cancel()
    }

    @Test fun `offline look-ahead retries directions when back online at departure`() = runTest {
        val stage = FakeStage(this)
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                stage.session.tick(1.0)
            }
        }
        val runner = RoutineRunner(stage, backgroundScope)
        val walk = Routine("w", "Walk", listOf(Step(home, minutes = 5, linger = false), Step(work, by = Travel.WALK, linger = false)))

        // Offline during initial look-ahead -> falls back to straight line (discarded).
        stage.online = false
        runner.start(walk)
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        val callsWhileOffline = stage.directionsCalls
        assertTrue(callsWhileOffline >= 3)

        // Come back online before departure -> departure must retry directions!
        stage.online = true
        advanceTimeBy(4 * 60_000L)
        runCurrent()
        assertTrue("expected fresh directions lookup at departure", stage.directionsCalls > callsWhileOffline)

        runner.cancel()
        clock.cancel()
    }

    @Test fun `incomplete template routines are rejected by command and runner, and preview handles gaps cleanly`() = runTest {
        val draft = Routine(
            id = "tpl",
            name = "Workday",
            steps = listOf(
                Step(place = home, minutes = 10),
                Step(place = null, route = null, by = Travel.DRIVE, minutes = 20, hint = "Work"),
                Step(place = work, by = Travel.DRIVE, minutes = 10),
            ),
        )
        val lib = Library(favorites = listOf(home, work), routines = listOf(draft))
        val parsed = Command.parse("${Command.PREFIX}ROUTINE", lib) { if (it == "name") "Workday" else null }
        assertTrue("incomplete routine must be rejected", parsed is Command.Invalid)
        assertTrue((parsed as Command.Invalid).reason.contains("unfilled", ignoreCase = true))

        val stage = FakeStage(this)
        val runner = RoutineRunner(stage, backgroundScope)
        runner.start(draft)
        assertEquals(1, stage.failures)
        assertNull(runner.status.value)

        // Preview resets lastPos across missing middle step rather than estimating jump-over travel.
        val timeline = RoutinePreview.simulate(draft, monday.toInstant().toEpochMilli(), zone)
        assertEquals(0.0, timeline.steps[2].travelMeters, 0.0)

        // Preview does not fabricate a road return leg when Step 0 of a REPEAT routine is a saved route.
        val route = SavedRoute("r1", "LoopWalk", path = listOf(home.at.toRoutePoint(), work.at.toRoutePoint()))
        val repeatRoute = Routine(
            id = "rep",
            name = "RepeatRoute",
            steps = listOf(Step(route = route, minutes = 5), Step(place = work, by = Travel.DRIVE, minutes = 5)),
            atEnd = AtEnd.REPEAT,
        )
        val repTimeline = RoutinePreview.simulate(repeatRoute, monday.toInstant().toEpochMilli(), zone)
        val returnLeg = repTimeline.returnLeg
        assertNotNull(returnLeg)
        assertEquals(0.0, returnLeg!!.travelMeters, 0.0)
        assertEquals(Travel.TELEPORT, returnLeg.travel)

        // Floor-div negative epoch timestamp rounds down cleanly.
        assertEquals(-60_000L, RoutinePreview.roundDownToMinute(-1L))
    }

    @Test fun `mid-stay live linger config edits do not cancel running routine`() = runTest {
        val stage = FakeStage(this)
        val areaCfg = LingerConfig(mode = LingerMode.AREA, radiusM = 150.0, pace = LingerPace.NATURAL)
        val stageWithArea = object : Stage by stage {
            override fun teleport(place: Place, linger: Boolean): Boolean {
                stage.session.teleport(place.name, place.at, linger, areaCfg)
                return true
            }
            override fun play(route: SavedRoute, listed: Boolean, along: RouteProgress?): Boolean {
                if (route.path.size < 2) return false
                stage.session.startRoute(route, areaCfg)
                return true
            }
        }
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                stage.session.tick(1.0)
            }
        }
        val runner = RoutineRunner(stageWithArea, backgroundScope)
        val routine = Routine(
            id = "areaRt",
            name = "Area Routine",
            steps = listOf(
                Step(place = home, minutes = 10, linger = true),
                Step(place = work, by = Travel.WALK, minutes = 5, linger = true),
            ),
        )
        runner.start(routine)
        advanceTimeBy(60_000)
        runCurrent()
        assertNotNull(runner.status.value)
        assertEquals(150.0, stage.session.state.value.lingerRadiusM)

        // User resizes Area Wander radius and changes pace mid-stay -> routine stays alive and advances!
        stage.session.updateLinger(areaCfg.copy(radiusM = 400.0, pace = LingerPace.ACTIVE))
        advanceTimeBy(60_000)
        runCurrent()
        assertNotNull("routine must not be cancelled by live linger update", runner.status.value)
        assertEquals(400.0, stage.session.state.value.lingerRadiusM)

        // Advance past stay + walk (allowing for wandering anywhere inside the 400 m zone) -> reaches Work cleanly.
        advanceTimeBy(35 * 60_000L)
        runCurrent()
        assertNull(runner.status.value)
        assertTrue(stage.session.state.value.active)
        assertEquals("Work", stage.session.state.value.name)

        clock.cancel()
    }

    @Test fun `command enforces strict prefix and bounds, and runner wakes promptly on wall-clock jump`() = runTest {
        val lib = Library(favorites = listOf(home), routines = emptyList())
        // Bare actions without Command.PREFIX must be rejected.
        assertTrue(Command.parse("STOP", lib) { null } is Command.Invalid)
        assertTrue(Command.parse("TELEPORT", lib) { if (it == "to") "Home" else null } is Command.Invalid)

        // Blank routine name and oversized extras are rejected cleanly.
        val blankRoutine = Command.parse("${Command.PREFIX}ROUTINE", lib) { if (it == "name") "  " else null }
        assertTrue(blankRoutine is Command.Invalid)
        assertTrue((blankRoutine as Command.Invalid).reason.contains("Missing", ignoreCase = true))

        val hugeTo = Command.parse("${Command.PREFIX}TELEPORT", lib) { if (it == "to") "x".repeat(3_000) else null }
        assertTrue(hugeTo is Command.Invalid)

        // Simulate TIME_SET wall-clock jump while RoutineRunner is mid-stay: wake() advances immediately!
        val baseStage = FakeStage(this)
        var clockOffsetMs = 0L
        val jumpingStage = object : Stage by baseStage {
            override fun now(): Long = baseStage.now() + clockOffsetMs
        }
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                baseStage.session.tick(1.0)
            }
        }
        val runner = RoutineRunner(jumpingStage, backgroundScope)
        val routine = Routine(
            id = "jump",
            name = "ClockJump",
            steps = listOf(Step(home, minutes = 60, linger = false), Step(work, by = Travel.TELEPORT, linger = false)),
        )
        runner.start(routine)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(0, runner.status.value!!.step)

        // Jump wall clock ahead by 2 hours (simulating TIME_SET / TIMEZONE_CHANGED) and wake runner.
        clockOffsetMs = 2 * 3_600_000L
        runner.wake()
        runCurrent()
        assertNull("routine should finish at Work immediately after clock jump + wake", runner.status.value)
        assertEquals("Work", baseStage.session.state.value.name)

        clock.cancel()
    }

    @Test fun `automation pickDueRoutine enforces staleness window, overlap tie-break, DST fall-back and command accent folding`() {
        val rFirst = Routine("a", "First", listOf(Step(home)), schedule = Schedule(8 * 60, days = (1..7).toSet(), on = true))
        val rSecond = Routine("b", "Second", listOf(Step(work)), schedule = Schedule(8 * 60, days = (1..7).toSet(), on = true))
        val rUnready = Routine("u", "Draft", listOf(Step(hint = "Missing")), schedule = Schedule(7 * 60, days = (1..7).toSet(), on = true))

        val dueZdt = monday.withHour(8).withMinute(0)
        val dueMs = dueZdt.toInstant().toEpochMilli()

        // nextScheduledTime ignores unready routines and picks earliest ready routine.
        assertEquals(dueZdt, Automation.nextScheduledTime(listOf(rUnready, rFirst, rSecond), monday.withHour(6)))

        // Exact due time and 10-min Doze delay fire deterministically (first ready routine wins tie).
        assertEquals("a", Automation.pickDueRoutine(listOf(rUnready, rFirst, rSecond), dueMs, dueMs, zone)?.id)
        assertEquals("a", Automation.pickDueRoutine(listOf(rUnready, rFirst, rSecond), dueMs, dueMs + 10 * 60_000L, zone)?.id)

        // A late alarm runs what would be under way by now, not what that has long taken over from.
        val rLater = rSecond.copy(id = "c", schedule = Schedule(8 * 60 + 10, days = setOf(1)))
        assertEquals("a", Automation.pickDueRoutine(listOf(rFirst, rLater), dueMs, dueMs + 9 * 60_000L, zone)?.id)
        assertEquals("c", Automation.pickDueRoutine(listOf(rFirst, rLater), dueMs, dueMs + 12 * 60_000L, zone)?.id)
        assertEquals("a", Automation.pickDueRoutine(listOf(rFirst, rLater), dueMs, dueMs - 60_000L, zone)?.id)

        assertEquals("too late for the first, not for the second", "c", Automation.pickDueRoutine(listOf(rFirst, rLater), dueMs, dueMs + 35 * 60_000L, zone)?.id)
        assertNull(Automation.pickDueRoutine(listOf(rFirst, rLater), dueMs, dueMs + 41 * 60_000L, zone))

        // The editor says when two would start together.
        assertEquals("b", Automation.clashing(rFirst, listOf(rFirst, rSecond))?.id)
        assertNull(Automation.clashing(rFirst, listOf(rFirst, rLater, rUnready)))
        assertNull(Automation.clashing(rFirst, listOf(rSecond.copy(schedule = rSecond.schedule!!.copy(on = false)))))
        assertNull(Automation.clashing(rFirst.copy(schedule = rFirst.schedule!!.copy(days = setOf(1))), listOf(rSecond.copy(schedule = Schedule(8 * 60, setOf(2))))))

        // Alarm delayed > 30 min (power-off / forward clock jump) is skipped cleanly.
        assertNull(Automation.pickDueRoutine(listOf(rFirst, rSecond), dueMs, dueMs + 35 * 60_000L, zone))

        // DST fall-back 25-hour day (2026-10-24 23:30+02:00 -> until 17:00 = 18.5h) must wait until 17:00 tomorrow.
        val fallBackEve = ZonedDateTime.of(2026, 10, 24, 23, 30, 0, 0, zone)
        val targetTomorrow = ZonedDateTime.of(2026, 10, 25, 17, 0, 0, 0, zone)
        assertEquals(
            targetTomorrow.toInstant().toEpochMilli(),
            Step(home, until = 17 * 60).leaveAt(fallBackEve.toInstant().toEpochMilli(), zone),
        )
        // Huge stay minutes are clamped without Long overflow.
        val clampedLeave = Step(home, minutes = Int.MAX_VALUE).leaveAt(dueMs, zone)
        assertTrue(clampedLeave > dueMs && clampedLeave - dueMs <= 7L * 24 * 60 * 60_000L)

        // Command resolves accented favorite and routine names when sent as ASCII.
        val accentedPlace = Place("acc", "San Sebastián", home.at)
        val accentedRoutine = Routine("accRt", "Málaga Commute", listOf(Step(accentedPlace)))
        val lib = Library(favorites = listOf(accentedPlace), routines = listOf(accentedRoutine))
        val tp = Command.parse("${Command.PREFIX}TELEPORT", lib) { if (it == "to") "San Sebastian" else null } as Command.Run
        assertEquals("San Sebastián", tp.routine.steps.single().place?.name)
        val rt = Command.parse("${Command.PREFIX}ROUTINE", lib) { if (it == "name") "Malaga Commute" else null } as Command.Run
        assertEquals("accRt", rt.routine.id)
    }

    @Test fun `manual loop override cancels routine, syncLibrary handles mid-run edits or deletes, and long pause refreshes stale transit`() = runTest {
        val stage = FakeStage(this)
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                stage.session.tick(1.0)
            }
        }
        val runner = RoutineRunner(stage, backgroundScope)
        val walkRoutine = Routine(
            id = "rt-loop",
            name = "Walk",
            steps = listOf(Step(home, minutes = 1, linger = false), Step(work, by = Travel.WALK, linger = false)),
        )

        // Starting a routine while a pre-existing LOOP route is actively playing (including async step-0 planning)
        // must replace the looping route cleanly instead of immediately self-cancelling.
        val preexistingLoop = SavedRoute(
            id = "pre-loop",
            name = "Manual Loop",
            path = listOf(home.at.toRoutePoint(), work.at.toRoutePoint()),
            loop = LoopMode.LOOP,
            speedKmh = 10.0,
        )
        val slowPlanStage = object : Stage by stage {
            override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
                delay(2_000L)
                return stage.directions(from, to, mode, departAt)
            }
        }
        val slowRunner = RoutineRunner(slowPlanStage, backgroundScope)
        stage.session.startRoute(preexistingLoop)
        runCurrent()
        assertEquals(LoopMode.LOOP, stage.session.state.value.route?.route?.loop)
        val takeoverRoutine = Routine(
            // As from a command. A saved one would jump to its first place.
            id = "",
            name = "Takeover",
            steps = listOf(Step(work, by = Travel.WALK, minutes = 5, linger = false), Step(home, by = Travel.TELEPORT, linger = false)),
        )
        slowRunner.start(takeoverRoutine)
        advanceTimeBy(3_000L)
        runCurrent()
        assertNotNull("routine started over active LOOP route must stay alive", slowRunner.status.value)
        assertEquals(LoopMode.ONCE, stage.session.state.value.route?.route?.loop)
        // Switching the routine's own active leg to PING_PONG afterwards still cancels cleanly.
        stage.session.setLoop(LoopMode.PING_PONG)
        runCurrent()
        assertNull("switching routine's own leg to PING_PONG must cancel routine", slowRunner.status.value)

        // Switching an active routine's route leg to LOOP or PING_PONG cancels the routine cleanly (never hangs).
        for (overrideMode in listOf(LoopMode.LOOP, LoopMode.PING_PONG)) {
            runner.start(walkRoutine)
            advanceTimeBy(70_000L)
            runCurrent()
            assertNotNull("routine should be travelling on route", stage.session.state.value.route)
            assertNotNull(runner.status.value)
            stage.session.setLoop(overrideMode)
            runCurrent()
            assertNull("manual $overrideMode override must cancel routine", runner.status.value)
            assertTrue("user's looping route keeps running", stage.session.state.value.active)
        }

        // syncLibrary preserves harmless name/schedule edits and synthetic command runs, but cancels on step/atEnd edit or delete.
        val saved = Routine(
            id = "saved-1",
            name = "Morning",
            steps = listOf(Step(home, minutes = 30, linger = false), Step(work, by = Travel.WALK, linger = false)),
        )
        runner.start(saved)
        runCurrent()
        assertNotNull(runner.status.value)
        runner.syncLibrary(listOf(saved.copy(name = "Renamed", schedule = Schedule(9 * 60, setOf(1), true))))
        assertNotNull("rename/schedule-only edit should not cancel active run", runner.status.value)
        runner.syncLibrary(listOf(saved.copy(steps = saved.steps.map { it.copy(place = it.place?.copy(name = "Main Street")) })))
        assertNotNull("a place that gets its name late is still the same place", runner.status.value)
        runner.syncLibrary(listOf(saved.copy(atEnd = AtEnd.STOP)))
        assertNull("atEnd edit must cancel stale active run", runner.status.value)

        runner.start(saved)
        runCurrent()
        runner.syncLibrary(emptyList())
        assertNull("deleting active routine must cancel it", runner.status.value)

        val synthetic = Routine(id = "", name = "Ad-hoc", steps = listOf(Step(home, minutes = 30, linger = false), Step(work)))
        runner.start(synthetic)
        runCurrent()
        runner.syncLibrary(emptyList())
        assertNotNull("synthetic id=\"\" command run must not be cancelled by library sync", runner.status.value)
        runner.cancel()

        // Long mid-stay pause past a pre-planned transit departure discards stale bus and re-queries directions.
        var transitCalls = 0
        val transitStage = object : Stage by stage {
            override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
                transitCalls++
                val line = listOf(from.toRoutePoint(), to.toRoutePoint())
                val trip = TripBuilder().apply { road(TravelMode.WALK, line, listOf(1.35), emptySet()) }.build()!!
                return listOf(Suggestion(mode, trip, startsAt = departAt + 2 * 60_000L))
            }
        }
        val transitRunner = RoutineRunner(transitStage, backgroundScope)
        val busRoutine = Routine(
            id = "bus-1",
            name = "Bus",
            steps = listOf(Step(home, minutes = 5, linger = false), Step(work, by = Travel.TRANSIT, linger = false)),
        )
        transitRunner.start(busRoutine)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals("look-ahead should have fetched once", 1, transitCalls)

        // Pause for 30 minutes (well past the pre-planned bus departure + 15 min staleness window).
        stage.session.pause()
        advanceTimeBy(30 * 60_000L)
        runCurrent()
        stage.session.resume()
        advanceTimeBy(5_000L)
        runCurrent()
        assertTrue("resuming after long pause must re-query fresh transit (calls=$transitCalls)", transitCalls >= 2)

        transitRunner.cancel()
        clock.cancel()
    }

    @Test fun `dst fallback ambiguous hour stay-until, no double fire on schedule, and overnight spring-forward stay`() {
        // Europe/Madrid falls back 2026-10-25: 02:00..03:00 repeats as +02:00 then +01:00.
        val second0215 = ZonedDateTime.of(2026, 10, 25, 2, 15, 0, 0, zone).withLaterOffsetAtOverlap()
        val second0245 = ZonedDateTime.of(2026, 10, 25, 2, 45, 0, 0, zone).withLaterOffsetAtOverlap()
        val second0250 = ZonedDateTime.of(2026, 10, 25, 2, 50, 0, 0, zone).withLaterOffsetAtOverlap()
        val stayUntil0245 = Step(home, until = 2 * 60 + 45)

        // Arriving at 02:15+01:00 for "Stay until 02:45" must stay 30 min until 02:45+01:00 (not skip as late).
        assertEquals(
            second0245.toInstant().toEpochMilli(),
            stayUntil0245.leaveAt(second0215.toInstant().toEpochMilli(), zone),
        )
        // Arriving at 02:50+01:00 for "Stay until 02:45" IS 5 min late and skips immediately.
        assertEquals(
            second0250.toInstant().toEpochMilli(),
            stayUntil0245.leaveAt(second0250.toInstant().toEpochMilli(), zone),
        )

        // Schedule at 02:30 during DST fall-back fires once at 02:30+02:00 and advances to Oct 26 (no double-fire).
        val sched0230 = Schedule(minute = 2 * 60 + 30, days = (1..7).toSet(), on = true)
        val first0230 = ZonedDateTime.of(2026, 10, 25, 2, 30, 0, 0, zone).withEarlierOffsetAtOverlap()
        val nextFire = sched0230.next(first0230)
        assertNotNull(nextFire)
        assertEquals(ZonedDateTime.of(2026, 10, 26, 2, 30, 0, 0, zone), nextFire)

        // Overnight "Stay until 08:00" across spring-forward 23h day (2027-03-27 23:00+01:00 -> 2027-03-28 08:00+02:00).
        val springEve = ZonedDateTime.of(2027, 3, 27, 23, 0, 0, 0, zone)
        val springMorning = ZonedDateTime.of(2027, 3, 28, 8, 0, 0, 0, zone)
        assertEquals(
            springMorning.toInstant().toEpochMilli(),
            Step(home, until = 8 * 60).leaveAt(springEve.toInstant().toEpochMilli(), zone),
        )
    }

    @Test fun `backward clock jump keeps relative stay bounded, timezone shift updates stay-until, and premature alarms are ignored`() = runTest {
        val baseStage = FakeStage(this)
        var clockOffsetMs = 0L
        var activeZone = zone
        val dynamicStage = object : Stage by baseStage {
            override val zone: ZoneId get() = activeZone
            override fun now(): Long = baseStage.now() + clockOffsetMs
        }
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                baseStage.session.tick(1.0)
            }
        }
        val runner = RoutineRunner(dynamicStage, backgroundScope)

        // 1. Relative stay (30 min): a -2h backward wall-clock jump must NOT stretch the stay to 2.5 hours.
        val relativeRoutine = Routine(
            id = "rel-jump",
            name = "Relative",
            steps = listOf(Step(home, minutes = 30, linger = false), Step(work, by = Travel.TELEPORT, linger = false)),
        )
        runner.start(relativeRoutine)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(0, runner.status.value?.step)
        clockOffsetMs = -2 * 3_600_000L
        runner.wake()
        advanceTimeBy(31 * 60_000L)
        runCurrent()
        assertNull("30-min relative stay must finish within ~30 min after -2h clock jump", runner.status.value)
        assertEquals("Work", baseStage.session.state.value.name)

        // 2. Wall-clock "Stay until 17:30": shifting timezone Europe/Madrid -> America/New_York updates deadline & status.
        clockOffsetMs = 0L
        activeZone = zone
        val untilRoutine = Routine(
            id = "tz-shift",
            name = "UntilShift",
            steps = listOf(Step(home, until = 17 * 60 + 30, linger = false), Step(work, by = Travel.TELEPORT, linger = false)),
        )
        runner.start(untilRoutine)
        advanceTimeBy(5_000L)
        runCurrent()
        val madridLeave = requireNotNull(baseStage.run?.until)
        val nyZone = ZoneId.of("America/New_York")
        activeZone = nyZone
        runner.wake()
        runCurrent()
        val nyLeave = requireNotNull(baseStage.run?.until)
        assertTrue("expected NY 17:30 ($nyLeave) to be later than Madrid 17:30 ($madridLeave)", nyLeave > madridLeave + 4 * 3_600_000L)
        assertEquals("At Home until 17:30", runner.status.value?.text)
        runner.cancel()

        // 3. Automation.pickDueRoutine rejects alarms >5m early (backward clock jump) while accepting 2m early jitter.
        val scheduled = Routine("s1", "Morning", listOf(Step(home)), schedule = Schedule(8 * 60, (1..7).toSet(), on = true))
        val dueMs = monday.withHour(8).withMinute(0).toInstant().toEpochMilli()
        assertNull(Automation.pickDueRoutine(listOf(scheduled), dueMs, dueMs - 2 * 3_600_000L, zone))
        assertNull(Automation.pickDueRoutine(listOf(scheduled), dueMs, dueMs - 10 * 60_000L, zone))
        assertEquals("s1", Automation.pickDueRoutine(listOf(scheduled), dueMs, dueMs - 2 * 60_000L, zone)?.id)

        clock.cancel()
    }

    @Test fun `alarm receiver classifies all system actions strictly and command receiver guards resume access and active state`() {
        assertEquals(
            AlarmReceiver.SystemEvent.RESET_AND_RESCHEDULE,
            AlarmReceiver.classifySystemAction("android.intent.action.BOOT_COMPLETED"),
        )
        assertEquals(
            AlarmReceiver.SystemEvent.RESTORE_AND_RESCHEDULE,
            AlarmReceiver.classifySystemAction("android.intent.action.MY_PACKAGE_REPLACED"),
        )
        assertEquals(
            AlarmReceiver.SystemEvent.WAKE_AND_RESCHEDULE,
            AlarmReceiver.classifySystemAction("android.intent.action.TIME_SET"),
        )
        assertEquals(
            AlarmReceiver.SystemEvent.WAKE_AND_RESCHEDULE,
            AlarmReceiver.classifySystemAction("android.intent.action.TIMEZONE_CHANGED"),
        )
        assertEquals(
            AlarmReceiver.SystemEvent.RESCHEDULE_ONLY,
            AlarmReceiver.classifySystemAction(AlarmReceiver.ACTION_EXACT_ALARM_CHANGED),
        )
        assertEquals(AlarmReceiver.SystemEvent.IGNORE, AlarmReceiver.classifySystemAction("com.example.UNKNOWN"))
        assertEquals(AlarmReceiver.SystemEvent.IGNORE, AlarmReceiver.classifySystemAction(null))

        var pauses = 0
        var resumes = 0
        var stops = 0

        // Resume with revoked mock access stops any active session and reports an error (not "OK").
        val revokedMsg = CommandReceiver.dispatchSimpleCommand(
            command = Command.Resume,
            sessionActive = true,
            hasMockAccess = { false },
            pauseSession = { pauses++ },
            resumeSession = { resumes++ },
            stopSession = { stops++ },
        )
        assertTrue(revokedMsg!!.contains("mock location app", ignoreCase = true))
        assertEquals(1, stops)
        assertEquals(0, resumes)

        // Resume when idle reports an error instead of silently returning "OK".
        val idleResumeMsg = CommandReceiver.dispatchSimpleCommand(
            command = Command.Resume,
            sessionActive = false,
            hasMockAccess = { true },
            pauseSession = { pauses++ },
            resumeSession = { resumes++ },
            stopSession = { stops++ },
        )
        assertTrue(idleResumeMsg!!.contains("No active", ignoreCase = true))
        assertEquals(0, resumes)

        // Active Resume + Pause + Stop succeed cleanly; Command.Run delegates (returns null).
        assertEquals(
            "OK",
            CommandReceiver.dispatchSimpleCommand(Command.Resume, true, { true }, { pauses++ }, { resumes++ }, { stops++ }),
        )
        assertEquals(1, resumes)
        assertEquals(
            "OK",
            CommandReceiver.dispatchSimpleCommand(Command.Pause, true, { true }, { pauses++ }, { resumes++ }, { stops++ }),
        )
        assertEquals(1, pauses)
        assertEquals(
            "OK",
            CommandReceiver.dispatchSimpleCommand(Command.Stop, true, { true }, { pauses++ }, { resumes++ }, { stops++ }),
        )
        assertEquals(2, stops)
        assertNull(
            CommandReceiver.dispatchSimpleCommand(
                Command.Run(Routine("r", "Test", listOf(Step(home)))),
                false,
                { true },
                {},
                {},
                {},
            ),
        )
    }

    @Test fun `wakeLockGate ref-counts overlapping broadcasts and ignores unbalanced releases`() {
        val gate = Automation.WakeLockGate(maxTimeoutMs = 60_000L)
        assertEquals(0, gate.activeHolders)
        assertFalse(gate.release())

        assertEquals(20_000L, gate.acquire(nowMs = 1_000L, timeoutMs = 20_000L))
        assertEquals(1, gate.activeHolders)
        // Overlapping shorter broadcast extends/keeps the existing longer deadline (until 21_000 -> 19_000 left).
        assertEquals(19_000L, gate.acquire(nowMs = 2_000L, timeoutMs = 10_000L))
        assertEquals(2, gate.activeHolders)
        // Faster broadcast finishing must NOT release the shared wake lock while holder #1 is still active.
        assertFalse(gate.release())
        assertEquals(1, gate.activeHolders)
        assertTrue(gate.release())
        assertEquals(0, gate.activeHolders)
        assertFalse(gate.release())

        // Huge timeout is bounded cleanly to maxTimeoutMs.
        assertEquals(60_000L, gate.acquire(nowMs = 5_000L, timeoutMs = 999_999L))
        assertTrue(gate.release())
    }

    @Test fun `midnight rollover across repeat stay stop and routine preview vs runner dst parity`() = runTest {
        // Midnight rollover: 23:55 -> "Stay until 00:05" = 10-minute stay across midnight.
        val lateNight = ZonedDateTime.of(2026, 12, 21, 23, 55, 0, 0, zone)
        val afterMidnight = ZonedDateTime.of(2026, 12, 22, 0, 5, 0, 0, zone)
        val midnightStep = Step(home, until = 5, linger = false)
        assertEquals(afterMidnight.toInstant().toEpochMilli(), midnightStep.leaveAt(lateNight.toInstant().toEpochMilli(), zone))

        for (endMode in listOf(AtEnd.STAY, AtEnd.STOP, AtEnd.REPEAT)) {
            val rt = Routine(
                id = "mid-$endMode",
                name = "Midnight",
                steps = listOf(midnightStep, Step(work, by = Travel.TELEPORT, minutes = 10, linger = false)),
                atEnd = endMode,
            )
            val preview = RoutinePreview.simulate(rt, lateNight.toInstant().toEpochMilli(), zone)
            assertFalse("midnight stay until 00:05 must not be marked late", preview.steps[0].lateForUntil)
            assertEquals(600.0, preview.steps[0].staySeconds, 1e-6)
            assertEquals(afterMidnight.toInstant().toEpochMilli(), preview.steps[0].leaveAtMs)
        }

        // DST parity between RoutinePreview.simulate and RoutineRunner across spring-forward and fall-back.
        val springEveMs = ZonedDateTime.of(2027, 3, 27, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        val springMorningMs = ZonedDateTime.of(2027, 3, 28, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        val fallBackOverlapMs = ZonedDateTime.of(2026, 10, 25, 2, 15, 0, 0, zone).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        val fallBackLeaveMs = ZonedDateTime.of(2026, 10, 25, 2, 45, 0, 0, zone).withLaterOffsetAtOverlap().toInstant().toEpochMilli()

        val dstCases = listOf(
            Triple(springEveMs, 8 * 60, springMorningMs),
            Triple(fallBackOverlapMs, 2 * 60 + 45, fallBackLeaveMs),
        )
        for ((startMs, untilMin, expectedLeaveMs) in dstCases) {
            val rt = Routine(
                id = "dst-$untilMin",
                name = "DST",
                steps = listOf(Step(home, until = untilMin, linger = false), Step(work, by = Travel.TELEPORT, linger = false)),
                atEnd = AtEnd.STAY,
            )
            val preview = RoutinePreview.simulate(rt, startMs, zone)
            assertEquals(expectedLeaveMs, preview.steps[0].leaveAtMs)

            val baseStage = FakeStage(this)
            val fixedStage = object : Stage by baseStage {
                override fun now(): Long = startMs + currentTime
            }
            val runner = RoutineRunner(fixedStage, backgroundScope)
            runner.start(rt)
            runCurrent()
            assertEquals("RoutineRunner and RoutinePreview must agree on DST leaveAt", expectedLeaveMs, baseStage.run?.until)
            runner.cancel()
        }
    }

    @Test fun `only a session that the update itself cut off is brought back`() {
        val at = 1_000_000L
        val updated = ApplicationExitInfo.REASON_PACKAGE_UPDATED
        val requested = ApplicationExitInfo.REASON_USER_REQUESTED
        assertTrue(AlarmReceiver.isUpdateExit(updated, at, at + 800, sdk = 36))
        assertFalse("force stopped just before", AlarmReceiver.isUpdateExit(requested, at, at + 800, sdk = 36))
        assertFalse("an earlier update", AlarmReceiver.isUpdateExit(updated, at, at + 3_600_000, sdk = 36))
        assertTrue("before Android 14", AlarmReceiver.isUpdateExit(requested, at, at + 800, sdk = 33))
        assertFalse("force stopped long before", AlarmReceiver.isUpdateExit(requested, at, at + 60_000, sdk = 33))
        assertFalse(AlarmReceiver.isUpdateExit(ApplicationExitInfo.REASON_CRASH, at, at, sdk = 33))
    }

    @Test fun `an alarm that is running late is not skipped`() {
        val due = 1_800_000_000_000L
        assertTrue(Automation.isRunningLate(due, nowMs = due + 3 * 60_000L))
        assertFalse("still to come", Automation.isRunningLate(due, nowMs = due - 1))
        assertFalse("too long ago", Automation.isRunningLate(due, nowMs = due + Automation.MAX_STALE_ALARM_MS + 1))
    }

    @Test fun `step leaveAt handles dst spring-forward gap, fall-back earlier offset, and exact 19h late boundary`() {
        // Spring-forward gap on 2027-03-28 (02:00 -> 03:00 in Europe/Madrid).
        val beforeGap = ZonedDateTime.of(2027, 3, 28, 1, 30, 0, 0, zone).toInstant().toEpochMilli()
        val shiftedGap = ZonedDateTime.of(2027, 3, 28, 3, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(shiftedGap, Step(home, until = 2 * 60 + 30).leaveAt(beforeGap, zone))

        val afterGap = ZonedDateTime.of(2027, 3, 28, 3, 40, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(afterGap, Step(home, until = 2 * 60 + 30).leaveAt(afterGap, zone))

        // Fall-back earlier offset on 2026-10-25 (02:00..03:00 repeats +02:00 then +01:00).
        val first0215 = ZonedDateTime.of(2026, 10, 25, 2, 15, 0, 0, zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val first0245 = ZonedDateTime.of(2026, 10, 25, 2, 45, 0, 0, zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        assertEquals(first0245, Step(home, until = 2 * 60 + 45).leaveAt(first0215, zone))

        val first0250 = ZonedDateTime.of(2026, 10, 25, 2, 50, 0, 0, zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val second0230 = ZonedDateTime.of(2026, 10, 25, 2, 30, 0, 0, zone).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        assertEquals(second0230, Step(home, until = 2 * 60 + 30).leaveAt(first0250, zone))

        // Exact 19h LATE_MS boundary on normal 24h day (2026-12-21).
        val noon = ZonedDateTime.of(2026, 12, 21, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val nextMorning7 = ZonedDateTime.of(2026, 12, 22, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(nextMorning7, Step(home, until = 7 * 60).leaveAt(noon, zone))

        val minuteBeforeNoon = ZonedDateTime.of(2026, 12, 21, 11, 59, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(minuteBeforeNoon, Step(home, until = 7 * 60).leaveAt(minuteBeforeNoon, zone))
    }

    @Test fun `rapid start superseding in-flight directions lookup never leaks stale route or wipes replacement`() = runTest {
        val baseStage = FakeStage(this)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = kotlinx.coroutines.CompletableDeferred<List<Suggestion>>()
        val gatedStage = object : Stage by baseStage {
            override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
                started.complete(Unit)
                return gate.await()
            }
        }
        val runner = RoutineRunner(gatedStage, backgroundScope)
        baseStage.session.teleport("Home", home.at)

        // Synthetic id="" so step 0 enters directions() immediately instead of coercing to TELEPORT.
        val r1 = Routine(id = "", name = "Slow", steps = listOf(Step(work, by = Travel.WALK, linger = false)))
        val r2 = Routine(
            id = "r2",
            name = "Fast",
            steps = listOf(Step(home, minutes = 30, linger = false), Step(work, by = Travel.TELEPORT, linger = false)),
        )
        runner.start(r1)
        assertTrue("r1 must have entered directions lookup", started.isCompleted)

        runner.start(r2)
        val line = listOf(home.at.toRoutePoint(), work.at.toRoutePoint())
        val trip = TripBuilder().apply { road(TravelMode.WALK, line, listOf(1.4), emptySet()) }.build()!!
        gate.complete(listOf(Suggestion(DirectionsMode.WALK, trip)))
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals("r2", runner.status.value?.routine?.id)
        assertEquals("r2", baseStage.run?.routine?.id)
        assertNotNull(baseStage.alarm)
        assertEquals("Home", baseStage.session.state.value.name)
        assertNull("stale r1 route must not leak onto r2", baseStage.session.state.value.route)
        runner.cancel()
    }

    @Test fun `skipping out of a paused stay into a transit step proceeds immediately instead of re-blocking`() = runTest {
        val baseStage = FakeStage(this)
        val transitStage = object : Stage by baseStage {
            override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
                val line = listOf(from.toRoutePoint(), to.toRoutePoint())
                val trip = TripBuilder().apply { road(TravelMode.WALK, line, listOf(1.4), emptySet()) }.build()!!
                // Departure 20 minutes in the future to exercise the pre-departure guard.
                return listOf(Suggestion(mode, trip, startsAt = departAt + 20 * 60_000L))
            }
        }
        val runner = RoutineRunner(transitStage, backgroundScope)
        val routine = Routine(
            id = "paused-skip-transit",
            name = "Commute",
            steps = listOf(
                Step(home, minutes = 30, linger = false),
                Step(work, by = Travel.TRANSIT, linger = false),
            ),
        )
        runner.start(routine)
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(0, runner.status.value?.step)

        // Pause during stay at Home, then skip while paused.
        baseStage.session.pause()
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(io.github.brunoalumn.pinpoint.mock.RunState.PAUSED, baseStage.session.state.value.run)

        runner.skip()
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals("skipping paused stay must advance into transit route", 1, runner.status.value?.step)
        assertEquals("On the way to Work", runner.status.value?.text)
        assertEquals(io.github.brunoalumn.pinpoint.mock.MoveMode.ROUTE, baseStage.session.state.value.mode)
        assertEquals(io.github.brunoalumn.pinpoint.mock.RunState.RUNNING, baseStage.session.state.value.run)
        runner.cancel()
    }

    @Test fun `duration stays preserve elapsed time across backward wall-clock jumps`() = runTest {
        val baseStage = FakeStage(this)
        var wallShiftMs = 0L
        val jumpingStage = object : Stage by baseStage {
            override fun now(): Long = baseStage.now() + wallShiftMs
            override fun elapsed(): Long = currentTime
        }
        val runner = RoutineRunner(jumpingStage, backgroundScope)
        val routine = Routine(
            id = "clock-jump-stay",
            name = "Shift",
            steps = listOf(
                Step(home, minutes = 10, linger = false),
                Step(work, by = Travel.TELEPORT, linger = false),
            ),
        )
        runner.start(routine)
        advanceTimeBy(4 * 60_000L)
        runCurrent()
        assertEquals(0, runner.status.value?.step)
        val initialUntil = requireNotNull(baseStage.run?.until)

        // 15-minute backward jump must adjust target backward rather than stretching the 10m stay to 25m.
        wallShiftMs = -15 * 60_000L
        runner.wake()
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertEquals(0, runner.status.value?.step)
        assertTrue("target should shift backward after 15m wall-clock step", requireNotNull(baseStage.run?.until) < initialUntil)

        // 1-hour backward jump after 6m elapsed must keep only 4m left instead of resetting to 10m.
        wallShiftMs = -75 * 60_000L
        runner.wake()
        advanceTimeBy(3 * 60_000L)
        runCurrent()
        assertEquals(0, runner.status.value?.step)

        // Crossing 10m total monotonic elapsed time finishes cleanly at Work.
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertNull("STAY routine finishes upon arriving at final step Work", runner.status.value)
        assertEquals("Work", baseStage.session.state.value.name)
    }

    @Test fun `routine runner holds wake lock while planning a departure and releases it on cancel`() = runTest {
        val baseStage = FakeStage(this)
        var acquires = 0
        var releases = 0
        var heldDuringDirections = false
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = kotlinx.coroutines.CompletableDeferred<List<Suggestion>>()
        val wakeStage = object : Stage by baseStage {
            override fun stayAwake(timeoutMs: Long) {
                acquires++
            }
            override fun releaseWakeLock() {
                releases++
            }
            override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
                heldDuringDirections = acquires > releases
                started.complete(Unit)
                return gate.await()
            }
        }
        val runner = RoutineRunner(wakeStage, backgroundScope)
        baseStage.session.teleport("Home", home.at)

        // Synthetic id="" triggers immediate walk planning on step 0.
        runner.start(Routine(id = "", name = "Walk", steps = listOf(Step(work, by = Travel.WALK, linger = false))))
        runCurrent()
        assertTrue("planning should have entered directions", started.isCompleted)
        assertTrue("CPU wake lock must be held during directions lookup", heldDuringDirections)
        assertTrue(acquires > releases)

        // Cancelling mid-lookup releases the wake lock cleanly.
        runner.cancel()
        runCurrent()
        assertEquals("wake lock must be released on cancel", acquires, releases)
    }
}
