package io.github.brunoalumn.pinpoint.auto

import io.github.brunoalumn.pinpoint.auto.Automation.Companion.MAX_EARLY_ALARM_MS
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Decides when the start alarm goes off and which routine it starts. One alarm stands for all routines, so it must never be lost. */
internal class StartSchedule(private val phone: Phone) {
    /** What it needs of the phone. */
    interface Phone {
        val zone: ZoneId

        /** Every routine as saved now. */
        val routines: List<Routine>

        /** When the alarm was set for. Kept on disk. */
        var alarmAt: Long?

        /** Whether Android still holds the alarm. It drops it when the phone is off or the app was stopped by force. */
        val isAlarmPending: Boolean

        fun now(): Long
        fun elapsed(): Long
        fun setAlarm(time: Long?)
        fun start(routine: Routine)
    }

    /** The starts already dealt with, by routine and time due, and when that was in real time. */
    private val handled = mutableMapOf<Pair<String, Long>, Long>()

    /** Sets the alarm for whichever routine of [routines] is due next. */
    @Synchronized
    fun schedule(routines: List<Routine>) {
        val late = phone.alarmAt?.takeIf { Automation.isRunningLate(it, phone.now()) }
        // An alarm still to come goes off at once when set again. Setting the next one instead would skip this one.
        // One that Android has dropped is not made up for.
        if (late != null && phone.isAlarmPending) phone.setAlarm(late)
        else setNext(routines, phone.now())
    }

    /** Runs whatever was due at [time] or since, unless the alarm came at the wrong time altogether, and sets the next alarm in any case. */
    @Synchronized
    fun onAlarm(time: Long) {
        val now = phone.now()
        val elapsed = phone.elapsed()
        val routines = phone.routines
        // Two alarms for a time may arrive together after a long sleep, and setting the clock back can bring the same times round again.
        handled.values.removeAll { elapsed - it >= HANDLED_FOR_MS }
        val due = Automation.dueRoutines(routines, time, now, phone.zone).filter { (routine, at) -> routine.id to at !in handled }
        // The last one due takes over from the others, so none of them is still to come.
        due.forEach { (routine, at) -> handled[routine.id to at] = elapsed }
        due.maxByOrNull { it.second }?.let { phone.start(it.first) }
        // Far too early, after the clock was set back, its time is still to come.
        setNext(routines, if (time - now > MAX_EARLY_ALARM_MS) now else maxOf(time, now))
    }

    private fun setNext(routines: List<Routine>, after: Long) {
        val from = ZonedDateTime.ofInstant(Instant.ofEpochMilli(after), phone.zone)
        val next = Automation.nextScheduledTime(routines, from)?.toInstant()?.toEpochMilli()
        if (phone.alarmAt != next) phone.alarmAt = next
        phone.setAlarm(next)
    }

    private companion object {
        /** Long enough for the clock to be set back and the alarm to be late on top. After that, going back in time is taken as meant. */
        const val HANDLED_FOR_MS = 2 * 60 * 60_000L
    }
}
