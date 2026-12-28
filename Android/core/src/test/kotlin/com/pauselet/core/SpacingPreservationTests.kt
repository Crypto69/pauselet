package com.pauselet.core

import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Pausing and resuming used to weld interval reminders together.
 *
 * The old re-anchor stamped every interval reminder with the same `now`, and
 * since the next fire is `anchor + interval`, every reminder sharing an
 * interval then fired at the same second, and stayed that way forever. The
 * user-visible symptom was three "Every hour" reminders all counting down
 * "58 min", with unrelated exercises arriving at once.
 *
 * These tests pin the spacing that must survive a pause, a timed pause, and a
 * device sleeping.
 */
class SpacingPreservationTests {
    /**
     * Three hourly reminders, deliberately staggered 20 minutes apart, as a
     * user would set up over a morning.
     */
    private fun staggeredHourlyTrio(start: Instant): List<Reminder> =
        listOf("Lean Back" to 0L, "Drink Water" to 20L, "Chin Tuck" to 40L)
            .map { (title, offset) ->
                Reminder(
                    title = title,
                    schedule = Schedule.Interval(60),
                    createdAt = start,
                    lastFiredAt = start.plus(minutes(offset)),
                )
            }

    private fun nextFires(f: EngineFixture): List<Instant> =
        f.engine.reminders.map { Scheduler.nextFireDate(it, f.clock.now(), UTC)!! }

    private fun gaps(fires: List<Instant>): List<Duration> =
        fires.zipWithNext { a, b -> Duration.between(a, b) }

    private fun spread(fires: List<Instant>): Duration = Duration.between(fires.min(), fires.max())

    // MARK: The reported bug

    /**
     * The screenshot: three hourly reminders that were 20 minutes apart must
     * still be 20 minutes apart after an indefinite pause is lifted.
     */
    @Test
    fun resumeKeepsHourlyRemindersSpacedApart() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 9, 50))

        f.engine.setPaused(true)
        f.clock.advance(minutes(30)) // resume at 10:20, all still mid-interval
        f.engine.resume()

        val fires = nextFires(f)
        assertEquals(
            listOf(minutes(20), minutes(20)), gaps(fires),
            "The original 20-minute spacing must survive a pause",
        )
        assertEquals(3, fires.toSet().size, "No two reminders may share a fire time")
    }

    /** The precise regression: identical fire times are what the user saw. */
    @Test
    fun resumeDoesNotCollapseRemindersOntoOneInstant() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 9, 50))

        f.engine.setPaused(true)
        f.clock.advance(minutes(45))
        f.engine.resume()

        val countdowns = nextFires(f).map { Scheduler.countdownText(f.clock.now(), it) }
        assertEquals(
            3, countdowns.toSet().size,
            "Three hourly reminders must not all read the same countdown",
        )
    }

    /**
     * Phase is preserved exactly: a reminder with 50 minutes left comes back
     * with 50 minutes left, not a fresh full hour.
     */
    @Test
    fun resumePreservesRemainingTimeExactly() {
        val start = date(2026, 3, 10, 9, 0)
        val water = Reminder(
            title = "Drink Water", schedule = Schedule.Interval(60), createdAt = start,
            lastFiredAt = date(2026, 3, 10, 9, 50), // 50 min left at 10:00
        )
        val tuck = Reminder(
            title = "Chin Tuck", schedule = Schedule.Interval(60), createdAt = start,
            lastFiredAt = date(2026, 3, 10, 9, 12), // 12 min left at 10:00
        )

        val f = EngineFixture(listOf(water, tuck), now = date(2026, 3, 10, 10, 0))
        f.engine.setPaused(true)
        f.clock.advance(hours(4)) // a long pause: resume at 14:00
        f.engine.resume()

        val fires = nextFires(f)
        assertEquals(date(2026, 3, 10, 14, 50), fires[0], "50 minutes left, still 50")
        assertEquals(date(2026, 3, 10, 14, 12), fires[1], "12 minutes left, still 12")
    }

    // MARK: Overdue reminders are staggered, not stacked

    /**
     * Reminders whose intervals fully elapsed during the pause have no phase
     * left, so they are spread over the next few minutes instead of firing
     * together, and in the order they were originally due.
     */
    @Test
    fun fullyOverdueRemindersComeBackStaggeredInOriginalOrder() {
        val start = date(2026, 3, 10, 9, 0)
        // Each has already gone past due by the time we pause.
        val reminders = listOf("First" to 0L, "Second" to 5L, "Third" to 10L)
            .map { (title, offset) ->
                Reminder(
                    title = title, schedule = Schedule.Interval(30), createdAt = start,
                    lastFiredAt = start.plus(minutes(offset)),
                )
            }
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 10, 30))

        f.engine.setPaused(true)
        f.clock.advance(hours(2))
        f.engine.resume()

        val fires = nextFires(f)
        assertEquals(3, fires.toSet().size, "Overdue reminders must not stack on one instant")
        assertEquals(
            fires.sorted(), fires, "They come back in the order they were originally due",
        )
        assertTrue(spread(fires) <= minutes(10), "The whole backlog lands within minutes")
    }

    /**
     * Staggering must not reintroduce the burst the old code avoided: nothing
     * fires the instant the user comes back.
     */
    @Test
    fun nothingFiresImmediatelyOnResume() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 9, 50))

        f.engine.setPaused(true)
        f.clock.advance(hours(6))
        f.engine.resume()

        assertTrue(f.engine.tick().isEmpty(), "A resume must never dump a backlog")
        assertTrue(f.presenter.presented.isEmpty())
    }

    // MARK: Timed pause

    @Test
    fun timedPauseExpiryKeepsSpacing() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 9, 50))

        f.engine.pause(minutes = 60) // paused 09:50 -> 10:50
        f.clock.set(date(2026, 3, 10, 10, 50))
        assertTrue(f.engine.tick().isEmpty(), "The pause absorbs the overdue fire")

        val fires = nextFires(f)
        assertEquals(3, fires.toSet().size, "A timed pause must not collapse them either")
        assertEquals(
            listOf(minutes(20), minutes(20)), gaps(fires.sorted()),
            "Spacing survives a timed pause",
        )
    }

    /**
     * The projection drives the alarms scheduled ahead of time, so it must
     * predict the same spacing the live engine produces.
     */
    @Test
    fun projectionAgreesWithTheEngineDuringATimedPause() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val now = date(2026, 3, 10, 9, 50)
        val settings = Settings(
            isPaused = true, pausedAt = now, pausedUntil = date(2026, 3, 10, 10, 50),
        )

        val projected = reminders.map {
            Scheduler.projectedFires(it, now, 1, settings, UTC)[0].fireDate
        }
        assertEquals(
            3, projected.toSet().size,
            "The projection must not schedule three notifications for the same second",
        )

        // And it matches what the engine actually does when the pause expires.
        val f = EngineFixture(reminders, settings, now = now)
        f.clock.set(date(2026, 3, 10, 10, 50))
        f.engine.tick()
        assertEquals(projected.sorted(), nextFires(f).sorted())
    }

    // MARK: Device sleep

    @Test
    fun wakingFromSleepKeepsRemindersApart() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 9, 50))

        // The device sleeps for hours; every interval lapses unmeasured.
        f.clock.set(date(2026, 3, 10, 17, 0))
        f.engine.absorbBacklogFromDowntime()

        val fires = nextFires(f)
        assertEquals(3, fires.toSet().size, "Waking up must not weld them together")
        assertEquals(fires.sorted(), fires, "Original order is kept")
    }

    // MARK: Anchors set during the downtime

    /**
     * A reminder added while paused has only been idle since it was added.
     * Resume must shift it by that, not by the whole pause: the old code
     * pushed such a reminder an hour past its interval for every hour of
     * pause that preceded it.
     */
    @Test
    fun resumeShiftsAnAnchorSetDuringThePauseOnlyFromThatPoint() {
        val start = date(2026, 3, 10, 9, 0)
        val hourly = Reminder(
            title = "Hourly", schedule = Schedule.Interval(60),
            createdAt = start, lastFiredAt = start,
        )
        val f = EngineFixture(listOf(hourly), now = date(2026, 3, 10, 9, 30))

        f.engine.setPaused(true) // 30 minutes left on the hourly.
        f.clock.set(date(2026, 3, 10, 10, 30))
        f.engine.add(Reminder(title = "Added while paused", schedule = Schedule.Interval(20)))
        f.clock.set(date(2026, 3, 10, 11, 0))
        f.engine.resume()

        val fires = f.engine.reminders.associate {
            it.title to Scheduler.nextFireDate(it, f.clock.now(), UTC)
        }
        assertEquals(date(2026, 3, 10, 11, 30), fires["Hourly"], "Still 30 minutes left")
        assertEquals(
            date(2026, 3, 10, 11, 20), fires["Added while paused"],
            "A full 20 minutes from when it was added, not 20 minutes plus the pause",
        )
    }

    /**
     * Relaunching while paused: nothing was owed, so the launch backlog has
     * nothing to absorb, records no miss, and resume still preserves the
     * phase the pause found. (The old absorber re-anchored the reminder to
     * the relaunch and resume then shifted it by the whole pause again.)
     */
    @Test
    fun relaunchingWhilePausedAbsorbsNothingAndResumeKeepsThePhase() {
        val reminder = Reminder(
            title = "Hourly", schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 8, 0), lastFiredAt = date(2026, 3, 10, 8, 30),
        )
        val store = InMemoryDataStore(AppData(reminders = listOf(reminder)))
        val clock = MutableDateProvider(date(2026, 3, 10, 9, 0))
        val first = ReminderEngine(store, clock, RecordingPresenter()) { UTC }
        first.setPaused(true) // 30 minutes left.

        // A day later the app is opened again, still paused.
        clock.set(date(2026, 3, 11, 14, 0))
        val relaunched = ReminderEngine(store, clock, RecordingPresenter()) { UTC }
        assertTrue(relaunched.absorbBacklogFromDowntime().isEmpty())
        assertTrue(relaunched.events.isEmpty(), "Nothing was missed while paused")
        assertEquals(date(2026, 3, 10, 8, 30), relaunched.reminders[0].lastFiredAt)

        clock.set(date(2026, 3, 11, 15, 0))
        relaunched.resume()
        assertEquals(
            date(2026, 3, 11, 15, 30),
            Scheduler.nextFireDate(relaunched.reminders[0], clock.now(), UTC),
            "The 30 minutes that were left are still left",
        )
    }

    /**
     * The tick's own sleep catch-up: every overdue reminder fires on waking,
     * and their stamps are spread `staggerStep` apart in the order they were
     * due, so the next round does not arrive on one instant.
     */
    @Test
    fun wakingFromSleepThroughTheTickKeepsRemindersApart() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 9, 50))

        f.clock.set(date(2026, 3, 10, 17, 0))
        assertEquals(3, f.engine.tick().size, "Every catch-up fires on wake")

        val fires = nextFires(f)
        assertEquals(3, fires.toSet().size, "Waking up must not weld them together")
        assertEquals(fires.sorted(), fires, "Original order is kept")
        assertEquals(
            date(2026, 3, 10, 18, 0), fires.last(), "The last to come due is a full hour away",
        )
        assertEquals(
            Scheduler.staggerStep.multipliedBy(2), Duration.between(fires.first(), fires.last()),
        )

        // The next round arrives one at a time, most overdue first.
        f.clock.set(fires[0])
        assertEquals(listOf("Lean Back"), f.engine.tick().map { it.title })
        assertEquals(
            f.clock.now(), f.engine.reminders[0].lastFiredAt, "A lone fire is stamped as usual",
        )
    }

    /**
     * Pausing again while already paused (indefinite, then "for 30 minutes")
     * must keep the original start: that is when the countdowns stopped.
     */
    @Test
    fun pausingAgainWhilePausedKeepsTheOriginalStart() {
        val reminder = Reminder(
            title = "Hourly", schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 9, 0),
            lastFiredAt = date(2026, 3, 10, 9, 15), // 15 minutes left at 10:00.
        )
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 10, 0))

        f.engine.setPaused(true)
        f.clock.set(date(2026, 3, 10, 11, 0))
        f.engine.pause(minutes = 30)
        assertEquals(date(2026, 3, 10, 10, 0), f.engine.settings.pausedAt)

        f.clock.set(date(2026, 3, 10, 11, 30))
        f.engine.tick() // The timed pause lifts.
        assertEquals(
            listOf(date(2026, 3, 10, 11, 45)), nextFires(f),
            "15 minutes left, measured from the first pause",
        )
    }

    /**
     * The projection during a timed pause must not drift as the pause wears
     * on: at every moment it says what the engine will do when the pause
     * lifts.
     */
    @Test
    fun projectionIsStableThroughoutATimedPause() {
        val reminder = Reminder(
            title = "Hourly", schedule = Schedule.Interval(60),
            createdAt = date(2026, 3, 10, 9, 0), lastFiredAt = date(2026, 3, 10, 9, 50),
        )
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 10, 0))
        f.engine.pause(minutes = 120)

        fun projected(): Instant = Scheduler.projectedFires(
            f.engine.reminders[0], f.clock.now(), 1, f.engine.settings, UTC,
        )[0].fireDate
        assertEquals(date(2026, 3, 10, 12, 50), projected())
        f.clock.set(date(2026, 3, 10, 11, 0))
        assertEquals(date(2026, 3, 10, 12, 50), projected(), "Same answer an hour in")

        f.clock.set(date(2026, 3, 10, 12, 0))
        f.engine.tick()
        assertEquals(listOf(date(2026, 3, 10, 12, 50)), nextFires(f))
    }

    // MARK: Wall-clock schedules are untouched

    /**
     * A daily reminder is anchored to the clock, not to the downtime. Resume
     * must leave its grid alone.
     */
    @Test
    fun resumeDoesNotMoveWallClockReminders() {
        val reminder = Reminder(
            title = "Wind Down",
            schedule = Schedule.DailyAt(hour = 20, minute = 59, dayInterval = 1),
            createdAt = date(2026, 3, 10, 9, 0),
        )
        val f = EngineFixture(listOf(reminder), now = date(2026, 3, 10, 10, 0))

        f.engine.setPaused(true)
        f.clock.advance(hours(3))
        f.engine.resume()

        assertNull(
            f.engine.reminders[0].lastFiredAt,
            "A daily schedule keeps its clock anchor across a pause",
        )
        assertEquals(listOf(date(2026, 3, 10, 20, 59)), nextFires(f))
    }

    /**
     * A pause shorter than the gap between two reminders cannot make them
     * converge, no matter how many times it happens. This is the property the
     * old code violated: repeated pausing dragged everything together.
     */
    @Test
    fun repeatedPausingNeverConvergesReminders() {
        val reminders = staggeredHourlyTrio(date(2026, 3, 10, 9, 0))
        val f = EngineFixture(reminders, now = date(2026, 3, 10, 9, 45))

        repeat(12) {
            f.engine.setPaused(true)
            f.clock.advance(minutes(7))
            f.engine.resume()
            f.clock.advance(minutes(3))
            f.engine.tick()
        }

        val fires = nextFires(f)
        assertEquals(
            3, fires.toSet().size,
            "Twelve pause cycles must still leave three distinct fire times",
        )
        assertTrue(spread(fires) > minutes(20), "They stay meaningfully spread out")
    }
}
