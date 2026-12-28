package com.pauselet.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class ReminderEngineTests {
    private val start = date(2026, 3, 10, 9, 0)

    private fun interval(
        title: String, minutes: Int, lastFiredAt: Instant? = start,
        priority: Priority = Priority.NORMAL, isEnabled: Boolean = true,
    ) = Reminder(
        title = title, schedule = Schedule.Interval(minutes), priority = priority,
        isEnabled = isEnabled, lastFiredAt = lastFiredAt, createdAt = start,
    )

    // MARK: Firing

    @Test
    fun tickFiresDueReminderAndPresentsIt() {
        val f = EngineFixture(
            listOf(interval("Weight Shift", 20, priority = Priority.SUBTLE)), now = start,
        )

        assertTrue(f.engine.tick().isEmpty(), "Nothing is due yet")
        assertTrue(f.presenter.presented.isEmpty())

        f.clock.advance(minutes(20))
        val fired = f.engine.tick()
        assertEquals(1, fired.size)
        assertEquals(listOf("Weight Shift"), f.presenter.presented.map { it.title })
    }

    /**
     * The critical bug this guards: repeated ticks in the same due window
     * must not re-fire and spam the user.
     */
    @Test
    fun repeatedTicksDoNotRefireSameWindow() {
        val f = EngineFixture(listOf(interval("Tilt Back", 60)), now = start)

        f.clock.advance(minutes(60))
        assertEquals(1, f.engine.tick().size)
        // Several more ticks a few seconds apart.
        repeat(5) {
            f.clock.advance(seconds(5))
            assertTrue(f.engine.tick().isEmpty())
        }
        assertEquals(1, f.presenter.presented.size)
    }

    @Test
    fun higherPriorityPresentedLastSoItSitsInFront() {
        val subtle = interval("Shift", 20, priority = Priority.SUBTLE)
        val critical = interval("Tilt", 20, priority = Priority.CRITICAL)
        val f = EngineFixture(listOf(subtle, critical), now = start)

        f.clock.advance(minutes(20))
        f.engine.tick()

        assertEquals(listOf("Shift", "Tilt"), f.presenter.presented.map { it.title })
    }

    @Test
    fun disabledReminderDoesNotFire() {
        val f = EngineFixture(listOf(interval("Off", 10, isEnabled = false)), now = start)

        f.clock.advance(minutes(60))
        assertTrue(f.engine.tick().isEmpty())
        assertTrue(f.presenter.presented.isEmpty())
    }

    // MARK: Pause

    @Test
    fun pausedEngineFiresNothing() {
        val f = EngineFixture(listOf(interval("Tilt", 20)), now = start)

        f.engine.setPaused(true)
        f.clock.advance(minutes(60))
        assertTrue(f.engine.tick().isEmpty())
        assertTrue(f.presenter.presented.isEmpty())
        assertEquals(1, f.presenter.dismissAllCount, "Pausing clears anything on screen")
    }

    @Test
    fun timedPauseExpiresAndResumesFiring() {
        val f = EngineFixture(listOf(interval("Tilt", 20)), now = start)

        f.engine.pause(minutes = 30)
        f.clock.advance(minutes(20))
        assertTrue(f.engine.tick().isEmpty(), "Still paused")

        f.clock.advance(minutes(15)) // 35 min total, pause has expired
        assertTrue(
            f.engine.tick().isEmpty(),
            "The overdue fire is absorbed by the pause, as a manual resume would",
        )
        assertFalse(f.engine.settings.isPaused, "Pause auto-clears on expiry")
        assertNull(f.engine.settings.pausedUntil)
        assertEquals(
            start.plus(minutes(30)), f.engine.reminders[0].lastFiredAt,
            "Intervals restart from the pause's end, matching resume() and the projection",
        )

        f.clock.set(start.plus(minutes(50)).plusSeconds(5)) // one interval after the pause
        assertEquals(1, f.engine.tick().size)
        assertEquals(1, f.presenter.presented.size)
    }

    /** Coming back from a long pause should not dump a backlog on the user. */
    @Test
    fun resumeReanchorsIntervalRemindersSoNoBacklogFires() {
        val f = EngineFixture(listOf(interval("Shift", 20)), now = start)

        f.engine.setPaused(true)
        f.clock.advance(hours(4)) // paused for 4 hours
        f.engine.resume()

        assertTrue(f.engine.tick().isEmpty(), "Nothing should fire the instant we resume")
        f.clock.advance(minutes(20))
        assertEquals(1, f.engine.tick().size, "Next fire is a full interval after resume")
        assertEquals(1, f.presenter.presented.size)
    }

    // MARK: Quiet hours

    @Test
    fun quietHoursSuppressNonCriticalButAllowCritical() {
        val night = date(2026, 3, 10, 23, 0)
        val settings = Settings(
            quietHours = QuietHours(
                isEnabled = true, startHour = 22, startMinute = 0,
                endHour = 7, endMinute = 0, allowsCritical = true,
            ),
        )
        val normal = Reminder(
            title = "Water", schedule = Schedule.Interval(20), priority = Priority.NORMAL,
            lastFiredAt = night, createdAt = night,
        )
        val critical = Reminder(
            title = "Tilt", schedule = Schedule.Interval(20), priority = Priority.CRITICAL,
            lastFiredAt = night, createdAt = night,
        )
        val f = EngineFixture(listOf(normal, critical), settings, night)

        f.clock.advance(minutes(20))
        val fired = f.engine.tick()

        assertEquals(listOf("Tilt"), fired.map { it.title })
        assertEquals(listOf("Tilt"), f.presenter.presented.map { it.title })
    }

    // MARK: User responses

    @Test
    fun completeResetsTheIntervalAndRecordsHistory() {
        val reminder = interval("Tilt", 60)
        val f = EngineFixture(listOf(reminder), now = start)

        f.clock.advance(minutes(60))
        f.engine.tick()
        f.clock.advance(minutes(5))
        f.engine.complete(reminder.id)

        val stored = f.engine.reminder(reminder.id)
        assertEquals(f.clock.now(), stored?.lastFiredAt)
        assertEquals(f.clock.now(), stored?.lastAcknowledgedAt)
        assertEquals(
            listOf(ReminderEvent.Outcome.FIRED, ReminderEvent.Outcome.COMPLETED),
            f.engine.events.map { it.outcome },
        )

        // The next fire is a full hour after completion, not after the
        // original fire.
        f.clock.advance(minutes(58))
        assertTrue(f.engine.tick().isEmpty())
        f.clock.advance(minutes(3))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun snoozeDelaysNextFireByConfiguredMinutes() {
        val reminder = interval("Tilt", 60)
        val f = EngineFixture(listOf(reminder), Settings(snoozeMinutes = 10), start)

        f.clock.advance(minutes(60))
        f.engine.tick()
        f.engine.snooze(reminder.id)

        f.clock.advance(minutes(9))
        assertTrue(f.engine.tick().isEmpty(), "Still snoozed")
        f.clock.advance(minutes(2))
        assertEquals(1, f.engine.tick().size, "Fires again after the snooze")
        assertEquals(2, f.presenter.presented.size)
    }

    @Test
    fun snoozeWithExplicitMinutesOverridesSetting() {
        val reminder = interval("Tilt", 60)
        val f = EngineFixture(listOf(reminder), now = start)

        f.clock.advance(minutes(60))
        f.engine.tick()
        f.engine.snooze(reminder.id, minutes = 2)

        f.clock.advance(seconds(60))
        assertTrue(f.engine.tick().isEmpty())
        f.clock.advance(seconds(90))
        assertEquals(1, f.engine.tick().size)
    }

    /**
     * A snooze that crosses midnight is still the slot's fire: the anchor
     * must stay on the slot's day or an "every 2 days" grid slips a day.
     */
    @Test
    fun snoozingAWallClockFireAcrossMidnightKeepsTheGridInPhase() {
        val slot = date(2026, 3, 10, 23, 50)
        val reminder = Reminder(
            title = "Night meds",
            schedule = Schedule.DailyAt(hour = 23, minute = 50, dayInterval = 2),
            lastFiredAt = slot, createdAt = date(2026, 3, 8, 12, 0),
        )
        val f = EngineFixture(listOf(reminder), now = slot)

        f.engine.snooze(reminder.id, minutes = 15)
        f.clock.advance(minutes(15))
        assertEquals(1, f.engine.tick().size, "The snooze delivers at 00:05")
        assertEquals(1, f.presenter.presented.size)

        assertEquals(slot, f.engine.reminders[0].lastFiredAt)
        assertEquals(
            date(2026, 3, 12, 23, 50),
            Scheduler.nextFireDate(f.engine.reminders[0], f.clock.now(), UTC),
            "Two days after the slot, not one day after the snooze",
        )
    }

    @Test
    fun dismissRecordsHistoryWithoutResettingSchedule() {
        val reminder = interval("Water", 60)
        val f = EngineFixture(listOf(reminder), now = start)

        f.clock.advance(minutes(60))
        f.engine.tick()
        val firedAt = f.engine.reminder(reminder.id)?.lastFiredAt
        f.clock.advance(seconds(60))
        f.engine.dismiss(reminder.id)

        assertEquals(firedAt, f.engine.reminder(reminder.id)?.lastFiredAt)
        assertEquals(
            listOf(ReminderEvent.Outcome.FIRED, ReminderEvent.Outcome.DISMISSED),
            f.engine.events.map { it.outcome },
        )
    }

    // MARK: CRUD

    @Test
    fun addedReminderDoesNotFireImmediately() {
        val f = EngineFixture(now = start)

        f.engine.add(
            Reminder(
                title = "New", schedule = Schedule.Interval(15),
                createdAt = date(2020, 1, 1), // deliberately stale
            ),
        )
        assertTrue(f.engine.tick().isEmpty(), "Add re-anchors creation to now")

        f.clock.advance(minutes(15))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun reenablingReminderReanchorsSoItDoesNotFireInstantly() {
        val reminder = interval(
            "Shift", 20, lastFiredAt = date(2020, 1, 1), isEnabled = false,
        )
        val f = EngineFixture(listOf(reminder), now = start)

        f.engine.setEnabled(true, reminder.id)
        assertTrue(f.engine.tick().isEmpty(), "Should not fire from a stale timestamp")

        f.clock.advance(minutes(20))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun deleteRemovesReminder() {
        val reminder = interval("Gone", 10, lastFiredAt = null)
        val f = EngineFixture(listOf(reminder), now = start)

        f.engine.delete(reminder.id)
        assertTrue(f.engine.reminders.isEmpty())
        f.clock.advance(minutes(60))
        assertTrue(f.engine.tick().isEmpty())
    }

    @Test
    fun updateChangesScheduleInPlace() {
        val reminder = interval("Shift", 60)
        val f = EngineFixture(listOf(reminder), now = start)

        f.engine.update(reminder.copy(schedule = Schedule.Interval(10)))

        f.clock.advance(minutes(10))
        assertEquals(1, f.engine.tick().size)
    }

    /**
     * The editor composes its result from the copy it opened with. If the
     * reminder fired while the editor was open, Save must not rewind that
     * stamp, or the reminder fires again on the next tick.
     */
    @Test
    fun applyEditsKeepsStampsSetWhileTheEditorWasOpen() {
        val reminder = interval("Water", 60)
        val f = EngineFixture(listOf(reminder), now = start)

        val opened = f.engine.reminders[0] // The editor opens.
        f.clock.advance(minutes(60))
        assertEquals(1, f.engine.tick().size, "Fires while the editor is open")
        f.engine.snooze(reminder.id, minutes = 5)

        f.engine.applyEdits(opened.copy(title = "Drink water", priority = Priority.IMPORTANT))

        val saved = f.engine.reminders[0]
        assertEquals("Drink water", saved.title)
        assertEquals(Priority.IMPORTANT, saved.priority)
        assertEquals(f.clock.now(), saved.lastFiredAt, "The fire stamp survives")
        assertNotNull(saved.snoozedUntil, "The snooze survives")
        assertTrue(f.engine.tick().isEmpty(), "Not fired again")
        assertEquals(1, f.presenter.presented.size)
    }

    // MARK: Persistence

    @Test
    fun changesArePersistedToStore() {
        val f = EngineFixture(now = start)

        f.engine.add(Reminder(title = "Persisted", schedule = Schedule.Interval(30)))

        assertEquals(listOf("Persisted"), f.store.data.reminders.map { it.title })
        assertTrue(f.store.saveCount > 0)
    }

    @Test
    fun engineLoadsExistingDataFromStore() {
        val existing = Reminder(title = "Loaded", schedule = Schedule.Interval(45))
        val f = EngineFixture(listOf(existing), now = start)
        assertEquals(listOf("Loaded"), f.engine.reminders.map { it.title })
    }

    // MARK: History and stats

    @Test
    fun historyIsCappedToAvoidUnboundedGrowth() {
        val f = EngineFixture(listOf(interval("Chatty", 1)), now = start)

        // Fire well past the cap.
        repeat(ReminderEngine.MAX_STORED_EVENTS + 50) {
            f.clock.advance(seconds(60))
            f.engine.tick()
        }
        assertTrue(f.engine.events.size <= ReminderEngine.MAX_STORED_EVENTS)
    }

    @Test
    fun adherenceReflectsCompletionRate() {
        val reminder = interval("Tilt", 60)
        val f = EngineFixture(listOf(reminder), now = start)

        // Fire four times, complete two of them.
        for (index in 0 until 4) {
            f.clock.advance(minutes(60))
            f.engine.tick()
            if (index % 2 == 0) f.engine.complete(reminder.id)
        }

        val adherence = f.engine.adherence(reminder.id, since = start)
        assertEquals(0.5, adherence ?: 0.0, 0.001)
    }

    @Test
    fun adherenceIsNullWhenNothingFired() {
        val reminder = Reminder(title = "Quiet", schedule = Schedule.Interval(60))
        val f = EngineFixture(listOf(reminder), now = start)
        assertNull(f.engine.adherence(reminder.id, since = start))
    }

    @Test
    fun clearHistoryEmptiesEvents() {
        val f = EngineFixture(listOf(interval("Tilt", 10)), now = start)

        f.clock.advance(minutes(10))
        f.engine.tick()
        assertFalse(f.engine.events.isEmpty())

        f.engine.clearHistory()
        assertTrue(f.engine.events.isEmpty())
    }

    // MARK: Next up

    @Test
    fun nextUpTracksSoonestEnabledReminder() {
        val hourly = interval("Tilt", 60)
        val frequent = interval("Shift", 20)
        val f = EngineFixture(listOf(hourly, frequent), now = start)

        assertEquals("Shift", f.engine.nextUp?.reminder?.title)

        f.engine.setEnabled(false, frequent.id)
        assertEquals("Tilt", f.engine.nextUp?.reminder?.title)
    }
}
