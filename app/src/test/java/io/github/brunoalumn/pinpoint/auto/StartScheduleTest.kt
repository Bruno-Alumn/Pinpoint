package io.github.brunoalumn.pinpoint.auto

import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class StartScheduleTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val home = Place("1", "Home", LatLng(43.3183, -1.9812))

    /** A Monday. */
    private fun at(hour: Int, minute: Int, second: Int = 0, day: Int = 21): Long =
        ZonedDateTime.of(2026, 12, day, hour, minute, second, 0, madrid).toInstant().toEpochMilli()

    private fun daily(name: String, hour: Int, minute: Int = 0) =
        Routine(name, name, listOf(Step(home)), schedule = Schedule(hour * 60 + minute, days = (1..7).toSet()))

    /** Holds one alarm, like Android. Real time goes on whatever the clock is set to. */
    private inner class FakePhone(override var routines: List<Routine>, var clock: Long) : StartSchedule.Phone {
        override var zone: ZoneId = madrid
        override var alarmAt: Long? = null
        var pending: Long? = null
        var realTime = 10_000_000L
        val started = mutableListOf<String>()

        override val isAlarmPending get() = pending != null
        override fun now() = clock
        override fun elapsed() = realTime
        override fun setAlarm(time: Long?) { pending = time }
        override fun start(routine: Routine) { started += routine.name }

        fun pass(ms: Long) { clock += ms; realTime += ms }
        fun passTo(time: Long) = pass(time - clock)

        /** The alarm goes off, as Android delivers it. */
        fun fire(schedule: StartSchedule) {
            val time = pending!!
            pending = null
            schedule.onAlarm(time)
        }
    }

    @Test fun `each alarm starts its routine and sets the next one`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 9)), at(7, 0))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        assertEquals(at(8, 0), phone.pending)
        assertEquals(at(8, 0), phone.alarmAt)

        phone.passTo(at(8, 0, 1)); phone.fire(schedule)
        assertEquals(at(9, 0), phone.pending)
        phone.passTo(at(9, 0, 1)); phone.fire(schedule)
        assertEquals(at(8, 0, day = 22), phone.pending)
        assertEquals(at(8, 0, day = 22), phone.alarmAt)
        assertEquals(listOf("A", "B"), phone.started)
    }

    @Test fun `a time that comes round again starts nothing but keeps the alarm`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 0))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 0)); phone.fire(schedule)

        phone.pass(20_000)
        phone.clock = at(7, 59, 50)
        schedule.schedule(phone.routines)
        assertEquals(at(8, 0), phone.pending)
        phone.pass(10_000); phone.fire(schedule)
        assertEquals(listOf("A"), phone.started)
        assertEquals("the next alarm must not be lost", at(8, 0, day = 22), phone.pending)
        assertEquals(at(8, 0, day = 22), phone.alarmAt)
    }

    @Test fun `times that come round again start nothing twice, in whatever order`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 8, 5), daily("C", 8, 10)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.passTo(at(8, 5)); phone.fire(schedule)
        assertEquals(listOf("A", "B"), phone.started)

        phone.clock = at(7, 59)
        schedule.schedule(phone.routines)
        repeat(3) { phone.passTo(phone.pending!!); phone.fire(schedule) }
        assertEquals(listOf("A", "B", "C"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `a routine that came due since a repeated alarm still starts`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 8, 2)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.clock = at(7, 59)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 3)); phone.fire(schedule)
        assertEquals(listOf("A", "B"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `setting the clock back long after a start, or by a day, starts it again`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.pass(3 * 3_600_000L)
        phone.clock = at(7, 59)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 0)); phone.fire(schedule)
        assertEquals(2, phone.started.size)

        phone.clock = at(7, 59, day = 20)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 0, day = 20)); phone.fire(schedule)
        assertEquals(3, phone.started.size)
    }

    @Test fun `the spare alarm starts what the exact one did not, once`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(8, 1))
        val schedule = StartSchedule(phone)
        schedule.onAlarm(at(8, 0))
        schedule.onAlarm(at(8, 0))
        phone.pass(2 * 3_600_000L)
        schedule.onAlarm(at(8, 0))
        assertEquals(listOf("A"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `an alarm that is running late is set again, not skipped`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 0))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 3))
        // A new process knows only what is on disk.
        val restarted = StartSchedule(phone)
        restarted.schedule(phone.routines)
        assertEquals(at(8, 0), phone.pending)
        phone.fire(restarted)
        assertEquals(listOf("A"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `alarms Android dropped, or from too long ago, are not made up for`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 0))
        StartSchedule(phone).schedule(phone.routines)
        phone.passTo(at(8, 3))
        phone.pending = null
        StartSchedule(phone).schedule(phone.routines)
        assertEquals(at(8, 0, day = 22), phone.pending)

        phone.passTo(at(8, 31, day = 22))
        StartSchedule(phone).schedule(phone.routines)
        assertEquals(at(8, 0, day = 23), phone.pending)
        assertEquals(emptyList<String>(), phone.started)
    }

    @Test fun `a routine switched off while its alarm is late does not start`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 9)), at(7, 0))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 3))
        phone.routines = phone.routines.map { if (it.name == "A") it.copy(schedule = it.schedule!!.copy(on = false)) else it }
        schedule.schedule(phone.routines)
        phone.fire(schedule)
        assertEquals(emptyList<String>(), phone.started)
        assertEquals(at(9, 0), phone.pending)
    }

    @Test fun `an alarm that comes a moment early does not set itself again`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 59, 58))
        val schedule = StartSchedule(phone)
        schedule.onAlarm(at(8, 0))
        assertEquals(listOf("A"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `an alarm far too early starts nothing and is set again`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 50))
        val schedule = StartSchedule(phone)
        schedule.onAlarm(at(8, 0))
        assertEquals(emptyList<String>(), phone.started)
        assertEquals(at(8, 0), phone.pending)
        phone.passTo(at(8, 0)); phone.fire(schedule)
        assertEquals("it still runs when it is due", listOf("A"), phone.started)
    }

    @Test fun `another time zone moves the alarm`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 0))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        phone.zone = ZoneId.of("Europe/London")
        schedule.schedule(phone.routines)
        assertEquals(at(9, 0), phone.pending)
    }

    @Test fun `with nothing scheduled there is no alarm`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 0))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        phone.routines = emptyList()
        schedule.schedule(phone.routines)
        assertNull(phone.pending)
        assertNull(phone.alarmAt)
        schedule.onAlarm(0L)
        assertEquals(emptyList<String>(), phone.started)
    }

    @Test fun `both alarms after a long sleep start the newest routine once`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 8, 2)), at(8, 3))
        val schedule = StartSchedule(phone)
        schedule.onAlarm(at(8, 0))
        schedule.onAlarm(at(8, 0))
        assertEquals(listOf("B"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `what a late alarm started does not start again when its time comes round`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 8, 2)), at(8, 3))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.pass(60_000)
        phone.clock = at(8, 1)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 2)); phone.fire(schedule)
        assertEquals(listOf("B"), phone.started)

        // Nor does the one that B took over from.
        phone.clock = at(7, 59)
        schedule.schedule(phone.routines)
        repeat(2) { phone.passTo(phone.pending!!); phone.fire(schedule) }
        assertEquals(listOf("B"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `what a repeated alarm started does not start again either`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 8, 2)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.clock = at(7, 59)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 3)); phone.fire(schedule)
        schedule.onAlarm(at(8, 0))
        phone.clock = at(8, 1)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 2)); phone.fire(schedule)
        assertEquals(listOf("A", "B"), phone.started)
    }

    @Test fun `scheduling while a repeated alarm is late does not skip a routine due since`() {
        val phone = FakePhone(listOf(daily("A", 8), daily("B", 8, 2)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.clock = at(7, 59)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 3))
        schedule.schedule(phone.routines)
        phone.fire(schedule)
        assertEquals(listOf("A", "B"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `a routine added after the clock was set back still starts`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.clock = at(7, 50)
        phone.routines += daily("C", 7, 55)
        schedule.schedule(phone.routines)
        phone.passTo(at(7, 55)); phone.fire(schedule)
        assertEquals(listOf("A", "C"), phone.started)
    }

    @Test fun `a routine moved to a later time starts again at that time`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.routines = listOf(daily("A", 8, 5))
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 5)); phone.fire(schedule)
        assertEquals(listOf("A", "A"), phone.started)
    }

    @Test fun `scheduling right after a start does not bring it back`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 0))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        assertEquals(at(8, 0), phone.alarmAt)
        phone.passTo(at(8, 0)); phone.fire(schedule)
        assertEquals(at(8, 0, day = 22), phone.alarmAt)
        phone.pass(3 * 60_000L)
        schedule.schedule(phone.routines)
        assertEquals("already run", at(8, 0, day = 22), phone.pending)
        assertEquals(listOf("A"), phone.started)
    }

    @Test fun `a repeated alarm that is late as well starts nothing twice`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(8, 0))
        val schedule = StartSchedule(phone)
        phone.pending = at(8, 0); phone.fire(schedule)
        phone.pass(5 * 60_000L)
        phone.clock = at(7, 40)
        schedule.schedule(phone.routines)
        phone.passTo(at(8, 29)); phone.fire(schedule)
        assertEquals(listOf("A"), phone.started)
        assertEquals(at(8, 0, day = 22), phone.pending)
    }

    @Test fun `daily routines start every day, even in quick succession`() {
        val phone = FakePhone(listOf(daily("A", 8)), at(7, 59))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        repeat(3) { day ->
            // The clock is moved on by hand, so hardly any real time goes by.
            phone.clock = at(8, 0, day = 21 + day)
            phone.fire(schedule)
        }
        assertEquals(listOf("A", "A", "A"), phone.started)
        assertEquals(at(8, 0, day = 24), phone.pending)
    }
}
