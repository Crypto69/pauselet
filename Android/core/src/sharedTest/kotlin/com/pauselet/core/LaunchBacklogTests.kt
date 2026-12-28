package com.pauselet.core

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * What happens when the app is opened after a spell of not running.
 *
 * These exist because of a real incident: the app was left closed for a day
 * and a half, and the moment it opened it delivered the whole backlog at once:
 * last night's wall-clock reminder, plus every interval reminder, one of them
 * a critical full-screen takeover that started playing music. Nothing here was
 * due; it was all owed to sessions that had already ended.
 */
class LaunchBacklogTests {
    /** The launch in the incident, and in most of the tests below. */
    private val launch = date(2026, 8, 14, 12, 37)

    /**
     * Launching after the app was closed for a day and a half: the reported
     * bug, with the reminders and times taken from the data file that produced
     * it. Nothing may reach the screen.
     */
    @Test
    fun openingAfterADayAwayPresentsNothing() {
        val leanBack = Reminder(
            title = "Lean Back", schedule = Schedule.Interval(60),
            priority = Priority.CRITICAL, music = MusicChoice.DefaultPlaylist,
            lastFiredAt = date(2026, 8, 12, 20, 57), createdAt = date(2026, 8, 11, 21, 47),
        )
        val weightShift = Reminder(
            title = "Weight Shift", schedule = Schedule.Interval(20), priority = Priority.SUBTLE,
            lastFiredAt = date(2026, 8, 12, 20, 41), createdAt = date(2026, 8, 11, 21, 47),
        )
        val windDown = Reminder(
            title = "Wind Down",
            schedule = Schedule.DailyAt(hour = 20, minute = 59, dayInterval = 1),
            priority = Priority.CRITICAL,
            lastFiredAt = date(2026, 8, 12, 20, 59), createdAt = date(2026, 8, 11, 22, 8),
        )
        val f = EngineFixture(listOf(leanBack, weightShift, windDown), now = launch)

        val absorbed = f.engine.absorbBacklogFromDowntime()
        assertEquals(3, absorbed.size)
        assertTrue(f.engine.tick().isEmpty(), "Launching must not replay the backlog")
        assertTrue(f.presenter.presented.isEmpty(), "No overlay, no notification, no music")

        // Each schedule picks up from the launch rather than from its arrears.
        f.clock.advance(minutes(19))
        assertTrue(f.engine.tick().isEmpty())
        f.clock.advance(minutes(2))
        assertEquals(
            listOf("Weight Shift"), f.engine.tick().map { it.title }, "20 min after launch",
        )
    }

    /**
     * Absorbing is not the same as firing: the reminders are consumed, not
     * delivered, and the history says so.
     */
    @Test
    fun absorbedBacklogIsRecordedAsMissedNotFired() {
        val reminder = Reminder(
            title = "Drink Water", schedule = Schedule.Interval(60),
            lastFiredAt = date(2026, 8, 12, 20, 1), createdAt = date(2026, 8, 11, 9, 0),
        )
        val f = EngineFixture(listOf(reminder), now = launch)

        f.engine.absorbBacklogFromDowntime()

        assertEquals(listOf(ReminderEvent.Outcome.MISSED), f.engine.events.map { it.outcome })
    }

    /**
     * Yesterday's daily slot is consumed rather than delivered, and the next
     * one lands at its usual time today.
     */
    @Test
    fun yesterdaysDailySlotIsConsumedAndTodaysStillFires() {
        val reminder = Reminder(
            title = "Wind Down",
            schedule = Schedule.DailyAt(hour = 20, minute = 59, dayInterval = 1),
            priority = Priority.CRITICAL,
            lastFiredAt = date(2026, 8, 12, 20, 59), createdAt = date(2026, 8, 11, 22, 8),
        )
        val f = EngineFixture(listOf(reminder), now = launch)

        f.engine.absorbBacklogFromDowntime()
        assertEquals(
            date(2026, 8, 13, 20, 59), f.engine.reminders[0].lastFiredAt,
            "The last elapsed slot is stamped, so the daily grid stays in phase",
        )

        f.clock.set(date(2026, 8, 14, 20, 59, 4))
        assertEquals(1, f.engine.tick().size, "Tonight's slot is unaffected")
        assertEquals(1, f.presenter.presented.size)
    }

    /**
     * An "every 2 days" grid keeps its phase across the absorbed gap rather
     * than re-basing itself on the launch.
     */
    @Test
    fun absorbingKeepsAnEveryTwoDaysGridInPhase() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 2),
            // Grid: Mar 4, 6, 8, 10. The app was closed for a week.
            lastFiredAt = date(2026, 3, 2, 17, 0), createdAt = date(2026, 3, 1, 8, 0),
        )
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 9, 12, 0))

        f.engine.absorbBacklogFromDowntime()
        assertTrue(f.engine.tick().isEmpty())

        f.clock.set(date(2026, 3, 10, 17, 0, 4))
        assertEquals(1, f.engine.tick().size, "Next fire is Mar 10, not Mar 11")
        assertEquals(1, f.presenter.presented.size)
    }

    /**
     * Quitting and relaunching, to install an update, must not swallow a
     * reminder that came due seconds ago.
     */
    @Test
    fun aReminderDueWithinTheGraceWindowStillFires() {
        val reminder = Reminder(
            title = "Weight Shift", schedule = Schedule.Interval(20),
            // Came due 30 seconds before the app was reopened.
            lastFiredAt = launch.minus(minutes(20)).minusSeconds(30),
            createdAt = date(2026, 8, 14, 9, 0),
        )
        val f = EngineFixture(listOf(reminder), now = launch)

        assertTrue(f.engine.absorbBacklogFromDowntime().isEmpty())
        assertEquals(1, f.engine.tick().size)
        assertEquals(listOf("Weight Shift"), f.presenter.presented.map { it.title })
    }

    /**
     * A daily slot that passed moments before launch is delivered even when
     * older slots from the downtime are being absorbed alongside it.
     */
    @Test
    fun dailySlotThatJustPassedIsStillDeliveredAfterALongGap() {
        val reminder = Reminder(
            title = "Midday Check",
            schedule = Schedule.DailyAt(hour = 12, minute = 37, dayInterval = 1),
            lastFiredAt = date(2026, 8, 11, 12, 37), createdAt = date(2026, 8, 10, 8, 0),
        )
        val f = EngineFixture(listOf(reminder), now = date(2026, 8, 14, 12, 37, 30))

        assertTrue(f.engine.absorbBacklogFromDowntime().isEmpty())
        assertEquals(1, f.engine.tick().size)
        assertEquals(1, f.presenter.presented.size)
    }

    /**
     * A snooze is a promise made by a session that has since ended. Reopening
     * the app a day later must not honour it.
     */
    @Test
    fun staleSnoozeIsDroppedRatherThanFiredOnLaunch() {
        val reminder = Reminder(
            title = "Lean Back", schedule = Schedule.Interval(60), priority = Priority.CRITICAL,
            lastFiredAt = date(2026, 8, 12, 20, 57), snoozedUntil = date(2026, 8, 12, 21, 2),
            createdAt = date(2026, 8, 12, 9, 0),
        )
        val f = EngineFixture(listOf(reminder), now = launch)

        f.engine.absorbBacklogFromDowntime()
        assertNull(f.engine.reminders[0].snoozedUntil)
        assertTrue(f.engine.tick().isEmpty())
        assertTrue(f.presenter.presented.isEmpty())

        // And the interval restarts from the launch.
        f.clock.advance(minutes(60).plusSeconds(5))
        assertEquals(1, f.engine.tick().size)
    }

    /** A snooze set a moment before the app was restarted is still owed. */
    @Test
    fun freshSnoozeSurvivesARestart() {
        val reminder = Reminder(
            title = "Lean Back", schedule = Schedule.Interval(60),
            lastFiredAt = date(2026, 8, 14, 12, 30), snoozedUntil = launch.plusSeconds(60),
            createdAt = date(2026, 8, 14, 9, 0),
        )
        val f = EngineFixture(listOf(reminder), now = launch)

        assertTrue(f.engine.absorbBacklogFromDowntime().isEmpty())
        assertEquals(launch.plusSeconds(60), f.engine.reminders[0].snoozedUntil)

        f.clock.advance(seconds(65))
        assertEquals(1, f.engine.tick().size)
        assertEquals(listOf("Lean Back"), f.presenter.presented.map { it.title })
    }

    /**
     * A disabled reminder has nothing to absorb, and absorbing must not
     * quietly re-anchor it: enabling it later still starts a fresh interval.
     */
    @Test
    fun disabledReminderIsUntouched() {
        val reminder = Reminder(
            title = "Physio",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 2),
            isEnabled = false,
            lastFiredAt = date(2026, 3, 2, 17, 0), createdAt = date(2026, 3, 1, 8, 0),
        )
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 9, 12, 0))

        assertTrue(f.engine.absorbBacklogFromDowntime().isEmpty())
        assertEquals(date(2026, 3, 2, 17, 0), f.engine.reminders[0].lastFiredAt)
        assertTrue(f.engine.events.isEmpty())
    }

    /**
     * A brand new install has no backlog to absorb, so its starter reminders
     * keep their anchors and simply run from the first launch.
     */
    @Test
    fun firstLaunchOfAFreshInstallAbsorbsNothing() {
        val start = date(2026, 8, 14, 9, 0)
        val f = EngineFixture(DefaultReminders.starterSet(start), now = start)

        assertTrue(f.engine.absorbBacklogFromDowntime().isEmpty())
        assertTrue(f.engine.tick().isEmpty())
        assertTrue(f.presenter.presented.isEmpty())
    }

    /**
     * The absorbed state is written out, so a crash straight after launch
     * cannot resurrect the backlog on the next open.
     */
    @Test
    fun absorbedStateIsPersisted() {
        val reminder = Reminder(
            title = "Drink Water", schedule = Schedule.Interval(60),
            lastFiredAt = date(2026, 8, 12, 20, 1), createdAt = date(2026, 8, 11, 9, 0),
        )
        val f = EngineFixture(listOf(reminder), now = launch)

        f.engine.absorbBacklogFromDowntime()

        assertEquals(launch, f.store.data.reminders[0].lastFiredAt)
    }

    /**
     * Sleep is a separate case: the app is running and the user may be sitting
     * right there, so a nap keeps its single catch-up fire.
     */
    @Test
    fun sleepCatchUpIsUnaffected() {
        val start = date(2026, 8, 14, 9, 0)
        val reminder = Reminder(
            title = "Weight Shift", schedule = Schedule.Interval(20),
            lastFiredAt = start, createdAt = start,
        )
        val f = EngineFixture(listOf(reminder), now = start)

        assertTrue(f.engine.absorbBacklogFromDowntime().isEmpty())
        f.clock.advance(hours(3))
        assertEquals(1, f.engine.tick().size, "One catch-up fire on wake")
    }
}
