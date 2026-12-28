package com.pauselet.core

import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Tests for the awkward real-world situations a long-running background app
 * actually meets: the device sleeping, clocks going forward, months ending,
 * and reminders being edited while they are due.
 */
class EdgeCaseTests {
    /** A zone that observes daylight saving, for the DST cases. */
    private val sydney: ZoneId = ZoneId.of("Australia/Sydney")

    // MARK: Sleep and wake

    /**
     * No tick happens while the device is asleep. On wake, a reminder that
     * came due during the nap must fire once: not once per missed interval,
     * and not never.
     */
    @Test
    fun reminderDueDuringSleepFiresExactlyOnceOnWake() {
        val start = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Weight Shift", schedule = Schedule.Interval(20),
            createdAt = start, lastFiredAt = start,
        )
        val f = EngineFixture(listOf(reminder), now = start)

        // Asleep for three hours: nine intervals missed.
        f.clock.advance(hours(3))
        assertEquals(1, f.engine.tick().size, "One catch-up fire, not nine")

        // The next one is a full interval after the catch-up.
        f.clock.advance(minutes(19))
        assertTrue(f.engine.tick().isEmpty())
        f.clock.advance(minutes(2))
        assertEquals(1, f.engine.tick().size)
        assertEquals(2, f.presenter.presented.size)
    }

    /**
     * Several reminders all overdue after a long sleep should each fire once,
     * with the critical one presented last so it ends up in front.
     */
    @Test
    fun multipleOverdueRemindersEachFireOnceOrderedByPriority() {
        val start = date(2026, 3, 10, 9, 0)
        val reminders = listOf(
            "Water" to Priority.NORMAL, "Tilt" to Priority.CRITICAL, "Shift" to Priority.SUBTLE,
        ).map { (title, priority) ->
            Reminder(
                title = title, schedule = Schedule.Interval(30), priority = priority,
                createdAt = start, lastFiredAt = start,
            )
        }
        val f = EngineFixture(reminders, now = start)

        f.clock.advance(hours(5))
        assertEquals(3, f.engine.tick().size)
        assertEquals(
            listOf("Shift", "Water", "Tilt"), f.presenter.presented.map { it.title },
            "Presented lowest priority first, so critical ends up on top",
        )
    }

    // MARK: Daylight saving

    /**
     * When the clocks go forward, a daily reminder should still fire at its
     * wall-clock time rather than sliding by an hour.
     */
    @Test
    fun dailyReminderKeepsWallClockTimeAcrossDstStart() {
        // Sydney moves to daylight time on 4 October 2026: 02:00 -> 03:00.
        val beforeChange = date(2026, 10, 3, 12, 0, zone = sydney)
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 9, minute = 0, dayInterval = 1),
            createdAt = beforeChange,
            lastFiredAt = date(2026, 10, 3, 9, 0, zone = sydney),
        )

        val next = Scheduler.nextFireDate(reminder, beforeChange, sydney)!!.atZone(sydney)

        // Still 09:00 local on the following day, despite the day being 23h long.
        assertEquals(2026, next.year)
        assertEquals(10, next.monthValue)
        assertEquals(4, next.dayOfMonth)
        assertEquals(9, next.hour)
        assertEquals(0, next.minute)
    }

    /** The same when the clocks go back and the day is 25 hours long. */
    @Test
    fun dailyReminderKeepsWallClockTimeAcrossDstEnd() {
        // Sydney returns to standard time on 5 April 2026: 03:00 -> 02:00.
        val beforeChange = date(2026, 4, 4, 12, 0, zone = sydney)
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 9, minute = 0, dayInterval = 1),
            createdAt = beforeChange,
            lastFiredAt = date(2026, 4, 4, 9, 0, zone = sydney),
        )

        val next = Scheduler.nextFireDate(reminder, beforeChange, sydney)!!.atZone(sydney)
        assertEquals(5, next.dayOfMonth)
        assertEquals(9, next.hour)
        assertEquals(0, next.minute)
    }

    /**
     * An interval reminder is a pure duration, so an hour lost to DST simply
     * means the wall-clock time it lands on shifts. It must not skip or
     * double.
     */
    @Test
    fun intervalReminderIsUnaffectedByDstBoundary() {
        // 01:30 Sydney, half an hour before the clocks jump to 03:00.
        val start = date(2026, 10, 4, 1, 30, zone = sydney)
        val reminder = Reminder(
            title = "Shift", schedule = Schedule.Interval(60),
            createdAt = start, lastFiredAt = start,
        )

        val next = Scheduler.nextFireDate(reminder, start, sydney)
        assertEquals(
            start.plus(seconds(3600)), next,
            "An interval is a duration; it stays exactly one hour",
        )
    }

    // MARK: Month and year boundaries

    @Test
    fun everyTwoDaysCrossesMonthEndCorrectly() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 10, minute = 0, dayInterval = 2),
            createdAt = date(2026, 1, 1, 8, 0),
            lastFiredAt = date(2026, 1, 31, 10, 0),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 1, 31, 11, 0), UTC)
        assertEquals(date(2026, 2, 2, 10, 0), next)
    }

    @Test
    fun dailyReminderCrossesYearEnd() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 9, minute = 0, dayInterval = 1),
            createdAt = date(2026, 12, 30, 8, 0),
            lastFiredAt = date(2026, 12, 31, 9, 0),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 12, 31, 10, 0), UTC)
        assertEquals(date(2027, 1, 1, 9, 0), next)
    }

    @Test
    fun everyTwoDaysHandlesLeapDay() {
        // 2028 is a leap year, so the 29th exists.
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 10, minute = 0, dayInterval = 2),
            createdAt = date(2028, 2, 1, 8, 0),
            lastFiredAt = date(2028, 2, 27, 10, 0),
        )
        val next = Scheduler.nextFireDate(reminder, date(2028, 2, 27, 11, 0), UTC)
        assertEquals(date(2028, 2, 29, 10, 0), next)
    }

    @Test
    fun weeklyReminderWrapsAcrossYearEnd() {
        // 31 December 2026 is a Thursday; the next Monday is 4 January 2027.
        val reminder = Reminder(
            title = "Call Mum",
            schedule = Schedule.WeeklyAt(hour = 18, minute = 0, weekdays = setOf(2)),
            createdAt = date(2026, 12, 28, 8, 0),
            // Monday the 28th's slot already fired, so the next is across the year.
            lastFiredAt = date(2026, 12, 28, 18, 0),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 12, 31, 12, 0), UTC)
        assertEquals(date(2027, 1, 4, 18, 0), next)
    }

    // MARK: Editing a live reminder

    /**
     * Changing the schedule of a reminder that is currently overdue should
     * take effect immediately rather than firing on the old schedule once
     * more.
     */
    @Test
    fun editingScheduleWhileOverdueAppliesImmediately() {
        val start = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Shift", schedule = Schedule.Interval(20),
            createdAt = start, lastFiredAt = start,
        )
        val f = EngineFixture(listOf(reminder), now = start)

        // Overdue by 40 minutes, then the user stretches the interval to 2 hours.
        f.clock.advance(hours(1))
        f.engine.update(
            f.engine.reminders[0].copy(
                schedule = Schedule.Interval(120), lastFiredAt = f.clock.now(),
            ),
        )

        assertTrue(f.engine.tick().isEmpty(), "The new interval applies at once")
        f.clock.advance(hours(2))
        assertEquals(1, f.engine.tick().size)
    }

    /**
     * Deleting a reminder while it is on screen must not leave the engine
     * trying to act on it.
     */
    @Test
    fun completingADeletedReminderIsHarmless() {
        val start = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Gone", schedule = Schedule.Interval(10),
            createdAt = start, lastFiredAt = start,
        )
        val f = EngineFixture(listOf(reminder), now = start)

        f.clock.advance(minutes(10))
        f.engine.tick()
        f.engine.delete(reminder.id)

        // The takeover is still up and the user presses Done.
        f.engine.complete(reminder.id)
        f.engine.snooze(reminder.id)
        f.engine.dismiss(reminder.id)

        assertTrue(f.engine.reminders.isEmpty())
    }

    // MARK: Quiet hours boundaries

    /**
     * A reminder suppressed by quiet hours should fire once they end, rather
     * than being lost or firing repeatedly through the night.
     */
    @Test
    fun suppressedReminderFiresAfterQuietHoursEnd() {
        val night = date(2026, 3, 10, 23, 0)
        val settings = Settings(
            quietHours = QuietHours(
                isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
                allowsCritical = false,
            ),
        )
        val reminder = Reminder(
            title = "Water", schedule = Schedule.Interval(60), priority = Priority.NORMAL,
            createdAt = night, lastFiredAt = night,
        )
        val f = EngineFixture(listOf(reminder), settings, now = night)

        // Tick hourly from 23:00 through to 06:00. Every one of those is
        // inside the 22:00–07:00 window, so nothing may fire.
        for (hour in 1..7) {
            f.clock.advance(hours(1))
            assertTrue(f.engine.tick().isEmpty(), "Should stay silent at ${(23 + hour) % 24}:00")
        }

        // The next tick lands at 07:00, when the window has closed.
        f.clock.advance(hours(1))
        assertEquals(1, f.engine.tick().size, "Fires once quiet hours end")
        assertEquals(1, f.presenter.presented.size)
    }

    /**
     * Quiet hours that start and end at the same time are a no-op rather than
     * silencing the app for 24 hours a day.
     */
    @Test
    fun quietHoursWithIdenticalStartAndEndSuppressNothing() {
        val quiet = QuietHours(
            isEnabled = true, startHour = 9, startMinute = 0, endHour = 9, endMinute = 0,
        )
        assertFalse(quiet.contains(date(2026, 3, 10, 9, 0), UTC))
        assertFalse(quiet.contains(date(2026, 3, 10, 15, 0), UTC))
    }

    // MARK: Persistence round trip through the engine

    /**
     * The whole point of storing anything: what the user set up must come
     * back after a restart.
     */
    @Test
    fun engineStateSurvivesARestart() {
        val directory = Files.createTempDirectory("ReminderRestart").toFile()
        try {
            val file = File(directory, "data.json")
            val custom = Reminder(
                title = "Physiotherapy",
                message = "Full routine.",
                schedule = Schedule.WeeklyAt(hour = 16, minute = 30, weekdays = setOf(3, 5)),
                priority = Priority.IMPORTANT,
                symbolName = "figure.flexibility",
                activityDurationSeconds = 20 * 60,
            )

            // First run: add a reminder and change a setting.
            val engine = ReminderEngine(FileDataStore(file)) { UTC }
            engine.add(custom)
            engine.updateSettings(
                engine.settings.copy(
                    snoozeMinutes = 17,
                    quietHours = engine.settings.quietHours.copy(isEnabled = true),
                ),
            )

            // Second run: everything should be exactly as it was left.
            val reloaded = ReminderEngine(FileDataStore(file)) { UTC }
            val restored = assertNotNull(reloaded.reminder(custom.id))

            assertEquals("Physiotherapy", restored.title)
            assertEquals(Schedule.WeeklyAt(16, 30, setOf(3, 5)), restored.schedule)
            assertEquals(Priority.IMPORTANT, restored.priority)
            assertEquals(20 * 60, restored.activityDurationSeconds)
            assertEquals(17, reloaded.settings.snoozeMinutes)
            assertTrue(reloaded.settings.quietHours.isEnabled)
        } finally {
            directory.deleteRecursively()
        }
    }
}
