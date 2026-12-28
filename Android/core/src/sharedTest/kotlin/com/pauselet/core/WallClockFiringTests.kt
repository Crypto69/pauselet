package com.pauselet.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Regression tests for wall-clock (daily/weekly) schedules firing through the
 * engine's tick loop.
 *
 * These exist because the original due-check compared "the next *future*
 * slot" against now, a comparison that can never be true, so daily and weekly
 * reminders never fired at all, and no test noticed: every engine test used
 * intervals, and every daily/weekly test only asserted display dates.
 */
class WallClockFiringTests {
    private val quietSettings = Settings(
        quietHours = QuietHours(
            isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
            allowsCritical = true,
        ),
    )

    private fun physio(createdAt: Instant, lastFiredAt: Instant, dayInterval: Int = 1) = Reminder(
        title = "Physio",
        schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = dayInterval),
        createdAt = createdAt,
        lastFiredAt = lastFiredAt,
    )

    // MARK: The headline regression

    /**
     * A daily reminder must actually fire when a tick lands just after its
     * slot. This is the core promise of the schedule kind.
     */
    @Test
    fun dailyReminderFiresWhenATickCrossesItsSlot() {
        val reminder = physio(date(2026, 3, 9, 8, 0), lastFiredAt = date(2026, 3, 9, 17, 0))
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 16, 59, 55))

        assertTrue(f.engine.tick().isEmpty(), "Not due a few seconds early")

        // The tick lands a few seconds past the slot, as it does live.
        f.clock.set(date(2026, 3, 10, 17, 0, 4))
        assertEquals(1, f.engine.tick().size, "Fires at its slot")
        assertEquals(listOf("Physio"), f.presenter.presented.map { it.title })

        // Repeated ticks in the same window must not re-fire.
        repeat(5) {
            f.clock.advance(seconds(5))
            assertTrue(f.engine.tick().isEmpty())
        }

        // And the next day it fires again.
        f.clock.set(date(2026, 3, 11, 17, 0, 3))
        assertEquals(1, f.engine.tick().size)
        assertEquals(2, f.presenter.presented.size)
    }

    @Test
    fun weeklyReminderFiresOnItsSelectedWeekday() {
        // Weekday numbering: 1 = Sunday ... 7 = Saturday. 11 Mar 2026 is a Wed.
        val reminder = Reminder(
            title = "Call Mum",
            schedule = Schedule.WeeklyAt(hour = 10, minute = 30, weekdays = setOf(4)),
            createdAt = date(2026, 3, 2, 8, 0),
            lastFiredAt = date(2026, 3, 4, 10, 30),
        )
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 11, 10, 29))

        assertTrue(f.engine.tick().isEmpty())

        f.clock.set(date(2026, 3, 11, 10, 30, 5))
        assertEquals(1, f.engine.tick().size)
        assertEquals(listOf("Call Mum"), f.presenter.presented.map { it.title })

        // Fired, so the rest of the day stays quiet.
        f.clock.set(date(2026, 3, 11, 18, 0))
        assertTrue(f.engine.tick().isEmpty())

        // Next Wednesday it comes back.
        f.clock.set(date(2026, 3, 18, 10, 30, 2))
        assertEquals(1, f.engine.tick().size)
    }

    /** A brand-new daily reminder added in the morning fires the same day. */
    @Test
    fun newlyAddedDailyReminderFiresAtItsFirstSlot() {
        val f = EngineFixture(now = date(2026, 3, 10, 9, 0))

        f.engine.add(
            Reminder(
                title = "Physio",
                schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            ),
        )
        assertTrue(f.engine.tick().isEmpty(), "Not due before the slot")

        f.clock.set(date(2026, 3, 10, 17, 0, 4))
        assertEquals(1, f.engine.tick().size)
        assertEquals(listOf("Physio"), f.presenter.presented.map { it.title })
    }

    // MARK: Catch-up and grid phase

    /**
     * Slots missed while the device was off collapse to one catch-up fire,
     * and the "every 2 days" grid stays in phase afterwards.
     */
    @Test
    fun missedSlotsFireOnceAndKeepTheCycleGrid() {
        val reminder = physio(
            date(2026, 3, 1, 8, 0), lastFiredAt = date(2026, 3, 2, 17, 0), dayInterval = 2,
        )
        // Grid: Mar 4, 6, 8, 10... The device was off for a week.
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 9, 12, 0))

        assertEquals(1, f.engine.tick().size, "One catch-up fire, not three")
        assertEquals(1, f.presenter.presented.size)

        f.clock.advance(seconds(60))
        assertTrue(f.engine.tick().isEmpty(), "The catch-up consumed the backlog")

        // The next fire lands on the original grid: Mar 10, not Mar 11.
        f.clock.set(date(2026, 3, 10, 17, 0, 4))
        assertEquals(1, f.engine.tick().size)
    }

    // MARK: Quiet hours

    /**
     * A wall-clock slot that passes inside quiet hours is skipped and
     * recorded as missed: "daily at 23:00" must not arrive at 07:00.
     */
    @Test
    fun wallClockSlotInsideQuietHoursIsSkippedNotDeliveredLate() {
        val reminder = Reminder(
            title = "Evening Pills",
            schedule = Schedule.DailyAt(hour = 23, minute = 0, dayInterval = 1),
            priority = Priority.NORMAL,
            createdAt = date(2026, 3, 8, 8, 0),
            lastFiredAt = date(2026, 3, 9, 23, 0),
        )
        val f = EngineFixture(listOf(reminder), quietSettings, now = date(2026, 3, 10, 21, 0))

        // Through the night: suppressed, nothing fires.
        for (hour in listOf(23L, 24L, 26L, 30L)) { // 23:00, 00:00, 02:00, 06:00
            f.clock.set(date(2026, 3, 10, 21, 0).plus(hours(hour - 21)).plus(seconds(5)))
            assertTrue(f.engine.tick().isEmpty())
        }

        // Quiet hours end at 07:00: the slot is skipped, not delivered.
        f.clock.set(date(2026, 3, 11, 7, 0, 5))
        assertTrue(f.engine.tick().isEmpty(), "The 23:00 slot must not fire at 07:00")
        assertTrue(f.presenter.presented.isEmpty())
        assertEquals(
            listOf(ReminderEvent.Outcome.MISSED), f.engine.events.map { it.outcome },
            "The skipped slot is recorded so history shows what happened",
        )

        // And tonight's slot is the next one up.
        val next = Scheduler.nextFireDate(f.engine.reminders[0], f.clock.now(), UTC)
        assertEquals(date(2026, 3, 11, 23, 0), next)
    }

    /**
     * Critical reminders opt out of quiet-hours suppression, so their slots
     * fire on time even at night.
     */
    @Test
    fun criticalWallClockSlotPiercesQuietHours() {
        val reminder = Reminder(
            title = "Pressure Relief",
            schedule = Schedule.DailyAt(hour = 23, minute = 0, dayInterval = 1),
            priority = Priority.CRITICAL,
            createdAt = date(2026, 3, 8, 8, 0),
            lastFiredAt = date(2026, 3, 9, 23, 0),
        )
        val f = EngineFixture(listOf(reminder), quietSettings, now = date(2026, 3, 10, 22, 30))

        f.clock.set(date(2026, 3, 10, 23, 0, 5))
        assertEquals(1, f.engine.tick().size, "Critical fires despite quiet hours")
        assertEquals(listOf("Pressure Relief"), f.presenter.presented.map { it.title })
    }

    // MARK: Enable / complete interactions

    /**
     * Toggling a daily reminder off and back on in the morning must not skip
     * that day's slot.
     */
    @Test
    fun reenablingDailyBeforeItsSlotStillFiresThatDay() {
        val reminder = physio(
            date(2026, 3, 1, 8, 0), lastFiredAt = date(2026, 3, 5, 17, 0), // stale
        ).copy(isEnabled = false)
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 10, 0))

        f.engine.setEnabled(true, reminder.id)
        assertTrue(f.engine.tick().isEmpty(), "Must not fire instantly from stale state")

        f.clock.set(date(2026, 3, 10, 17, 0, 4))
        assertEquals(1, f.engine.tick().size, "Today's slot still fires")
        assertEquals(1, f.presenter.presented.size)
    }

    /**
     * Completing a daily reminder ahead of its slot ("I already did it")
     * consumes that slot rather than firing it a few hours later.
     */
    @Test
    fun earlyCompleteConsumesTheUpcomingSlot() {
        val reminder = physio(date(2026, 3, 8, 8, 0), lastFiredAt = date(2026, 3, 9, 17, 0))
            .copy(lastAcknowledgedAt = date(2026, 3, 9, 17, 2))
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 10, 0))

        f.engine.complete(reminder.id)

        f.clock.set(date(2026, 3, 10, 17, 0, 5))
        assertTrue(f.engine.tick().isEmpty(), "The completed slot must not fire")
        assertTrue(f.presenter.presented.isEmpty())

        // Tomorrow is unaffected.
        f.clock.set(date(2026, 3, 11, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
    }

    /** Acknowledging a fire that just happened must not eat the next slot. */
    @Test
    fun acknowledgingAFireDoesNotConsumeTheNextSlot() {
        val reminder = physio(date(2026, 3, 8, 8, 0), lastFiredAt = date(2026, 3, 9, 17, 0))
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 16, 59))

        f.clock.set(date(2026, 3, 10, 17, 0, 4))
        assertEquals(1, f.engine.tick().size)

        // The user presses Done on the takeover a couple of minutes later.
        f.clock.advance(seconds(120))
        f.engine.complete(reminder.id)

        f.clock.set(date(2026, 3, 11, 17, 0, 4))
        assertEquals(1, f.engine.tick().size, "Tomorrow's slot still fires")
    }

    /**
     * Snoozing a fired daily reminder brings it back at the snooze time, and
     * the schedule then resumes normally.
     */
    @Test
    fun snoozedDailyReminderComesBackAndResumesSchedule() {
        val reminder = physio(date(2026, 3, 8, 8, 0), lastFiredAt = date(2026, 3, 9, 17, 0))
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 16, 59))

        f.clock.set(date(2026, 3, 10, 17, 0, 4))
        assertEquals(1, f.engine.tick().size)
        f.engine.snooze(reminder.id, minutes = 10)

        f.clock.advance(minutes(9))
        assertTrue(f.engine.tick().isEmpty(), "Still snoozed")

        f.clock.advance(minutes(2))
        assertEquals(1, f.engine.tick().size, "Comes back after the snooze")
        assertEquals(2, f.presenter.presented.size)

        // The snooze fire does not disturb tomorrow's slot.
        f.clock.set(date(2026, 3, 11, 17, 0, 4))
        assertEquals(1, f.engine.tick().size)
    }

    // MARK: Next-up countdown around quiet hours

    /**
     * During quiet hours the countdown shows the reminder's real next audible
     * fire rather than hiding it or counting to a suppressed slot.
     */
    @Test
    fun nextUpDuringQuietHoursShowsTheAudibleFire() {
        val water = Reminder(
            title = "Water",
            schedule = Schedule.Interval(60),
            priority = Priority.NORMAL,
            createdAt = date(2026, 3, 10, 22, 30),
            lastFiredAt = date(2026, 3, 10, 22, 30),
        )
        val f = EngineFixture(listOf(water), quietSettings, now = date(2026, 3, 10, 22, 30))

        // The hourly fire falls due at 23:30, inside the window, so the real
        // next fire is 07:00 when the window ends.
        f.clock.set(date(2026, 3, 10, 23, 0))
        f.engine.tick()
        assertEquals("Water", f.engine.nextUp?.reminder?.title)
        assertEquals(date(2026, 3, 11, 7, 0), f.engine.nextUp?.date)
    }
}
