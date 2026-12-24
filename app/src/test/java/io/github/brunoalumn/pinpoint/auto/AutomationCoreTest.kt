package io.github.brunoalumn.pinpoint.auto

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
        override fun play(route: SavedRoute): Boolean {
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
}
