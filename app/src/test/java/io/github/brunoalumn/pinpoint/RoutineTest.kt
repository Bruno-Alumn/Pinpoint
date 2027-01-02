package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.mock.JoystickState
import io.github.brunoalumn.pinpoint.mock.MockState
import io.github.brunoalumn.pinpoint.auto.Steering
import io.github.brunoalumn.pinpoint.auto.AtEnd
import io.github.brunoalumn.pinpoint.auto.Command
import io.github.brunoalumn.pinpoint.auto.Routine
import io.github.brunoalumn.pinpoint.auto.RoutineRun
import io.github.brunoalumn.pinpoint.auto.RoutineRunner
import io.github.brunoalumn.pinpoint.auto.Schedule
import io.github.brunoalumn.pinpoint.auto.Stage
import io.github.brunoalumn.pinpoint.auto.Step
import io.github.brunoalumn.pinpoint.auto.Travel
import io.github.brunoalumn.pinpoint.core.Geo
import io.github.brunoalumn.pinpoint.core.Halt
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.core.LingerConfig
import io.github.brunoalumn.pinpoint.core.LingerMode
import io.github.brunoalumn.pinpoint.core.LingerPace
import io.github.brunoalumn.pinpoint.core.RoutePoint
import io.github.brunoalumn.pinpoint.core.RouteProgress
import io.github.brunoalumn.pinpoint.core.TravelMode
import io.github.brunoalumn.pinpoint.core.Trip
import io.github.brunoalumn.pinpoint.core.TripBuilder
import io.github.brunoalumn.pinpoint.core.TripLeg
import io.github.brunoalumn.pinpoint.core.toRoutePoint
import io.github.brunoalumn.pinpoint.data.Library
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.data.SavedRoute
import io.github.brunoalumn.pinpoint.mock.MockSession
import io.github.brunoalumn.pinpoint.mock.MoveMode
import io.github.brunoalumn.pinpoint.mock.RunState
import io.github.brunoalumn.pinpoint.net.DirectionsMode
import io.github.brunoalumn.pinpoint.net.Suggestion
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RoutineTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val monday = ZonedDateTime.of(2026, 12, 21, 8, 0, 0, 0, zone)
    private val home = Place("", "Home", LatLng(43.3183, -1.9812))
    private val work = Place("", "Work", Geo.destination(home.at, 90.0, 1_000.0))
    private val gym = Place("", "Gym", Geo.destination(work.at, 0.0, 500.0))

    private inner class FakeStage(private val scope: TestScope) : Stage {
        val session = MockSession()
        val asked = ArrayList<Pair<DirectionsMode, Long>>()
        var allowed = true
        var online = true
        /** Numbers of the lookups that fail, counted from 1. */
        var outages: IntRange? = null
        var busAt: Long? = null
        var run: RoutineRun? = null
        var alarm: Long? = null
        /** The same for the timetable alone. */
        var timetableOutages: IntRange? = null
        var failures = 0
        val history = ArrayList<SavedRoute>()
        var wander = LingerConfig()
        override val state get() = session.state
        override val zone get() = this@RoutineTest.zone
        override fun now() = monday.toInstant().toEpochMilli() + scope.currentTime
        override fun teleport(place: Place, linger: Boolean) = allowed.also { if (it) session.teleport(place.name, place.at, linger, wander, byHand = false) }
        override fun play(route: SavedRoute, listed: Boolean, along: RouteProgress?) = allowed.also { if (it) { session.startRoute(route, wander, along); if (listed) history += route } }
        override fun stop() = session.stop()
        override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
            asked += mode to departAt
            delay(500)
            if (!online || (outages != null && asked.size in outages!!)) throw IOException()
            if (mode == DirectionsMode.TRANSIT && timetableOutages?.contains(asked.size) == true) throw IOException()
            if (mode == DirectionsMode.TRANSIT && busAt == null) return emptyList()
            val line = listOf(from.toRoutePoint(), to.toRoutePoint())
            val trip = TripBuilder().apply { road(TravelMode.WALK, line, listOf(1.35), emptySet()) }.build()!!
            return listOf(Suggestion(mode, trip, startsAt = busAt.takeIf { mode == DirectionsMode.TRANSIT }))
        }
        override fun wakeAt(time: Long?) { alarm = time }
        override fun remember(run: RoutineRun?) { this.run = run }
        override fun failed(routine: Routine) { failures++ }
    }

    /** Runs [body] with a clock that also moves the mock session, once a second. */
    private fun day(body: suspend TestScope.(FakeStage, RoutineRunner) -> Unit) = runTest {
        val stage = FakeStage(this)
        val clock = backgroundScope.launch {
            while (true) {
                delay(1_000)
                stage.session.tick(1.0)
            }
        }
        body(stage, RoutineRunner(stage, backgroundScope))
        clock.cancel()
    }

    private fun TestScope.minutes(m: Number) {
        advanceTimeBy((m.toDouble() * 60_000).toLong())
        runCurrent()
    }

    private fun near(stage: FakeStage, p: Place) = Geo.distance(stage.state.value.position!!, p.at) < 5

    private val commute = Routine(
        "r", "Commute",
        listOf(Step(home, minutes = 30, linger = false), Step(work, by = Travel.WALK, until = 10 * 60, linger = false), Step(gym, by = Travel.WALK, linger = false)),
    )

    @Test fun `goes from place to place and stays at the last`() = day { stage, runner ->
        runner.start(commute)
        assertTrue("starts before returning", stage.state.value.active)
        minutes(29)
        assertTrue(near(stage, home))
        assertEquals("At Home until 08:30", runner.status.value!!.text)
        assertEquals("the way is looked up ahead", 1, stage.asked.size)
        minutes(5)
        assertEquals("On the way to Work", runner.status.value!!.text)
        assertFalse(near(stage, home) || near(stage, work))
        minutes(20)
        assertTrue(near(stage, work))
        assertEquals("At Work until 10:00", runner.status.value!!.text)
        assertEquals(1, stage.run!!.step)
        assertNotNull(stage.alarm)
        minutes(80)
        assertTrue(near(stage, gym))
        assertNull(runner.status.value)
        assertNull(stage.run)
        assertNull(stage.alarm)
        assertTrue("keeps mocking the last place", stage.state.value.active)
    }

    @Test fun `ends with the real location if asked`() = day { stage, runner ->
        runner.start(commute.copy(steps = commute.steps.take(1), atEnd = AtEnd.STOP))
        minutes(29)
        assertTrue(stage.state.value.active)
        minutes(2)
        assertFalse(stage.state.value.active)
        assertNull(runner.status.value)
    }

    @Test fun `starts over by travelling back`() = day { stage, runner ->
        runner.start(Routine("r", "Loop", listOf(Step(home, minutes = 5), Step(work, by = Travel.WALK, minutes = 5)), AtEnd.REPEAT))
        minutes(5 + 15 + 5 + 3)
        assertEquals("On the way to Home", runner.status.value!!.text)
        minutes(10)
        assertTrue(near(stage, home))
        minutes(600)
        assertNotNull(runner.status.value)
    }

    /** The furthest the mocked position moves in any one second over [m] minutes. */
    private fun TestScope.longestJump(stage: FakeStage, m: Int): Double {
        var longest = 0.0
        var last = stage.state.value.position!!
        repeat(m * 60) {
            advanceTimeBy(1_000)
            runCurrent()
            val at = stage.state.value.position!!
            longest = maxOf(longest, Geo.distance(last, at))
            last = at
        }
        return longest
    }

    private val wandering = Routine(
        "r", "Wander",
        listOf(Step(home, minutes = 40), Step(work, by = Travel.WALK, minutes = 30), Step(gym, by = Travel.WALK, minutes = 30)),
    )

    @Test fun `leaves from wherever wandering ended`() = day { stage, runner ->
        stage.wander = LingerConfig(LingerMode.AREA, 500.0, LingerPace.ACTIVE)
        runner.start(wandering)
        val jump = longestJump(stage, 180)
        assertTrue("moved $jump m in a second", jump < 5)
        assertNull("got to the end", stage.run)
        assertTrue(Geo.distance(stage.state.value.position!!, gym.at) <= 505)
    }

    @Test fun `a dead spot at departure keeps the way found earlier`() = day { stage, runner ->
        stage.wander = LingerConfig(LingerMode.AREA, 500.0, LingerPace.ACTIVE)
        stage.outages = 2..100
        runner.start(wandering.copy(steps = wandering.steps.take(2)))
        var jump = longestJump(stage, 45)
        assertNotNull("follows the way found earlier, not a straight line", stage.state.value.route!!.route.trip)
        jump = maxOf(jump, longestJump(stage, 45))
        assertTrue("moved $jump m in a second", jump < 5)
        assertTrue(Geo.distance(stage.state.value.position!!, work.at) <= 505)
    }

    @Test fun `a bus is caught without a jump after wandering`() = day { stage, runner ->
        stage.wander = LingerConfig(LingerMode.AREA, 60.0, LingerPace.ACTIVE)
        stage.busAt = monday.plusMinutes(55).toInstant().toEpochMilli()
        runner.start(Routine("r", "Bus", listOf(Step(home, minutes = 40), Step(work, by = Travel.TRANSIT))))
        val jump = longestJump(stage, 90)
        assertTrue("moved $jump m in a second", jump < 5)
        assertTrue(Geo.distance(stage.state.value.position!!, work.at) <= 65)
    }

    @Test fun `a bus found earlier beats driving when the timetable is out of reach`() = day { stage, runner ->
        stage.wander = LingerConfig(LingerMode.AREA, 1_000.0, LingerPace.ACTIVE)
        val bus = monday.plusMinutes(95).toInstant().toEpochMilli()
        stage.busAt = bus
        stage.timetableOutages = 2..100
        runner.start(Routine("r", "Bus", listOf(Step(home, minutes = 40), Step(work, by = Travel.TRANSIT))))
        minutes(43)
        assertEquals("Leaving for Work at 09:35", runner.status.value!!.text)
    }

    @Test fun `gets to the stop in time for the bus`() = day { stage, runner ->
        // Out of reach of the wandering, so that the ride is not over at once.
        val far = work.copy(at = Geo.destination(home.at, 90.0, 5_000.0))
        stage.wander = LingerConfig(LingerMode.AREA, 1_000.0, LingerPace.ACTIVE)
        stage.busAt = monday.plusMinutes(100).toInstant().toEpochMilli()
        runner.start(Routine("r", "Bus", listOf(Step(home, minutes = 30), Step(far, by = Travel.TRANSIT))))
        minutes(99)
        assertEquals("Leaving for Work at 09:40", runner.status.value!!.text)
        assertTrue("can still be skipped", runner.status.value!!.staying)
        val stop = stage.state.value.route!!.route.path.last().latLng
        assertTrue("at the stop", Geo.distance(stage.state.value.position!!, stop) < 100)
        assertTrue("the walk over is not a trip of its own", stage.history.isEmpty())
        minutes(4)
        assertEquals("On the way to Work", runner.status.value!!.text)
        assertTrue("on the bus", stage.state.value.route!!.travelled > 50)
        assertTrue(stage.history.single().trip!!.halts.isEmpty())
    }

    /** Lets a wandering routine reach the wait at the stop for a bus at 09:40. */
    private fun TestScope.waitAtStop(stage: FakeStage, runner: RoutineRunner) {
        stage.wander = LingerConfig(LingerMode.AREA, 100.0, LingerPace.ACTIVE)
        stage.busAt = monday.plusMinutes(100).toInstant().toEpochMilli()
        runner.start(Routine("r", "Bus", listOf(Step(home, minutes = 30), Step(work, by = Travel.TRANSIT))))
        minutes(92)
        assertEquals("waits at the stop", MoveMode.ROUTE, stage.state.value.mode)
        assertTrue(runner.status.value!!.staying)
    }

    @Test fun `a walk of no length arrives at once`() {
        val session = MockSession()
        val spot = home.at.toRoutePoint()
        session.startRoute(SavedRoute("", "To the stop", track = listOf(spot, spot), path = listOf(spot, spot)))
        repeat(3) { session.tick(1.0) }
        assertTrue(session.state.value.route!!.finished)
        assertTrue(Geo.distance(session.state.value.position!!, home.at) < 1)
    }

    @Test fun `the wait at the stop can be skipped`() = day { stage, runner ->
        waitAtStop(stage, runner)
        runner.skip()
        minutes(1)
        assertEquals("On the way to Work", runner.status.value!!.text)
        assertTrue(stage.state.value.route!!.travelled > 20)
    }

    @Test fun `a pause at the stop does not delay the bus`() = day { stage, runner ->
        waitAtStop(stage, runner)
        val stop = stage.state.value.position!!
        assertTrue(stage.state.value.route!!.finished)
        stage.session.pause()
        minutes(4)
        stage.session.resume()
        minutes(3)
        assertEquals("does not walk over again", 0.0, Geo.distance(stop, stage.state.value.position!!), 0.5)
        assertTrue(runner.status.value!!.staying)
        minutes(2)
        assertEquals("On the way to Work", runner.status.value!!.text)
    }

    @Test fun `a pause before walking to the stop is kept`() = day { stage, runner ->
        stage.wander = LingerConfig(LingerMode.AREA, 100.0, LingerPace.ACTIVE)
        stage.busAt = monday.plusMinutes(45).toInstant().toEpochMilli()
        runner.start(Routine("r", "Bus", listOf(Step(home, minutes = 30), Step(work, by = Travel.TRANSIT))))
        minutes(20)
        // Straying far from where the way was looked up makes the runner ask again, which leaves time to pause.
        stage.session.teleport("Home", Geo.destination(home.at, 0.0, 400.0), true, stage.wander)
        minutes(10)
        advanceTimeBy(200)
        stage.session.pause()
        minutes(3)
        assertEquals(RunState.PAUSED, stage.state.value.run)
        assertEquals(MoveMode.LINGER, stage.state.value.mode)
        stage.session.resume()
        minutes(1)
        assertEquals(MoveMode.ROUTE, stage.state.value.mode)
    }

    @Test fun `somewhere around the corner is walked to`() = day { stage, runner ->
        val corner = Place("", "Corner", Geo.destination(home.at, 90.0, 30.0))
        runner.start(Routine("r", "Near", listOf(Step(home, minutes = 5, linger = false), Step(corner, by = Travel.WALK, linger = false))))
        val jump = longestJump(stage, 10)
        assertTrue("moved $jump m in a second", jump < 5)
        assertTrue(near(stage, corner))
        assertTrue(stage.asked.isEmpty())
    }

    @Test fun `a run saved by an older version still loads`() {
        val json = Json.encodeToString(RoutineRun.serializer(), RoutineRun(commute, 1, 5L))
        assertFalse("defaults are left out, as in older files", "lap" in json || "\"at\":null" in json)
        assertEquals(RoutineRun(commute, 1, 5L, lap = 0, at = null), Json.decodeFromString(RoutineRun.serializer(), json))
    }

    @Test fun `a routine of nothing but jumps does not spin`() = day { _, runner ->
        runner.start(Routine("r", "Hop", listOf(Step(home, minutes = 0), Step(work, minutes = 0)), AtEnd.REPEAT))
        minutes(2)
        assertNotNull(runner.status.value)
    }

    @Test fun `waits for the bus it looked up`() = day { stage, runner ->
        stage.busAt = monday.plusMinutes(37).toInstant().toEpochMilli()
        runner.start(Routine("r", "Bus", listOf(Step(home, minutes = 30, linger = false), Step(work, by = Travel.TRANSIT, linger = false))))
        minutes(33)
        assertEquals("Leaving for Work at 08:37", runner.status.value!!.text)
        assertTrue(near(stage, home))
        assertEquals("asked for the time of leaving", monday.plusMinutes(30).toInstant().toEpochMilli(), stage.asked.single().second)
        minutes(6)
        assertEquals("On the way to Work", runner.status.value!!.text)
        assertFalse(near(stage, home))
    }

    @Test fun `walks when no bus runs, and goes straight when offline`() = day { stage, runner ->
        val bus = Routine("r", "Bus", listOf(Step(home, minutes = 1, linger = false), Step(work, by = Travel.TRANSIT, linger = false)))
        runner.start(bus)
        minutes(20)
        assertEquals(listOf(DirectionsMode.TRANSIT, DirectionsMode.WALK), stage.asked.map { it.first })
        assertTrue(near(stage, work))
        stage.online = false
        runner.start(bus)
        minutes(10)
        assertTrue(near(stage, work))
    }

    @Test fun `skipping leaves at once`() = day { stage, runner ->
        runner.start(commute)
        minutes(1)
        runner.skip()
        minutes(1)
        assertEquals("On the way to Work", runner.status.value!!.text)
        assertFalse(near(stage, home))
    }

    @Test fun `stopping by hand ends the routine for good`() = day { stage, runner ->
        runner.start(commute)
        minutes(1)
        stage.session.stop()
        minutes(120)
        assertNull(runner.status.value)
        assertFalse(stage.state.value.active)
        assertNull(stage.run)
    }

    @Test fun `stopping while the way is looked up does not start mocking again`() = day { stage, runner ->
        stage.session.teleport("Here", home.at)
        runner.start(Routine(name = "Work", steps = listOf(Step(work, by = Travel.WALK))))
        stage.session.stop()
        minutes(5)
        assertFalse(stage.state.value.active)
    }

    @Test fun `the joystick takes over`() = day { stage, runner ->
        runner.start(commute)
        minutes(1)
        stage.session.showJoystick(true)
        stage.session.stick(1.0, 0.0, true)
        minutes(1)
        assertNull(runner.status.value)
        assertTrue(stage.state.value.active)
    }

    @Test fun `a joystick left open does not end the routine`() = day { stage, runner ->
        stage.session.teleport("Here", work.at)
        stage.session.showJoystick(true)
        val quick = commute.copy(steps = commute.steps.map { it.copy(linger = false, by = Travel.TELEPORT) })
        runner.start(quick)
        minutes(1)
        assertEquals(0, runner.status.value!!.step)
        minutes(31)
        assertEquals(1, runner.status.value!!.step)
        stage.session.stick(1.0, 0.0, true)
        minutes(1)
        assertNull("steering still takes over", runner.status.value)
    }

    @Test fun `a resumed way is named after the place before it`() {
        assertEquals("Home", RoutineRun(commute, step = 1).origin)
        assertEquals("nothing came before", "", RoutineRun(commute, step = 0).origin)
        assertEquals("the round starts over", "Gym", RoutineRun(commute, step = 0, lap = 1).origin)
    }

    @Test fun `a saved routine starts at its first place even after its steps were rearranged`() = day { stage, runner ->
        val moved = Routine("r", "Moved", listOf(Step(work, by = Travel.WALK, minutes = 5), Step(home, by = Travel.WALK)))
        stage.session.teleport("Here", home.at)
        runner.start(moved)
        assertTrue(near(stage, work))
        minutes(6)
        assertEquals("On the way to Home", runner.status.value!!.text)
    }

    @Test fun `being cut off while the way is looked up does not lose the routine`() = day { stage, runner ->
        stage.session.teleport("Here", home.at)
        runner.start(commute, from = 1)
        assertEquals("still looking", null, runner.status.value)
        assertEquals(RoutineRun(commute, 1, null, 0, home.at), stage.run)
        minutes(1)
        assertEquals("On the way to Work", runner.status.value!!.text)
        runner.cancel()
        assertNull(stage.run)
    }

    @Test fun `steering away while waiting to leave ends the routine`() = day { stage, runner ->
        stage.busAt = monday.plusMinutes(40).toInstant().toEpochMilli()
        stage.session.teleport("Here", home.at)
        stage.session.showJoystick(true)
        runner.start(Routine(name = "Work", steps = listOf(Step(work, by = Travel.TRANSIT))))
        minutes(2)
        assertTrue(runner.status.value!!.text.startsWith("Leaving for Work"))
        stage.session.stick(1.0, 0.0, true)
        minutes(1)
        assertNull(runner.status.value)
    }

    @Test fun `going somewhere travels when already mocking, and jumps when not`() = day { stage, runner ->
        val go = Routine(name = "Work", steps = listOf(Step(work, by = Travel.WALK, linger = false)))
        runner.start(go)
        assertTrue(near(stage, work))
        stage.session.teleport("Home", home.at)
        runner.start(go)
        minutes(2)
        assertFalse(near(stage, work))
        minutes(15)
        assertTrue(near(stage, work))
    }

    @Test fun `a pause holds the routine`() = day { stage, runner ->
        runner.start(commute)
        minutes(10)
        stage.session.pause()
        minutes(60)
        assertEquals(0, runner.status.value!!.step)
        stage.session.resume()
        minutes(2)
        assertEquals("On the way to Work", runner.status.value!!.text)
    }

    @Test fun `picks up where it was after a restart`() = day { stage, runner ->
        runner.start(commute, from = 1, until = monday.plusMinutes(10).toInstant().toEpochMilli())
        assertTrue(near(stage, work))
        minutes(9)
        assertEquals("At Work until 08:10", runner.status.value!!.text)
        minutes(2)
        assertEquals("On the way to Gym", runner.status.value!!.text)
    }

    @Test fun `a restart on the way back keeps travelling back`() = day { stage, runner ->
        val loop = Routine("r", "Loop", listOf(Step(home, minutes = 5, linger = false), Step(work, by = Travel.WALK, minutes = 5, linger = false)), AtEnd.REPEAT)
        runner.start(loop)
        minutes(5 + 15 + 5 + 3)
        val run = stage.run!!
        assertEquals(0, run.step)
        assertEquals("On the way to Home", runner.status.value!!.text)
        assertTrue("remembers where the way back began", Geo.distance(run.at!!, work.at) < 5)

        // Android restarts the app, which puts the user back where the trip began.
        stage.session.teleport("Work", run.at)
        runner.start(run.routine, run.step, run.until, run.lap)
        minutes(1)
        assertEquals("On the way to Home", runner.status.value!!.text)
        assertFalse(near(stage, home))
    }

    @Test fun `a restart goes on along a saved route instead of starting it again`() = day { stage, runner ->
        // About 2 km, so a little over half an hour on foot, and it crosses its own start halfway.
        val path = listOf(0.0 to 0.0, 0.0 to 0.005, 0.0 to 0.0, 0.0 to -0.008).map { (lat, lng) -> RoutePoint(lat, lng) }
        val river = SavedRoute("w", "River", path = path, speedKmh = 3.6)
        val steps = listOf(Step(home, minutes = 5), Step(route = river, minutes = 5, linger = false), Step(work, minutes = 5))
        val routine = Routine("r", "Walk", steps)
        runner.start(routine, from = 1)
        minutes(15)
        val before = stage.state.value
        val along = stage.session.routeProgress()!!
        assertEquals(900.0, before.route!!.travelled, 5.0)
        assertEquals("Along River", runner.status.value!!.text)

        val run = stage.run!!
        stage.session.stop()
        runCurrent()
        assertNull(runner.status.value)
        stage.session.teleport(run.origin, before.position!!)
        runner.start(run.routine, run.step, run.until, run.lap, along)
        assertTrue("no jump", Geo.distance(before.position, stage.state.value.position!!) < 2)
        assertEquals(before.route.travelled, stage.state.value.route!!.travelled, 0.01)
        minutes(5)
        assertEquals(1_200.0, stage.state.value.route!!.travelled, 10.0)
        minutes(15)
        assertTrue(runner.status.value!!.text.startsWith("At River until"))

        // Only the step that was cut off goes on. A route further on in the routine starts at its start.
        val twice = Routine("t", "Twice", listOf(steps[1].copy(minutes = 1), steps[1]))
        runner.start(twice, along = RouteProgress(0.99))
        minutes(2)
        assertEquals(1, runner.status.value!!.step)
        assertTrue(stage.state.value.route!!.travelled < 120.0)
    }

    @Test fun `walking to the start of a trip leaves the trip itself alone`() {
        val a = home.at.toRoutePoint()
        val b = work.at.toRoutePoint("Work")
        val away = Geo.destination(home.at, 180.0, 30.0)
        for (mode in listOf(TravelMode.WALK, TravelMode.DRIVE)) {
            val trip = Trip(listOf(TripLeg(mode, 0, 1, seconds = 100.0)), listOf(mode.cruise), listOf(Halt(0, 5.0)))
            val route = SavedRoute("", "To work", track = listOf(a, b), path = listOf(a, b), trip = trip)
            val joined = RoutineRunner.startingFrom(away, route)
            assertEquals(listOf(away.toRoutePoint(), a, b), joined.path)
            assertEquals(joined.path, joined.track)
            assertTrue(joined.trip!!.fits(joined.path))
            assertEquals(listOf(Halt(1, 5.0)), joined.trip.halts)
            assertEquals(if (mode == TravelMode.WALK) 1 else 2, joined.trip.legs.size)
            assertEquals("already there", route, RoutineRunner.startingFrom(home.at, route))
        }
        val plain = SavedRoute("", "Line", track = listOf(a, b), path = listOf(a, b))
        assertEquals(3, RoutineRunner.startingFrom(away, plain).path.size)
    }

    @Test fun `says so when it may not start`() = day { stage, runner ->
        stage.allowed = false
        runner.start(commute)
        assertEquals(1, stage.failures)
        assertNull(runner.status.value)
    }

    @Test fun `schedules find the next matching day`() {
        val weekdays = Schedule(8 * 60 + 30)
        assertEquals(monday.withMinute(30), weekdays.next(monday))
        assertEquals("not twice at the same moment", monday.plusDays(1).withMinute(30), weekdays.next(monday.withMinute(30)))
        val friday = monday.plusDays(4).withHour(12)
        assertEquals(monday.plusDays(7).withMinute(30), weekdays.next(friday))
        assertNull(weekdays.copy(on = false).next(monday))
        assertNull(weekdays.copy(days = emptySet()).next(monday))
        // 02:30 does not exist on the night the clocks go forward.
        val spring = ZonedDateTime.of(2027, 3, 28, 0, 0, 0, 0, zone)
        assertTrue(Schedule(150, (1..7).toSet()).next(spring)!!.isAfter(spring))
    }

    @Test fun `staying until a time`() {
        val step = Step(home, until = 17 * 60 + 30)
        fun leave(at: ZonedDateTime) = step.leaveAt(at.toInstant().toEpochMilli(), zone)
        val due = monday.withHour(17).withMinute(30)
        assertEquals(due.toInstant().toEpochMilli(), leave(monday))
        assertEquals("late, so off again at once", due.plusMinutes(5).toInstant().toEpochMilli(), leave(due.plusMinutes(5)))
        val night = Step(home, until = 7 * 60)
        val evening = monday.withHour(23)
        assertEquals(monday.plusDays(1).withHour(7).toInstant().toEpochMilli(), night.leaveAt(evening.toInstant().toEpochMilli(), zone))
    }

    @Test fun `commands`() {
        val library = Library(favorites = listOf(home), routines = listOf(commute))
        fun parse(action: String, vararg extras: Pair<String, String>) = Command.parse(Command.PREFIX + action, library, mapOf(*extras)::get)
        fun step(c: Command) = (c as Command.Run).routine.steps.single()

        assertEquals(home, step(parse("TELEPORT", "to" to "home")).place)
        val spot = step(parse("GO", "to" to "43.31, -1.98", "by" to "Transit", "linger" to "true"))
        assertEquals(LatLng(43.31, -1.98), spot.place!!.at)
        assertEquals(Travel.TRANSIT, spot.by)
        assertTrue(spot.linger)
        assertFalse(step(parse("TELEPORT", "to" to "geo:43.31,-1.98")).linger)
        assertEquals(Travel.WALK, step(parse("GO", "to" to "Home")).by)
        assertEquals(commute, (parse("ROUTINE", "name" to "commute") as Command.Run).routine)
        assertEquals(Command.Stop, parse("STOP"))
        for (bad in listOf(parse("TELEPORT"), parse("TELEPORT", "to" to "nowhere"), parse("GO", "to" to "Home", "by" to "rocket"), parse("ROUTINE", "name" to "x"), parse("BOOM"))) {
            assertTrue(bad is Command.Invalid)
        }
        assertTrue(Command.parse(null, library) { null } is Command.Invalid)
    }

    @Test fun `opening the joystick and closing it again does not end a stay`() = day { stage, runner ->
        val quick = commute.copy(steps = commute.steps.map { it.copy(linger = false, by = Travel.TELEPORT) })
        runner.start(quick)
        minutes(1)
        stage.session.showJoystick(true)
        minutes(1)
        assertEquals(0, runner.status.value!!.step)
        stage.session.showJoystick(false)
        minutes(30)
        assertEquals(1, runner.status.value!!.step)
        stage.session.showJoystick(true)
        minutes(1)
        assertNotNull(runner.status.value)
        stage.session.stick(1.0, 0.0, true)
        minutes(1)
        assertNull("steering still takes over", runner.status.value)
    }

    @Test fun `the slightest steering takes over from a way or from wandering`() {
        val at = home.at
        for (mode in listOf(MoveMode.ROUTE, MoveMode.LINGER)) {
            val moving = MockState(run = RunState.RUNNING, mode = mode, position = at)
            assertTrue(Steering(moving).tookOver(moving.copy(mode = MoveMode.JOYSTICK)))
        }
        val pinned = MockState(run = RunState.RUNNING, mode = MoveMode.PINNED, position = at)
        val open = pinned.copy(mode = MoveMode.JOYSTICK, joystick = JoystickState(visible = true))
        assertFalse(Steering(pinned).tookOver(open))
        assertFalse("open from before", Steering(open).tookOver(open))
        assertTrue(Steering(pinned).tookOver(open.copy(speedMps = 1.0)))
        assertTrue(Steering(pinned).tookOver(open.copy(joystick = open.joystick.copy(cruise = true))))
        assertTrue("moved and stopped again", Steering(pinned).tookOver(open.copy(position = work.at)))
        assertFalse("left behind", Steering(open.copy(speedMps = 1.0)).tookOver(open.copy(position = work.at)))
        val locked = open.copy(joystick = open.joystick.copy(cruise = true))
        assertFalse("locked, but not on the move yet", Steering(locked).tookOver(locked.copy(position = work.at, speedMps = 1.0)))
    }

    @Test fun `pausing while the way is looked up holds the routine`() = day { stage, runner ->
        stage.online = false
        runner.start(Routine("r", "Walk", listOf(Step(home, minutes = 5, linger = false), Step(work, by = Travel.WALK, linger = false))))
        minutes(5)
        advanceTimeBy(2_000)
        assertEquals("still looking", MoveMode.PINNED, stage.state.value.mode)
        stage.session.pause()
        minutes(5)
        assertEquals(RunState.PAUSED, stage.state.value.run)
        assertEquals(MoveMode.PINNED, stage.state.value.mode)
        assertNotNull(runner.status.value)
        stage.session.resume()
        minutes(1)
        assertEquals("On the way to Work", runner.status.value!!.text)
        assertEquals(MoveMode.ROUTE, stage.state.value.mode)
    }

    @Test fun `skipping while paused leaves for a later bus at once`() = day { stage, runner ->
        stage.busAt = monday.plusMinutes(60).toInstant().toEpochMilli()
        runner.start(Routine("r", "Bus", listOf(Step(home, minutes = 5, linger = false), Step(work, by = Travel.TRANSIT, linger = false))))
        minutes(1)
        runner.skip()
        advanceTimeBy(200)
        stage.session.pause()
        minutes(2)
        assertEquals("held", RunState.PAUSED, stage.state.value.run)
        runner.skip()
        minutes(1)
        assertEquals("one skip is enough", MoveMode.ROUTE, stage.state.value.mode)
        assertEquals("On the way to Work", runner.status.value!!.text)
    }

    @Test fun `repeat routine pauses and resumes cleanly during return lap`() = day { stage, runner ->
        val loopRoutine = Routine(
            "r",
            "Loop",
            listOf(
                Step(home, minutes = 5, linger = false),
                Step(work, by = Travel.WALK, minutes = 5, linger = false),
            ),
            AtEnd.REPEAT,
        )
        runner.start(loopRoutine)
        minutes(5 + 15 + 5 + 3)
        assertEquals("On the way to Home", runner.status.value!!.text)
        assertEquals(1, stage.run!!.lap)
        assertEquals(0, stage.run!!.step)
        assertEquals(MoveMode.ROUTE, stage.state.value.mode)

        stage.session.pause()
        val frozen = stage.state.value.route!!.travelled
        minutes(20)
        assertEquals(RunState.PAUSED, stage.state.value.run)
        assertEquals(frozen, stage.state.value.route!!.travelled, 1e-6)
        assertEquals("On the way to Home", runner.status.value!!.text)
        assertEquals(1, stage.run!!.lap)

        stage.session.resume()
        minutes(8)
        assertTrue(near(stage, home))
        assertTrue(runner.status.value!!.text.startsWith("At Home until"))
        assertEquals(1, stage.run!!.lap)
        minutes(6)
        assertEquals("On the way to Work", runner.status.value!!.text)
        assertEquals(1, stage.run!!.step)
        assertEquals(1, stage.run!!.lap)
    }
}
