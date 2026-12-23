package io.github.brunoalumn.pinpoint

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
import io.github.brunoalumn.pinpoint.core.LatLng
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
        var busAt: Long? = null
        var run: RoutineRun? = null
        var alarm: Long? = null
        var failures = 0
        override val state get() = session.state
        override val zone get() = this@RoutineTest.zone
        override fun now() = monday.toInstant().toEpochMilli() + scope.currentTime
        override fun teleport(place: Place, linger: Boolean) = allowed.also { if (it) session.teleport(place.name, place.at, linger) }
        override fun play(route: SavedRoute) = allowed.also { if (it) session.startRoute(route) }
        override fun stop() = session.stop()
        override suspend fun directions(from: LatLng, to: LatLng, mode: DirectionsMode, departAt: Long): List<Suggestion> {
            asked += mode to departAt
            delay(500)
            if (!online) throw IOException()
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
}
