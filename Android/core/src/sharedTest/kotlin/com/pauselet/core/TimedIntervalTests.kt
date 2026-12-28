package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * [Schedule.TimedInterval]: a repeat interval pinned to the clock ("every 50
 * minutes from 05:40, Mon–Fri, until 13:00") rather than to the last fire, so
 * it can stay in step with another app's breaks.
 */
class TimedIntervalTests {
    /** The customer's timetable. 9 Mar 2026 is a Monday. */
    private val weekdaysMonFri = setOf(2, 3, 4, 5, 6)
    private val customer = Schedule.TimedInterval(
        minutes = 50, startHour = 5, startMinute = 40,
        endHour = 13, endMinute = 0, weekdays = weekdaysMonFri,
    )

    private fun reminder(schedule: Schedule, createdAt: Instant, lastFiredAt: Instant? = null) =
        Reminder(
            title = "Break soon", schedule = schedule,
            createdAt = createdAt, lastFiredAt = lastFiredAt,
        )

    /** The customer's reminder, last fired on Monday at [hour]:[minute]. */
    private fun firedMonday(hour: Int, minute: Int) = reminder(
        customer, createdAt = date(2026, 3, 9), lastFiredAt = date(2026, 3, 9, hour, minute),
    )

    /** Steps the schedule's own slots forward from the reminder's anchor. */
    private fun slots(reminder: Reminder, count: Int, zone: ZoneId = UTC): List<Instant> {
        var sim = reminder
        val result = mutableListOf<Instant>()
        repeat(count) {
            val slot = Scheduler.nextScheduleSlot(sim, zone) ?: return result
            result += slot
            sim = sim.copy(lastFiredAt = slot)
        }
        return result
    }

    // MARK: The grid

    @Test
    fun customerTimetableRunsFromStartToEndThenNextDay() {
        val r = reminder(customer, createdAt = date(2026, 3, 9, 5, 0))
        val expected = listOf(
            5 to 40, 6 to 30, 7 to 20, 8 to 10, 9 to 0, 9 to 50, 10 to 40, 11 to 30, 12 to 20,
        ).map { (hour, minute) -> date(2026, 3, 9, hour, minute) } + date(2026, 3, 10, 5, 40)
        assertEquals(expected, slots(r, 10))
    }

    @Test
    fun endTimeIsInclusive() {
        val schedule = customer.copy(endHour = 12, endMinute = 20)
        val r = reminder(schedule, createdAt = date(2026, 3, 9, 12, 0))
        assertEquals(
            listOf(date(2026, 3, 9, 12, 20), date(2026, 3, 10, 5, 40)), slots(r, 2),
        )
    }

    @Test
    fun afterFridaysLastSlotTheNextIsMonday() {
        val r = reminder(
            customer, createdAt = date(2026, 3, 9), lastFiredAt = date(2026, 3, 13, 12, 20),
        )
        assertEquals(date(2026, 3, 16, 5, 40), Scheduler.nextScheduleSlot(r, UTC))
    }

    @Test
    fun withoutAnEndTheGridRunsToMidnight() {
        val schedule = Schedule.TimedInterval(
            minutes = 50, startHour = 22, startMinute = 0,
            endHour = null, endMinute = null, weekdays = (1..7).toSet(),
        )
        val r = reminder(schedule, createdAt = date(2026, 3, 9, 21, 0))
        assertEquals(
            listOf(
                date(2026, 3, 9, 22, 0), date(2026, 3, 9, 22, 50), date(2026, 3, 9, 23, 40),
                date(2026, 3, 10, 22, 0),
            ),
            slots(r, 4),
        )
    }

    @Test
    fun aReminderCreatedMidMorningJoinsTheGrid() {
        val r = reminder(customer, createdAt = date(2026, 3, 9, 9, 5))
        assertEquals(date(2026, 3, 9, 9, 50), Scheduler.nextScheduleSlot(r, UTC))
    }

    @Test
    fun noWeekdaysNeverFires() {
        val schedule = Schedule.TimedInterval(
            minutes = 30, startHour = 9, startMinute = 0,
            endHour = null, endMinute = null, weekdays = emptySet(),
        )
        val r = reminder(schedule, createdAt = date(2026, 3, 9))
        assertNull(Scheduler.nextScheduleSlot(r, UTC))
        assertNull(Scheduler.nextFireDate(r, date(2026, 3, 9), UTC))
    }

    @Test
    fun slotsKeepTheirClockTimesAcrossDst() {
        val newYork = ZoneId.of("America/New_York")
        // Clocks go forward at 02:00 on Sunday 8 Mar 2026.
        val schedule = Schedule.TimedInterval(
            minutes = 120, startHour = 1, startMinute = 0,
            endHour = 5, endMinute = 0, weekdays = (1..7).toSet(),
        )
        val r = reminder(schedule, createdAt = date(2026, 3, 7, 23, 0, zone = newYork))
        val fired = slots(r, 3, newYork)
        assertEquals(
            listOf(
                date(2026, 3, 8, 1, 0, zone = newYork),
                date(2026, 3, 8, 3, 0, zone = newYork),
                date(2026, 3, 8, 5, 0, zone = newYork),
            ),
            fired,
        )
        // 01:00 → 03:00 on the clock is one real hour that night.
        assertEquals(seconds(3600), Duration.between(fired[0], fired[1]))
    }

    @Test
    fun latestElapsedSlotAfterAGap() {
        val r = firedMonday(6, 30)
        assertEquals(
            date(2026, 3, 9, 9, 0),
            Scheduler.latestElapsedSlot(r, date(2026, 3, 9, 9, 15), UTC),
        )
        // Over a weekend the latest elapsed slot is Friday's last one.
        assertEquals(
            date(2026, 3, 13, 12, 20),
            Scheduler.latestElapsedSlot(r, date(2026, 3, 15, 9, 0), UTC),
        )
        // Nothing elapsed since the anchor.
        assertNull(Scheduler.latestElapsedSlot(r, date(2026, 3, 9, 7, 0), UTC))
    }

    // MARK: Firing through the engine

    @Test
    fun firesOnEachSlotAndNotBetween() {
        val f = EngineFixture(listOf(firedMonday(6, 30)), now = date(2026, 3, 9, 7, 19, 55))
        assertTrue(f.engine.tick().isEmpty())
        f.clock.set(date(2026, 3, 9, 7, 20, 4))
        assertEquals(1, f.engine.tick().size)
        assertEquals(date(2026, 3, 9, 7, 20), f.engine.reminders[0].lastFiredAt)
        f.clock.set(date(2026, 3, 9, 8, 9, 0))
        assertTrue(f.engine.tick().isEmpty())
        f.clock.set(date(2026, 3, 9, 8, 10, 3))
        assertEquals(1, f.engine.tick().size)
        assertEquals(2, f.presenter.presented.size)
    }

    /**
     * Asleep through a slot, woken less than half an interval later: the slot
     * is still worth delivering.
     */
    @Test
    fun aSlotMissedByLessThanHalfAnIntervalIsDeliveredLate() {
        val f = EngineFixture(listOf(firedMonday(6, 30)), now = date(2026, 3, 9, 7, 40))
        assertEquals(1, f.engine.tick().size)
        assertEquals(1, f.presenter.presented.size)
        assertEquals(date(2026, 3, 9, 7, 20), f.engine.reminders[0].lastFiredAt)
    }

    /**
     * Woken more than half an interval after the slot: it is recorded as
     * missed, and the next slot fires on time.
     */
    @Test
    fun aSlotMissedByMoreThanHalfAnIntervalIsSkipped() {
        val f = EngineFixture(listOf(firedMonday(6, 30)), now = date(2026, 3, 9, 7, 50))
        assertTrue(f.engine.tick().isEmpty())
        assertTrue(f.presenter.presented.isEmpty())
        assertEquals(date(2026, 3, 9, 7, 20), f.engine.reminders[0].lastFiredAt)
        assertEquals(ReminderEvent.Outcome.MISSED, f.engine.events.lastOrNull()?.outcome)

        f.clock.set(date(2026, 3, 9, 8, 10, 3))
        assertEquals(1, f.engine.tick().size)
        assertEquals(1, f.presenter.presented.size)
    }

    @Test
    fun aSlotInsideQuietHoursIsSkipped() {
        val settings = Settings(
            quietHours = QuietHours(
                isEnabled = true, startHour = 12, startMinute = 0, endHour = 14, endMinute = 0,
            ),
        )
        val f = EngineFixture(
            listOf(firedMonday(11, 30)), settings, now = date(2026, 3, 9, 12, 20, 3),
        )
        assertTrue(f.engine.tick().isEmpty())
        f.clock.set(date(2026, 3, 9, 14, 0, 3))
        assertTrue(f.engine.tick().isEmpty())
        assertTrue(f.presenter.presented.isEmpty())
        assertEquals(ReminderEvent.Outcome.MISSED, f.engine.events.lastOrNull()?.outcome)
        assertEquals(
            date(2026, 3, 10, 5, 40), Scheduler.nextScheduleSlot(f.engine.reminders[0], UTC),
        )
    }

    @Test
    fun completingAheadOfASlotConsumesIt() {
        val r = firedMonday(6, 30).copy(lastAcknowledgedAt = date(2026, 3, 9, 6, 31))
        val engine = EngineFixture(listOf(r), now = date(2026, 3, 9, 7, 0)).engine
        engine.complete(r.id)
        assertEquals(date(2026, 3, 9, 7, 20), engine.reminders[0].lastFiredAt)
        assertEquals(
            date(2026, 3, 9, 8, 10), Scheduler.nextScheduleSlot(engine.reminders[0], UTC),
        )
    }

    @Test
    fun snoozeFiresOnceAndTheGridStaysPut() {
        val r = firedMonday(6, 30)
        val f = EngineFixture(listOf(r), now = date(2026, 3, 9, 7, 20, 3))
        assertEquals(1, f.engine.tick().size)
        f.engine.snooze(r.id, minutes = 5)
        f.clock.set(date(2026, 3, 9, 7, 25, 3))
        assertEquals(1, f.engine.tick().size)
        assertEquals(2, f.presenter.presented.size)
        assertEquals(date(2026, 3, 9, 7, 20), f.engine.reminders[0].lastFiredAt)
        assertEquals(
            date(2026, 3, 9, 8, 10), Scheduler.nextScheduleSlot(f.engine.reminders[0], UTC),
        )
    }

    @Test
    fun projectionFollowsTheGrid() {
        val r = reminder(customer, createdAt = date(2026, 3, 13, 12, 0))
        val fires = Scheduler.projectedFires(r, date(2026, 3, 13, 12, 0), 2, Settings(), UTC)
        assertEquals(
            listOf(date(2026, 3, 13, 12, 20), date(2026, 3, 16, 5, 40)),
            fires.map { it.fireDate },
        )
        assertEquals(fires.map { it.fireDate }, fires.map { it.stampDate })
    }

    // MARK: Editor helpers and persistence

    @Test
    fun silencedSlotCount() {
        val settings = Settings(
            quietHours = QuietHours(
                isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
            ),
        )
        val counts = Scheduler.timedIntervalSilencedSlots(customer, Priority.NORMAL, settings)
        assertEquals(2, counts.silenced) // 05:40, 06:30
        assertEquals(9, counts.total)
        assertEquals(
            "2 of the 9 daily times fall inside quiet hours (22:00–07:00) and will be skipped.",
            Scheduler.timedIntervalQuietHoursWarning(customer, Priority.NORMAL, settings),
        )
        assertNull(
            Scheduler.timedIntervalQuietHoursWarning(customer, Priority.NORMAL, Settings()),
        )
    }

    @Test
    fun summary() {
        assertEquals("Every 50 min, 05:40–13:00, Mon, Tue, Wed, Thu, Fri", customer.summary)
        val open = Schedule.TimedInterval(
            minutes = 90, startHour = 8, startMinute = 0,
            endHour = null, endMinute = null, weekdays = setOf(1, 7),
        )
        assertEquals("Every 1h 30m from 08:00, Sun, Sat", open.summary)
        assertTrue(customer.isWallClock)
    }

    /** From the Windows suite. */
    @Test
    fun structuralEqualityComparesWeekdayContents() {
        assertEquals(
            customer.copy(weekdays = linkedSetOf(2, 3)),
            customer.copy(weekdays = linkedSetOf(3, 2)),
        )
        assertNotEquals(customer, customer.copy(endHour = null, endMinute = null))
    }

    /**
     * The wire format the Mac and Windows read and write too; their suites
     * hold the same strings. The codec only speaks whole files here, so the
     * schedule is read back out of one, with the layout's whitespace removed.
     */
    @Test
    fun jsonShape() {
        fun encoded(schedule: Schedule): ByteArray = AppDataJson.encode(
            AppData(reminders = listOf(reminder(schedule, createdAt = date(2026, 3, 9)))),
        )
        fun decoded(file: ByteArray): Schedule = AppDataJson.decode(file).reminders[0].schedule
        fun scheduleJson(schedule: Schedule): String = encoded(schedule)
            .toString(Charsets.UTF_8)
            .filterNot { it.isWhitespace() }
            .substringAfter("\"schedule\":")
            .substringBefore(",\"symbolName\"")

        val monday = customer.copy(weekdays = setOf(2))
        assertEquals(
            """{"timedInterval":{"endHour":13,"endMinute":0,"minutes":50,""" +
                """"startHour":5,"startMinute":40,"weekdays":[2]}}""",
            scheduleJson(monday),
        )
        assertEquals(customer, decoded(encoded(customer)))

        val open = Schedule.TimedInterval(
            minutes = 30, startHour = 9, startMinute = 0,
            endHour = null, endMinute = null, weekdays = setOf(2),
        )
        assertEquals(
            """{"timedInterval":{"minutes":30,"startHour":9,"startMinute":0,"weekdays":[2]}}""",
            scheduleJson(open),
        )
        assertEquals(open, decoded(encoded(open)))
    }
}
