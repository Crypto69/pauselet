package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.ceil
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Tests for [Scheduler.nextStep], the one firing decision that `tick()`
 * applies once and the projection loops, and for the places that must agree
 * with it: the live engine, launch absorption, and the next-up countdown.
 *
 * The projection used to be a second hand-maintained copy of tick()'s policy,
 * and it drifted twice (quiet hours judged at delivery instead of at the
 * slot; a timed pause re-anchoring intervals on one path but not the other).
 * These tests pin the cases that drifted and, more importantly, run the two
 * side by side over days of simulated time.
 */
class AdvanceStepTests {
    private fun quietSettings(allowsCritical: Boolean = true) = Settings(
        quietHours = QuietHours(
            isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
            allowsCritical = allowsCritical,
        ),
    )

    // MARK: Quiet hours are judged at the slot, on both sides

    /**
     * A 17:00 slot that elapsed *outside* quiet hours while the app was
     * paused into the window is delivered when the window ends; the
     * projection used to consume it as a skip, so the user never got it.
     */
    @Test
    fun slotThatPassedOutsideQuietHoursIsDeliveredAfterTheWindow() {
        val settings = quietSettings().copy(
            isPaused = true, pausedUntil = date(2026, 3, 10, 23, 0),
        )
        val reminder = Reminder(
            title = "Stretch",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 9, 9, 0),
            lastFiredAt = date(2026, 3, 9, 17, 0),
        )

        val fires = Scheduler.projectedFires(
            reminder, date(2026, 3, 10, 16, 0), 2, settings, UTC,
        )
        assertEquals(date(2026, 3, 11, 7, 0), fires.getOrNull(0)?.fireDate)
        assertEquals(date(2026, 3, 10, 17, 0), fires.getOrNull(0)?.stampDate)
        assertEquals(date(2026, 3, 11, 17, 0), fires.getOrNull(1)?.fireDate)

        // And the live engine does the same.
        val f = EngineFixture(listOf(reminder), settings, now = date(2026, 3, 10, 16, 0))
        f.clock.set(date(2026, 3, 10, 23, 0, 5))
        assertTrue(f.engine.tick().isEmpty(), "Inside quiet hours")
        f.clock.set(date(2026, 3, 11, 7, 0, 5))
        assertEquals(1, f.engine.tick().size)
        assertEquals(listOf("Stretch"), f.presenter.presented.map { it.title })
        assertEquals(date(2026, 3, 10, 17, 0), f.engine.reminders[0].lastFiredAt)
    }

    /**
     * A 23:00 slot that passed *inside* quiet hours is skipped even when the
     * first chance to deliver it (a pause ending at 07:30) is outside the
     * window; the projection used to deliver it at 07:30.
     */
    @Test
    fun slotThatPassedInsideQuietHoursIsSkippedEvenWhenDeliveryWouldBeOutside() {
        val settings = quietSettings().copy(
            isPaused = true, pausedUntil = date(2026, 3, 11, 7, 30),
        )
        val reminder = Reminder(
            title = "Late pills",
            schedule = Schedule.DailyAt(hour = 23, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 9, 9, 0),
            lastFiredAt = date(2026, 3, 9, 23, 0),
        )

        val fires = Scheduler.projectedFires(
            reminder, date(2026, 3, 10, 21, 0), 1, settings, UTC,
        )
        assertTrue(fires.isEmpty(), "Every 23:00 slot is inside the window")

        val step = Scheduler.nextStep(reminder, date(2026, 3, 10, 21, 0), settings, UTC)
        assertEquals(Scheduler.FireStep.Outcome.SKIP, step?.outcome)
        assertEquals(date(2026, 3, 10, 23, 0), step?.stampDate)
        assertEquals(date(2026, 3, 11, 7, 30), step?.fireDate, "Noticed when the pause lifts")

        val f = EngineFixture(listOf(reminder), settings, now = date(2026, 3, 10, 21, 0))
        f.clock.set(date(2026, 3, 11, 7, 30, 5))
        assertTrue(f.engine.tick().isEmpty())
        assertTrue(f.presenter.presented.isEmpty())
        assertEquals(listOf(ReminderEvent.Outcome.MISSED), f.engine.events.map { it.outcome })
        assertEquals(date(2026, 3, 10, 23, 0), f.engine.reminders[0].lastFiredAt)
    }

    // MARK: Timed pause: one behaviour

    /**
     * The projection made while a timed pause runs must describe exactly what
     * the engine does once the pause expires on its own.
     */
    @Test
    fun projectionDuringTimedPauseMatchesEngineAfterExpiry() {
        val settings = Settings(isPaused = true, pausedUntil = date(2026, 3, 10, 12, 0))
        val reminder = Reminder(
            title = "Water",
            schedule = Schedule.Interval(30),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 30),
        )

        val projected = Scheduler.projectedFires(
            reminder, date(2026, 3, 10, 10, 0), 2, settings, UTC,
        )
        assertEquals(
            listOf(date(2026, 3, 10, 12, 30), date(2026, 3, 10, 13, 0)),
            projected.map { it.fireDate },
        )

        val f = EngineFixture(listOf(reminder), settings, now = date(2026, 3, 10, 10, 0))
        val fired = mutableListOf<Instant>()
        var cursor = date(2026, 3, 10, 10, 0)
        while (cursor <= date(2026, 3, 10, 13, 0)) {
            f.clock.set(cursor)
            if (f.engine.tick().isNotEmpty()) fired += cursor
            cursor = cursor.plus(seconds(60))
        }
        assertEquals(projected.map { it.fireDate }, fired)
    }

    @Test
    fun nextUpDuringTimedPauseLooksPastThePause() {
        val reminder = Reminder(
            title = "Water",
            schedule = Schedule.Interval(30),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 30),
        )
        val engine = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 10, 0)).engine

        engine.pause(minutes = 120)
        assertEquals(date(2026, 3, 10, 12, 30), engine.nextUp?.date)

        engine.setPaused(true)
        assertNull(engine.nextUp, "An indefinite pause schedules nothing")
    }

    // MARK: Absorption respects quiet hours

    /**
     * An interval fire that fell due inside quiet hours is not a missed
     * reminder: the live engine holds it until the window ends. Opening the
     * app at 06:00 must leave it to fire at 07:00.
     */
    @Test
    fun absorbLeavesAFireHeldByQuietHours() {
        val reminder = Reminder(
            title = "Water",
            schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 20, 0),
            lastFiredAt = date(2026, 3, 10, 22, 30),
        )
        val f = EngineFixture(listOf(reminder), quietSettings(), now = date(2026, 3, 11, 6, 0))

        assertTrue(f.engine.absorbBacklogFromDowntime().isEmpty())
        assertTrue(f.engine.events.isEmpty(), "No false 'missed' entry")
        assertEquals(date(2026, 3, 10, 22, 30), f.engine.reminders[0].lastFiredAt)

        f.clock.set(date(2026, 3, 11, 7, 0, 5))
        assertEquals(1, f.engine.tick().size)
        assertEquals(listOf("Water"), f.presenter.presented.map { it.title })
    }

    @Test
    fun absorbLeavesASnoozeHeldByQuietHours() {
        val reminder = Reminder(
            title = "Tilt",
            schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 20, 0),
            lastFiredAt = date(2026, 3, 10, 21, 0),
            snoozedUntil = date(2026, 3, 10, 23, 30),
        )
        val engine =
            EngineFixture(listOf(reminder), quietSettings(), now = date(2026, 3, 11, 6, 0)).engine

        assertTrue(engine.absorbBacklogFromDowntime().isEmpty())
        assertEquals(date(2026, 3, 10, 23, 30), engine.reminders[0].snoozedUntil)
    }

    /**
     * Once the window that held a fire has ended and the grace has passed, it
     * really was missed.
     */
    @Test
    fun absorbConsumesAFireWhoseQuietWindowEndedLongAgo() {
        val reminder = Reminder(
            title = "Water",
            schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 20, 0),
            lastFiredAt = date(2026, 3, 10, 22, 30),
        )
        val engine =
            EngineFixture(listOf(reminder), quietSettings(), now = date(2026, 3, 11, 9, 0)).engine

        assertEquals(1, engine.absorbBacklogFromDowntime().size)
        assertEquals(listOf(ReminderEvent.Outcome.MISSED), engine.events.map { it.outcome })
        assertEquals(date(2026, 3, 11, 9, 0), engine.reminders[0].lastFiredAt)
    }

    // MARK: External fires

    /**
     * History dates a fire at the moment it reached the user, whichever path
     * noticed it: an external wall-clock catch-up delivered at 07:00 for the
     * 17:00 slot is a 07:00 event, exactly as tick() would have recorded it.
     */
    @Test
    fun externalFireIsRecordedAtDeliveryTimeAndAnchoredAtTheStamp() {
        val reminder = Reminder(
            title = "Stretch",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 10, 9, 0),
        )
        val engine = EngineFixture(listOf(reminder), now = date(2026, 3, 11, 8, 0)).engine

        engine.recordExternalFire(
            reminder.id, date(2026, 3, 10, 17, 0), deliveredAt = date(2026, 3, 11, 7, 0),
        )

        assertEquals(date(2026, 3, 10, 17, 0), engine.reminders[0].lastFiredAt)
        assertEquals(listOf(date(2026, 3, 11, 7, 0)), engine.events.map { it.date })
        assertEquals(listOf(ReminderEvent.Outcome.FIRED), engine.events.map { it.outcome })
    }

    /**
     * An alarm rule may have occurrences from before the reminder existed;
     * recording one of those would invent a fire.
     */
    @Test
    fun externalFireBeforeTheReminderExistedIsIgnored() {
        val reminder = Reminder(
            title = "Meds",
            schedule = Schedule.DailyAt(hour = 9, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 10, 10, 0),
        )
        val engine = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 10, 5)).engine

        engine.recordExternalFire(reminder.id, date(2026, 3, 10, 9, 0))

        assertNull(engine.reminders[0].lastFiredAt)
        assertTrue(engine.events.isEmpty())
    }

    @Test
    fun batchOfExternalFiresPersistsOnce() {
        val a = Reminder(
            title = "A", schedule = Schedule.Interval(60), createdAt = date(2026, 3, 10, 9, 0),
        )
        val b = Reminder(
            title = "B", schedule = Schedule.Interval(60), createdAt = date(2026, 3, 10, 9, 0),
        )
        val store = CountingStore(AppData(reminders = listOf(a, b)))
        val engine = ReminderEngine(
            store, MutableDateProvider(date(2026, 3, 10, 12, 0)), presenter = null,
        ) { UTC }
        val before = store.saveCount

        engine.recordExternalFires(
            listOf(
                ReminderEngine.ExternalFire(a.id, stampDate = date(2026, 3, 10, 10, 0)),
                ReminderEngine.ExternalFire(b.id, stampDate = date(2026, 3, 10, 10, 0)),
                ReminderEngine.ExternalFire(a.id, stampDate = date(2026, 3, 10, 11, 0)),
            ),
        )

        assertEquals(1, store.saveCount - before)
        assertEquals(3, engine.events.count { it.outcome == ReminderEvent.Outcome.FIRED })
        assertEquals(date(2026, 3, 10, 11, 0), engine.reminder(a.id)?.lastFiredAt)
    }

    // MARK: The engine and the projection never disagree

    /**
     * Runs the live engine for three days over a mixed set of reminders with
     * quiet hours, and checks that every fire it produces is exactly the next
     * one the projection predicted from the start: same reminder, same
     * moment, same stamp.
     */
    @Test
    fun engineTicksReproduceTheProjectionOverThreeDays() {
        val start = date(2026, 3, 10, 8, 0)
        val settings = quietSettings(allowsCritical = false)

        val water = Reminder(
            title = "Water", schedule = Schedule.Interval(95), priority = Priority.NORMAL,
            createdAt = start, lastFiredAt = start,
        )
        val stretch = Reminder(
            title = "Stretch",
            schedule = Schedule.DailyAt(hour = 21, minute = 30, dayInterval = 1),
            priority = Priority.IMPORTANT, createdAt = start,
        )
        val night = Reminder(
            title = "Night check",
            schedule = Schedule.DailyAt(hour = 23, minute = 15, dayInterval = 2),
            priority = Priority.CRITICAL, createdAt = start,
        )
        val call = Reminder(
            title = "Call",
            schedule = Schedule.WeeklyAt(6, 45, weekdays = setOf(3, 4, 5)), // Tue–Thu
            priority = Priority.NORMAL, createdAt = start,
        )
        val snoozed = Reminder(
            title = "Tilt", schedule = Schedule.Interval(240), priority = Priority.CRITICAL,
            createdAt = start, snoozedUntil = start.plus(minutes(20)),
        )

        val reminders = listOf(water, stretch, night, call, snoozed)
        val expected = reminders.associate {
            it.id to Scheduler.projectedFires(it, start, 64, settings, UTC)
        }

        // Ticks land every five minutes, so a fire is delivered by the first
        // tick at or after its projected moment.
        val tickSeconds = 5 * 60L
        fun tickAtOrAfter(date: Instant): Instant {
            val elapsed = Duration.between(start, date).toMillis() / 1000.0
            return start.plus(seconds(ceil(elapsed / tickSeconds).toLong() * tickSeconds))
        }

        val f = EngineFixture(reminders, settings, now = start)
        val seen = mutableMapOf<UUID, MutableList<ProjectedFire>>()
        var cursor = start
        val end = start.plus(hours(3 * 24))
        while (cursor <= end) {
            f.clock.set(cursor)
            for (fired in f.engine.tick()) {
                seen.getOrPut(fired.id) { mutableListOf() } +=
                    ProjectedFire(cursor, fired.lastFiredAt!!)
            }
            cursor = cursor.plus(seconds(tickSeconds))
        }

        for (reminder in reminders) {
            val predicted = expected.getValue(reminder.id).filter { it.fireDate <= end }
            val actual = seen[reminder.id].orEmpty()
            assertEquals(
                predicted.map { tickAtOrAfter(it.fireDate) }, actual.map { it.fireDate },
                "${reminder.title}: fire moments",
            )
            assertEquals(
                predicted.map { it.stampDate }, actual.map { it.stampDate },
                "${reminder.title}: stamps",
            )
        }
        assertFalse(seen.isEmpty())
    }

    /** A store that counts writes, for asserting batch persistence. */
    private class CountingStore(private var data: AppData) : DataStoring {
        var saveCount = 0
            private set

        override val hasPersistedData: Boolean get() = true

        override fun load(): AppData = data

        override fun save(data: AppData) {
            this.data = data
            saveCount += 1
        }
    }
}
