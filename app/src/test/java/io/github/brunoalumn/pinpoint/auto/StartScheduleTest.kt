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

    @Test fun `spring-forward DST gap orders routines chronologically and fall-back never double-fires`() {
        val madrid = ZoneId.of("Europe/Madrid")
        // Spring forward: 2027-03-28 02:00 jumps to 03:00 (+02:00). 02:30 resolves to 03:30+02:00, after 03:15+02:00.
        val beforeSpring = ZonedDateTime.of(2027, 3, 28, 1, 30, 0, 0, madrid).toInstant().toEpochMilli()
        val spring315 = ZonedDateTime.of(2027, 3, 28, 3, 15, 0, 0, madrid).toInstant().toEpochMilli()
        val spring330 = ZonedDateTime.of(2027, 3, 28, 3, 30, 0, 0, madrid).toInstant().toEpochMilli()
        val monday230 = ZonedDateTime.of(2027, 3, 29, 2, 30, 0, 0, madrid).toInstant().toEpochMilli()

        val phoneSpring = FakePhone(listOf(daily("A", 2, 30), daily("B", 3, 15)), beforeSpring).apply { zone = madrid }
        val schedSpring = StartSchedule(phoneSpring)
        schedSpring.schedule(phoneSpring.routines)
        assertEquals(spring315, phoneSpring.pending)
        phoneSpring.passTo(spring315); phoneSpring.fire(schedSpring)
        assertEquals(listOf("B"), phoneSpring.started)
        assertEquals(spring330, phoneSpring.pending)
        phoneSpring.passTo(spring330); phoneSpring.fire(schedSpring)
        assertEquals(listOf("B", "A"), phoneSpring.started)
        assertEquals(monday230, phoneSpring.pending)

        // Fall back: 2026-10-25 repeats 02:00..03:00 (+02:00 then +01:00).
        val first200 = ZonedDateTime.of(2026, 10, 25, 2, 0, 0, 0, madrid).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val first230 = ZonedDateTime.of(2026, 10, 25, 2, 30, 0, 0, madrid).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val second215 = ZonedDateTime.of(2026, 10, 25, 2, 15, 0, 0, madrid).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        val nextDay230 = ZonedDateTime.of(2026, 10, 26, 2, 30, 0, 0, madrid).toInstant().toEpochMilli()

        val phoneFall = FakePhone(listOf(daily("A", 2, 30)), first200).apply { zone = madrid }
        val schedFall = StartSchedule(phoneFall)
        schedFall.schedule(phoneFall.routines)
        assertEquals(first230, phoneFall.pending)
        phoneFall.passTo(first230); phoneFall.fire(schedFall)
        assertEquals(listOf("A"), phoneFall.started)
        // Re-scheduling during the repeated 02:15 (+01:00) hour must not re-schedule or double-fire today.
        phoneFall.passTo(second215)
        schedFall.schedule(phoneFall.routines)
        assertEquals(nextDay230, phoneFall.pending)
    }

    @Test fun `late alarm across midnight picks the newer routine and avoids re-firing it`() {
        // 2026-12-21 is Monday (dayOfWeek = 1); 2026-12-22 is Tuesday (dayOfWeek = 2).
        val mon2355 = Routine("A", "Late", listOf(Step(home)), schedule = Schedule(23 * 60 + 55, setOf(1), on = true))
        val tue0005 = Routine("B", "Early", listOf(Step(home)), schedule = Schedule(5, setOf(2), on = true))
        val phone = FakePhone(listOf(mon2355, tue0005), at(23, 50, day = 21))
        val schedule = StartSchedule(phone)
        schedule.schedule(phone.routines)
        assertEquals(at(23, 55, day = 21), phone.pending)

        // Alarm arrives late on Tuesday at 00:06: B (00:05) supersedes A (23:55) and is not scheduled again until next week.
        phone.passTo(at(0, 6, day = 22))
        schedule.onAlarm(at(23, 55, day = 21))
        assertEquals(listOf("Early"), phone.started)
        assertEquals(at(23, 55, day = 28), phone.pending)
    }
}
