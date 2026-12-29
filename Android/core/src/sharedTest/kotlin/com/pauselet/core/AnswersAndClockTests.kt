package com.pauselet.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** Answers given ahead of time or not at all, and a clock that was set back. */
class AnswersAndClockTests {
    private val nine = date(2026, 3, 9, 9, 0)
    private fun reminder(schedule: Schedule, lastFiredAt: Instant? = null) = Reminder(
        title = "Tilt", schedule = schedule, priority = Priority.CRITICAL,
        createdAt = nine, lastFiredAt = lastFiredAt,
    )
    private val daily = reminder(Schedule.DailyAt(17, 0, 1))
    private val hourly = reminder(Schedule.Interval(60))

    // MARK: Done ahead of time

    @Test
    fun doneEarlyWorksEveryDay() {
        val f = EngineFixture(listOf(daily), now = nine)
        for (day in 9..12) {
            f.clock.set(date(2026, 3, day, 15, 0))
            f.engine.complete(daily.id)
            f.clock.set(date(2026, 3, day, 17, 0, 5))
            assertTrue(f.engine.tick().isEmpty(), "Done early on the ${day}th, so silent")
        }
        // A day without it, and it fires as usual.
        f.clock.set(date(2026, 3, 13, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun aSecondDoneBeforeTheSlotLeavesTheNextDayAlone() {
        val f = EngineFixture(listOf(daily), now = nine)
        f.clock.set(date(2026, 3, 9, 15, 0))
        f.engine.complete(daily.id)
        f.clock.set(date(2026, 3, 9, 15, 1))
        f.engine.complete(daily.id)
        f.clock.set(date(2026, 3, 9, 17, 0, 5))
        assertTrue(f.engine.tick().isEmpty())
        f.clock.set(date(2026, 3, 10, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun answeringTheSameFireTwiceLeavesTheNextSlotAlone() {
        val f = EngineFixture(listOf(daily), now = nine)
        f.clock.set(date(2026, 3, 9, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
        f.engine.complete(daily.id)
        f.engine.complete(daily.id, answersFire = true)
        f.clock.set(date(2026, 3, 10, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun anAnswerAfterTheFireKeepsTheNextSlot() {
        val f = EngineFixture(listOf(daily), now = nine)
        f.engine.complete(daily.id)
        f.clock.set(date(2026, 3, 10, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
        f.engine.complete(daily.id)
        f.clock.set(date(2026, 3, 11, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun doneEarlyAfterSwitchingOnConsumesTheSlot() {
        val f = EngineFixture(listOf(daily.copy(isEnabled = false)), now = nine)
        f.engine.setEnabled(true, daily.id)
        f.clock.advance(hours(1))
        f.engine.complete(daily.id)
        f.clock.set(date(2026, 3, 9, 17, 0, 5))
        assertTrue(f.engine.tick().isEmpty())
    }

    // MARK: No answer

    @Test
    fun onlyAFireWithoutAnAnswerIsUnanswered() {
        val answers = mapOf<String, ReminderEngine.() -> Unit>(
            "Done" to { complete(hourly.id) },
            "Snooze" to { snooze(hourly.id) },
            "dismissed" to { dismiss(hourly.id) },
        )
        for ((name, answer) in answers) {
            val f = EngineFixture(listOf(hourly), now = nine)
            assertTrue(f.engine.unansweredCriticals().isEmpty())
            f.clock.advance(hours(1))
            f.engine.tick()
            assertEquals(listOf(hourly.id), f.engine.unansweredCriticals().map { it.id })
            f.engine.answer()
            assertTrue(f.engine.unansweredCriticals().isEmpty(), name)
        }
    }

    // MARK: The clock

    /** The clock was a day ahead when it fired, and is then put right. */
    @Test
    fun aClockSetBackDoesNotSilenceARepeatingReminder() {
        val f = EngineFixture(listOf(hourly), now = nine.plus(hours(24)))
        assertEquals(1, f.engine.tick().size)
        f.clock.set(nine.plus(minutes(10)))
        f.engine.clockMovedBack(hours(24))
        f.clock.set(nine.plus(minutes(70)))
        assertEquals(1, f.engine.tick().size)
    }

    @Test
    fun aClockSetBackMovesASnoozeAndAPause() {
        val f = EngineFixture(listOf(hourly), now = nine.plus(hours(24)))
        f.engine.snooze(hourly.id, minutes = 5)
        f.engine.pause(30)
        f.clock.set(nine)
        f.engine.clockMovedBack(hours(24))
        assertEquals(nine.plus(minutes(5)), f.engine.reminders.first().snoozedUntil)
        assertEquals(nine.plus(minutes(30)), f.engine.settings.pausedUntil)
        assertEquals(nine, f.engine.settings.pausedAt)
    }

    @Test
    fun aClockSetBackBringsADailySlotRoundAgain() {
        val f = EngineFixture(listOf(daily), now = date(2026, 3, 10, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
        f.clock.set(date(2026, 3, 9, 16, 0))
        f.engine.clockMovedBack(hours(25))
        f.clock.set(date(2026, 3, 9, 17, 0, 5))
        assertEquals(1, f.engine.tick().size)
    }
}
