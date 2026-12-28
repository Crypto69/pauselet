package com.pauselet.core

import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Tests for the fire-date projection that pre-scheduled delivery (the alarms)
 * is built on. The projection must agree with what the live engine would have
 * done tick by tick (snooze first, quiet hours resolved at fire time, pause
 * re-anchoring), because nothing corrects a wrong alarm while the app is
 * asleep.
 *
 * The Swift file's `NotificationBudgetTests` have no counterpart: they cover
 * the sharing out of iOS's 64 pending notifications, which Android lacks.
 */
class ProjectionTests {
    private fun project(
        reminder: Reminder, now: Instant, limit: Int,
        settings: Settings = Settings(), zone: ZoneId = UTC,
    ): List<ProjectedFire> = Scheduler.projectedFires(reminder, now, limit, settings, zone)

    // MARK: Interval schedules

    @Test
    fun intervalProjectsSuccessiveFires() {
        val created = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Water", schedule = Schedule.Interval(60), createdAt = created,
        )
        val fires = project(reminder, created, 3)
        assertEquals(
            listOf(
                date(2026, 3, 10, 10, 0), date(2026, 3, 10, 11, 0), date(2026, 3, 10, 12, 0),
            ),
            fires.map { it.fireDate },
        )
        // Interval fires stamp their delivery time.
        assertEquals(fires.map { it.fireDate }, fires.map { it.stampDate })
    }

    @Test
    fun overdueIntervalProjectsNowFirstThenReanchors() {
        val reminder = Reminder(
            title = "Water",
            schedule = Schedule.Interval(20),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 0),
        )
        val now = date(2026, 3, 10, 15, 0)
        val fires = project(reminder, now, 2)
        assertEquals(listOf(now, date(2026, 3, 10, 15, 20)), fires.map { it.fireDate })
    }

    @Test
    fun snoozeWinsFirstThenScheduleResumes() {
        val reminder = Reminder(
            title = "Tilt",
            schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 30),
            snoozedUntil = date(2026, 3, 10, 9, 40),
        )
        val fires = project(reminder, date(2026, 3, 10, 9, 35), 2)
        // The snooze fires once, and the interval restarts from its delivery.
        assertEquals(
            listOf(date(2026, 3, 10, 9, 40), date(2026, 3, 10, 10, 40)),
            fires.map { it.fireDate },
        )
    }

    @Test
    fun disabledReminderProjectsNothing() {
        val reminder = Reminder(
            title = "Off",
            schedule = Schedule.Interval(5),
            isEnabled = false,
            createdAt = date(2026, 3, 10, 9, 0),
        )
        assertTrue(project(reminder, date(2026, 3, 10, 12, 0), 5).isEmpty())
    }

    // MARK: Wall-clock schedules

    @Test
    fun dailyProjectsSuccessiveSlotsWithSlotStamps() {
        val created = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Stretch",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = created,
        )
        val fires = project(reminder, created, 3)
        assertEquals(
            listOf(
                date(2026, 3, 10, 17, 0), date(2026, 3, 11, 17, 0), date(2026, 3, 12, 17, 0),
            ),
            fires.map { it.fireDate },
        )
        assertEquals(fires.map { it.fireDate }, fires.map { it.stampDate })
    }

    @Test
    fun everyTwoDaysStaysOnItsGrid() {
        val created = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Stretch",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 2),
            createdAt = created,
        )
        val fires = project(reminder, created, 3)
        assertEquals(
            listOf(
                date(2026, 3, 10, 17, 0), date(2026, 3, 12, 17, 0), date(2026, 3, 14, 17, 0),
            ),
            fires.map { it.fireDate },
        )
    }

    @Test
    fun weeklyProjectsSelectedWeekdaysOnly() {
        // 2026-03-10 is a Tuesday.
        val created = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Call",
            schedule = Schedule.WeeklyAt(18, 30, weekdays = setOf(2, 6)), // Mon, Fri
            createdAt = created,
        )
        val fires = project(reminder, created, 3)
        assertEquals(
            listOf(
                date(2026, 3, 13, 18, 30), // Friday
                date(2026, 3, 16, 18, 30), // Monday
                date(2026, 3, 20, 18, 30), // Friday
            ),
            fires.map { it.fireDate },
        )
    }

    @Test
    fun weeklyWithNoWeekdaysProjectsNothing() {
        val reminder = Reminder(
            title = "Never",
            schedule = Schedule.WeeklyAt(9, 0, weekdays = emptySet()),
            createdAt = date(2026, 3, 10, 9, 0),
        )
        assertTrue(project(reminder, date(2026, 3, 10, 10, 0), 5).isEmpty())
    }

    @Test
    fun overdueDailySlotStampsTheSlotNotDeliveryTime() {
        val reminder = Reminder(
            title = "Stretch",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 10, 9, 0),
        )
        // The 17:00 slot elapsed unheard; projection from 18:00 delivers a
        // catch-up now, stamped with the slot it honours.
        val now = date(2026, 3, 10, 18, 0)
        val fires = project(reminder, now, 2)
        assertEquals(now, fires[0].fireDate)
        assertEquals(date(2026, 3, 10, 17, 0), fires[0].stampDate)
        assertEquals(date(2026, 3, 11, 17, 0), fires[1].fireDate)
    }

    // MARK: Quiet hours

    private fun quietSettings(allowsCritical: Boolean = true) = Settings(
        quietHours = QuietHours(
            isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
            allowsCritical = allowsCritical,
        ),
    )

    @Test
    fun intervalFireInsideQuietHoursWaitsForWindowEnd() {
        val created = date(2026, 3, 10, 21, 30)
        val reminder = Reminder(
            title = "Water", schedule = Schedule.Interval(60), createdAt = created,
        )
        val fires = project(reminder, created, 2, quietSettings())
        // 22:30 falls inside the window; it delivers at 07:00, and the next
        // interval runs from that delivery.
        assertEquals(
            listOf(date(2026, 3, 11, 7, 0), date(2026, 3, 11, 8, 0)),
            fires.map { it.fireDate },
        )
    }

    @Test
    fun wallClockSlotInsideQuietHoursIsSkippedNotDelayed() {
        val created = date(2026, 3, 10, 9, 0)
        val reminder = Reminder(
            title = "Late stretch",
            schedule = Schedule.DailyAt(hour = 23, minute = 0, dayInterval = 1),
            createdAt = created,
        )
        val fires = project(reminder, created, 3, quietSettings())
        // Every 23:00 slot lives inside the window, so nothing is ever
        // delivered, and the projection terminates rather than spinning.
        assertTrue(fires.isEmpty())
    }

    @Test
    fun criticalPiercesQuietHoursWhenAllowed() {
        val created = date(2026, 3, 10, 21, 30)
        val reminder = Reminder(
            title = "Pressure relief",
            schedule = Schedule.Interval(60),
            priority = Priority.CRITICAL,
            createdAt = created,
        )
        val fires = project(reminder, created, 1, quietSettings(allowsCritical = true))
        assertEquals(listOf(date(2026, 3, 10, 22, 30)), fires.map { it.fireDate })
    }

    @Test
    fun criticalRespectsQuietHoursWhenNotAllowed() {
        val created = date(2026, 3, 10, 21, 30)
        val reminder = Reminder(
            title = "Pressure relief",
            schedule = Schedule.Interval(60),
            priority = Priority.CRITICAL,
            createdAt = created,
        )
        val fires = project(reminder, created, 1, quietSettings(allowsCritical = false))
        assertEquals(listOf(date(2026, 3, 11, 7, 0)), fires.map { it.fireDate })
    }

    // MARK: Pause

    @Test
    fun indefinitePauseProjectsNothing() {
        val reminder = Reminder(
            title = "Water", schedule = Schedule.Interval(30), createdAt = date(2026, 3, 10, 9, 0),
        )
        val fires = project(reminder, date(2026, 3, 10, 10, 0), 5, Settings(isPaused = true))
        assertTrue(fires.isEmpty())
    }

    @Test
    fun timedPauseReanchorsIntervalsToItsEnd() {
        val settings = Settings(isPaused = true, pausedUntil = date(2026, 3, 10, 12, 0))
        val reminder = Reminder(
            title = "Water",
            schedule = Schedule.Interval(30),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 30),
        )
        val fires = project(reminder, date(2026, 3, 10, 10, 0), 2, settings)
        // Not 10:00 (the natural overdue fire): the pause absorbs it and the
        // interval restarts from the pause's end, exactly as resume() does.
        assertEquals(
            listOf(date(2026, 3, 10, 12, 30), date(2026, 3, 10, 13, 0)),
            fires.map { it.fireDate },
        )
    }

    @Test
    fun timedPauseDeliversElapsedWallClockSlotAtItsEnd() {
        val settings = Settings(isPaused = true, pausedUntil = date(2026, 3, 10, 18, 0))
        val reminder = Reminder(
            title = "Stretch",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 10, 9, 0),
        )
        val fires = project(reminder, date(2026, 3, 10, 16, 0), 2, settings)
        // The 17:00 slot elapses during the pause and surfaces once at 18:00,
        // stamped with the slot it honours.
        assertEquals(date(2026, 3, 10, 18, 0), fires[0].fireDate)
        assertEquals(date(2026, 3, 10, 17, 0), fires[0].stampDate)
        assertEquals(date(2026, 3, 11, 17, 0), fires[1].fireDate)
    }

    // MARK: DST

    @Test
    fun dailySlotStaysOnLocalTimeAcrossSpringForward() {
        val newYork = ZoneId.of("America/New_York")
        val created = date(2026, 3, 7, 9, zone = newYork)
        val reminder = Reminder(
            title = "Meds",
            schedule = Schedule.DailyAt(hour = 12, minute = 0, dayInterval = 1),
            createdAt = created,
        )
        // Spring forward is 2026-03-08 in New York.
        val fires = project(reminder, created, 3, zone = newYork)
        assertEquals(3, fires.size)
        fires.forEachIndexed { offset, fire ->
            val local = fire.fireDate.atZone(newYork)
            assertEquals(12, local.hour, "Slot must stay 12:00 local across DST")
            assertEquals(7 + offset, local.dayOfMonth)
        }
    }
}
