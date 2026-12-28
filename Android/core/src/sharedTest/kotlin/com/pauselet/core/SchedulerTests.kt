package com.pauselet.core

import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The editor's warning for a daily or weekly time that quiet hours would
 * swallow every day.
 */
class QuietHoursWarningTests {
    private val settings = Settings(
        quietHours = QuietHours(
            isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
            allowsCritical = true,
        ),
    )

    @Test
    fun aTimeInsideTheWindowIsSilencedForNonCriticalTiers() {
        assertTrue(Scheduler.wallClockTimeIsSilenced(6, 0, Priority.NORMAL, settings))
        assertTrue(
            Scheduler.wallClockTimeIsSilenced(23, 30, Priority.IMPORTANT, settings),
            "Wraps midnight",
        )
        assertFalse(
            Scheduler.wallClockTimeIsSilenced(7, 0, Priority.NORMAL, settings),
            "The window's end is outside",
        )
        assertFalse(Scheduler.wallClockTimeIsSilenced(12, 0, Priority.NORMAL, settings))
    }

    @Test
    fun criticalIsSilencedOnlyWhenQuietHoursDoNotAllowIt() {
        assertFalse(Scheduler.wallClockTimeIsSilenced(6, 0, Priority.CRITICAL, settings))
        val strict = settings.copy(quietHours = settings.quietHours.copy(allowsCritical = false))
        assertTrue(Scheduler.wallClockTimeIsSilenced(6, 0, Priority.CRITICAL, strict))
    }

    @Test
    fun disabledQuietHoursSilenceNothing() {
        assertFalse(Scheduler.wallClockTimeIsSilenced(6, 0, Priority.NORMAL, Settings()))
    }
}

/**
 * Tests for the pure scheduling logic. Every case pins "now" to a fixed date
 * so results are deterministic regardless of when the suite runs. A fixed UTC
 * zone keeps wall-clock assertions stable on any machine.
 */
class SchedulerTests {

    // MARK: Interval schedules

    @Test
    fun intervalFirstFireIsOneIntervalAfterCreation() {
        val created = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Weight Shift", schedule = Schedule.Interval(20), createdAt = created,
        )
        val next = Scheduler.nextFireDate(reminder, created, UTC)
        assertEquals(date(2026, 3, 10, 9, 20), next)
    }

    @Test
    fun intervalFiresFromLastFiredNotCreation() {
        val reminder = Reminder(
            title = "Tilt Back",
            schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 11, 30),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 3, 10, 11, 45), UTC)
        assertEquals(date(2026, 3, 10, 12, 30), next)
    }

    /**
     * If the device slept for hours we want a single catch-up fire, not a
     * burst of every interval that elapsed while it was away.
     */
    @Test
    fun overdueIntervalCollapsesToNowRatherThanReplaying() {
        val reminder = Reminder(
            title = "Weight Shift",
            schedule = Schedule.Interval(20),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 0),
        )
        val now = date(2026, 3, 10, 15, 0) // 6 hours later = 18 missed intervals
        val next = Scheduler.nextFireDate(reminder, now, UTC)
        assertEquals(now, next, "An overdue interval should fire once, immediately")
    }

    @Test
    fun disabledReminderNeverFires() {
        val reminder = Reminder(
            title = "Off",
            schedule = Schedule.Interval(5),
            isEnabled = false,
            createdAt = date(2026, 3, 10, 9, 0),
        )
        assertNull(Scheduler.nextFireDate(reminder, date(2026, 3, 10, 12, 0), UTC))
    }

    @Test
    fun zeroOrNegativeIntervalIsClampedToOneMinute() {
        val created = date(2026, 3, 10, 9, 0)
        for (badInterval in listOf(0, -5)) {
            val reminder = Reminder(
                title = "Bad", schedule = Schedule.Interval(badInterval), createdAt = created,
            )
            val next = Scheduler.nextFireDate(reminder, created, UTC)
            assertEquals(
                date(2026, 3, 10, 9, 1), next,
                "Interval $badInterval should clamp to 1 minute, not spin",
            )
        }
    }

    // MARK: Snooze

    @Test
    fun snoozePushesFireDateOut() {
        val created = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Tilt Back",
            schedule = Schedule.Interval(60),
            createdAt = created,
            lastFiredAt = created,
            snoozedUntil = date(2026, 3, 10, 10, 15),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 3, 10, 10, 5), UTC)
        assertEquals(date(2026, 3, 10, 10, 15), next)
    }

    /**
     * A snooze whose moment passed between two ticks must still fire, late,
     * rather than silently evaporating. The engine clears `snoozedUntil` as
     * soon as it honours it, so a stale snooze cannot fire twice.
     */
    @Test
    fun elapsedSnoozeStillFiresRatherThanBeingSkipped() {
        val reminder = Reminder(
            title = "Tilt Back",
            schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 10, 0),
            snoozedUntil = date(2026, 3, 10, 10, 2),
        )
        val now = date(2026, 3, 10, 10, 5) // tick landed 3 minutes late
        val next = Scheduler.nextFireDate(reminder, now, UTC)

        assertEquals(date(2026, 3, 10, 10, 2), next)
        assertTrue(
            Scheduler.isDue(reminder, now, Settings(), UTC),
            "An elapsed snooze should be due immediately",
        )
    }

    /**
     * Snoozing an already-overdue reminder must actually delay it. Without
     * this, the catch-up "fire now" path would override the snooze and the
     * reminder would reappear on the very next tick.
     */
    @Test
    fun snoozingAnOverdueReminderHonoursTheSnooze() {
        val reminder = Reminder(
            title = "Shift",
            schedule = Schedule.Interval(20),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 0), // long overdue
            snoozedUntil = date(2026, 3, 10, 10, 15),
        )
        val now = date(2026, 3, 10, 10, 5)

        assertEquals(date(2026, 3, 10, 10, 15), Scheduler.nextFireDate(reminder, now, UTC))
        assertFalse(Scheduler.isDue(reminder, now, Settings(), UTC))
    }

    // MARK: Daily / multi-day schedules

    @Test
    fun dailyFiresTodayWhenSlotStillAhead() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 10, 8, 0),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 3, 10, 9, 0), UTC)
        assertEquals(date(2026, 3, 10, 17, 0), next)
    }

    @Test
    fun dailyRollsToTomorrowOnceTodaysSlotHasFired() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 10, 8, 0),
            lastFiredAt = date(2026, 3, 10, 17, 0),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 3, 10, 18, 0), UTC)
        assertEquals(date(2026, 3, 11, 17, 0), next)
    }

    /**
     * A slot that passed without ever firing (the app was closed at 17:00) is
     * overdue, not skipped: it must be due immediately so it fires once, late.
     */
    @Test
    fun dailySlotThatPassedUnfiredIsDueImmediately() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 10, 8, 0),
        )
        val now = date(2026, 3, 10, 18, 0)
        assertEquals(
            now, Scheduler.nextFireDate(reminder, now, UTC),
            "An elapsed, unfired slot answers 'now', not tomorrow",
        )
        assertTrue(Scheduler.isDue(reminder, now, Settings(), UTC))
    }

    /**
     * "Every 2 days" must stay in phase with the last fire rather than
     * drifting or collapsing to daily.
     */
    @Test
    fun everyTwoDaysStaysInPhaseWithLastFire() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 2),
            createdAt = date(2026, 3, 1, 8, 0),
            lastFiredAt = date(2026, 3, 10, 17, 0),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 3, 10, 18, 0), UTC)
        assertEquals(date(2026, 3, 12, 17, 0), next, "Should skip the 11th")
    }

    /**
     * After missing several cycles the reminder is due once, immediately, and
     * the catch-up collapses to the *latest* missed slot so the next fire
     * still lands on the cycle grid.
     */
    @Test
    fun everyTwoDaysAfterLongGapCatchesUpOnceAndKeepsTheGrid() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 2),
            createdAt = date(2026, 3, 1, 8, 0),
            lastFiredAt = date(2026, 3, 2, 17, 0),
        )
        val now = date(2026, 3, 9, 12, 0)

        // Grid from Mar 2: 4, 6, 8, 10. Slots on the 4th, 6th and 8th were
        // missed, so the reminder is due right now.
        assertEquals(now, Scheduler.nextFireDate(reminder, now, UTC))

        // The engine stamps the latest elapsed slot when it fires the catch-up…
        val elapsed = Scheduler.latestElapsedSlot(reminder, now, UTC)
        assertEquals(date(2026, 3, 8, 17, 0), elapsed)

        // …which keeps the grid in phase: the next fire is Mar 10, not Mar 11.
        assertEquals(
            date(2026, 3, 10, 17, 0),
            Scheduler.nextFireDate(reminder.copy(lastFiredAt = elapsed), now, UTC),
        )
    }

    /**
     * A time the clocks skipped fires at the first instant after the gap, as
     * Apple's calendar has it, not shifted on by the gap's length. (From the
     * Windows suite: neither platform's date library does this by default.)
     */
    @Test
    fun aSlotInsideADstGapLandsAtTheGapsEndLikeTheMac() {
        val newYork = ZoneId.of("America/New_York")
        val created = date(2026, 3, 7, 12, 0, zone = newYork)
        val reminder = Reminder(
            title = "Night check",
            schedule = Schedule.DailyAt(hour = 2, minute = 30, dayInterval = 1),
            createdAt = created,
        )

        val next = Scheduler.nextFireDate(reminder, created, newYork)

        assertEquals(date(2026, 3, 8, 3, 0, zone = newYork), next)
        assertEquals(date(2026, 3, 8, 7, 0), next)
    }

    // MARK: Weekly schedules

    @Test
    fun weeklyPicksNextSelectedWeekday() {
        // Weekday numbering: 1 = Sunday ... 7 = Saturday. Wed = 4, Fri = 6.
        val reminder = Reminder(
            title = "Call Mum",
            schedule = Schedule.WeeklyAt(hour = 10, minute = 30, weekdays = setOf(4, 6)),
            createdAt = date(2026, 3, 9, 8, 0), // Monday
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 3, 9, 9, 0), UTC)
        assertEquals(date(2026, 3, 11, 10, 30), next, "Next Wednesday")
    }

    @Test
    fun weeklyWrapsToNextWeekOnceThisWeeksSlotHasFired() {
        // Monday 11:00, and the 10:30 slot already fired -> next Monday.
        val reminder = Reminder(
            title = "Call Mum",
            schedule = Schedule.WeeklyAt(hour = 10, minute = 30, weekdays = setOf(2)), // Monday
            createdAt = date(2026, 3, 9, 8, 0),
            lastFiredAt = date(2026, 3, 9, 10, 30),
        )
        val next = Scheduler.nextFireDate(reminder, date(2026, 3, 9, 11, 0), UTC)
        assertEquals(date(2026, 3, 16, 10, 30), next)
    }

    /** A weekly slot that passed without firing is due, not deferred a week. */
    @Test
    fun weeklySlotThatPassedUnfiredIsDueImmediately() {
        val reminder = Reminder(
            title = "Call Mum",
            schedule = Schedule.WeeklyAt(hour = 10, minute = 30, weekdays = setOf(2)),
            createdAt = date(2026, 3, 9, 8, 0),
        )
        val now = date(2026, 3, 9, 11, 0)
        assertEquals(now, Scheduler.nextFireDate(reminder, now, UTC))
        assertTrue(Scheduler.isDue(reminder, now, Settings(), UTC))
    }

    @Test
    fun weeklyWithNoWeekdaysNeverFires() {
        val reminder = Reminder(
            title = "Nothing",
            schedule = Schedule.WeeklyAt(hour = 10, minute = 0, weekdays = emptySet()),
            createdAt = date(2026, 3, 9, 8, 0),
        )
        assertNull(Scheduler.nextFireDate(reminder, date(2026, 3, 9, 9, 0), UTC))
    }

    // MARK: Quiet hours

    private fun night(allowsCritical: Boolean = true) = QuietHours(
        isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
        allowsCritical = allowsCritical,
    )

    @Test
    fun quietHoursWrappingMidnightContainsLateNightAndEarlyMorning() {
        val quiet = night()
        assertTrue(quiet.contains(date(2026, 3, 10, 23, 30), UTC))
        assertTrue(quiet.contains(date(2026, 3, 10, 2, 0), UTC))
        assertFalse(quiet.contains(date(2026, 3, 10, 12, 0), UTC))
        assertFalse(
            quiet.contains(date(2026, 3, 10, 7, 0), UTC), "End of the window is exclusive",
        )
        assertTrue(
            quiet.contains(date(2026, 3, 10, 22, 0), UTC), "Start of the window is inclusive",
        )
    }

    @Test
    fun quietHoursSameDayWindow() {
        val quiet = QuietHours(
            isEnabled = true, startHour = 13, startMinute = 0, endHour = 14, endMinute = 0,
        )
        assertTrue(quiet.contains(date(2026, 3, 10, 13, 30), UTC))
        assertFalse(quiet.contains(date(2026, 3, 10, 12, 59), UTC))
        assertFalse(quiet.contains(date(2026, 3, 10, 23, 0), UTC))
    }

    @Test
    fun disabledQuietHoursNeverContains() {
        val quiet = QuietHours(
            isEnabled = false, startHour = 0, startMinute = 0, endHour = 23, endMinute = 59,
        )
        assertFalse(quiet.contains(date(2026, 3, 10, 12, 0), UTC))
    }

    /**
     * Pressure-relief reminders are medically necessary, so critical is
     * allowed to pierce quiet hours when the user opts in.
     */
    @Test
    fun criticalPiercesQuietHoursWhenAllowed() {
        val settings = Settings(quietHours = night(allowsCritical = true))
        val now = date(2026, 3, 10, 23, 0)
        assertFalse(Scheduler.isSuppressedByQuietHours(Priority.CRITICAL, settings, now, UTC))
        assertTrue(Scheduler.isSuppressedByQuietHours(Priority.IMPORTANT, settings, now, UTC))
    }

    @Test
    fun criticalSuppressedWhenNotAllowed() {
        val settings = Settings(quietHours = night(allowsCritical = false))
        val now = date(2026, 3, 10, 23, 0)
        assertTrue(Scheduler.isSuppressedByQuietHours(Priority.CRITICAL, settings, now, UTC))
    }

    // MARK: Due / pause

    @Test
    fun isDueRespectsPause() {
        val reminder = Reminder(
            title = "Tilt",
            schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 0),
        )
        val now = date(2026, 3, 10, 11, 0)
        assertFalse(Scheduler.isDue(reminder, now, Settings(isPaused = true), UTC))
    }

    @Test
    fun timedPauseExpires() {
        val settings = Settings(isPaused = true, pausedUntil = date(2026, 3, 10, 10, 0))
        assertTrue(Scheduler.isPaused(settings, date(2026, 3, 10, 9, 59)))
        assertFalse(Scheduler.isPaused(settings, date(2026, 3, 10, 10, 1)))
    }

    // MARK: Next upcoming

    @Test
    fun nextUpcomingPicksSoonest() {
        val created = date(2026, 3, 10, 9, 0)
        val hourly = Reminder(
            title = "Tilt", schedule = Schedule.Interval(60),
            createdAt = created, lastFiredAt = created,
        )
        val frequent = Reminder(
            title = "Shift", schedule = Schedule.Interval(20),
            createdAt = created, lastFiredAt = created,
        )

        val result = Scheduler.nextUpcoming(
            listOf(hourly, frequent), date(2026, 3, 10, 9, 5), UTC,
        )
        assertEquals("Shift", result?.reminder?.title)
        assertEquals(date(2026, 3, 10, 9, 20), result?.date)
    }

    @Test
    fun nextUpcomingBreaksTiesByPriority() {
        val created = date(2026, 3, 10, 9, 0)
        val low = Reminder(
            title = "Low", schedule = Schedule.Interval(30), priority = Priority.SUBTLE,
            createdAt = created, lastFiredAt = created,
        )
        val high = Reminder(
            title = "High", schedule = Schedule.Interval(30), priority = Priority.CRITICAL,
            createdAt = created, lastFiredAt = created,
        )

        val result = Scheduler.nextUpcoming(listOf(low, high), date(2026, 3, 10, 9, 5), UTC)
        assertEquals("High", result?.reminder?.title)
    }

    @Test
    fun nextUpcomingWithNoCandidatesIsNull() {
        assertNull(Scheduler.nextUpcoming(emptyList(), Instant.now(), UTC))
    }

    // MARK: Countdown formatting

    @Test
    fun countdownText() {
        val now = date(2026, 3, 10, 9, 0)
        assertEquals("now", Scheduler.countdownText(now, now))
        assertEquals("now", Scheduler.countdownText(now, now.minus(seconds(60))))
        assertEquals("<1 min", Scheduler.countdownText(now, now.plus(seconds(30))))
        assertEquals("20 min", Scheduler.countdownText(now, now.plus(minutes(20))))
        assertEquals("1h", Scheduler.countdownText(now, now.plus(minutes(60))))
        assertEquals("2h 10m", Scheduler.countdownText(now, now.plus(minutes(130))))
    }

    // MARK: Priority ordering

    @Test
    fun priorityOrdering() {
        assertTrue(Priority.SUBTLE < Priority.NORMAL)
        assertTrue(Priority.NORMAL < Priority.IMPORTANT)
        assertTrue(Priority.IMPORTANT < Priority.CRITICAL)
        assertEquals(
            listOf(Priority.SUBTLE, Priority.NORMAL, Priority.IMPORTANT, Priority.CRITICAL),
            Priority.entries.sorted(),
        )
    }

    // MARK: Schedule summaries

    @Test
    fun scheduleSummaries() {
        assertEquals("Every 20 min", Schedule.Interval(20).summary)
        assertEquals("Every hour", Schedule.Interval(60).summary)
        assertEquals("Every 2 hours", Schedule.Interval(120).summary)
        assertEquals("Every 1h 30m", Schedule.Interval(90).summary)
        assertEquals("Daily at 17:00", Schedule.DailyAt(17, 0, 1).summary)
        assertEquals("Every 2 days at 09:05", Schedule.DailyAt(9, 5, 2).summary)
        assertEquals("Mon, Wed at 10:30", Schedule.WeeklyAt(10, 30, setOf(2, 4)).summary)
    }
}
