package com.pauselet.pauselet.ui

import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.Schedule
import com.pauselet.core.Settings
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.TakeoverSession
import com.pauselet.pauselet.coach.ExerciseCoach
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import org.junit.Test

/** The small decisions the screens make outside their layouts. */
class ScreenLogicTests {
    private val now = Instant.ofEpochSecond(1_800_000_000)

    private fun reminder(title: String, minutes: Int = 60) =
        Reminder(title = title, schedule = Schedule.Interval(minutes), createdAt = now)

    // MARK: - The list

    private fun sortedTitles(vararg reminders: Reminder) =
        sortedEntries(reminders.toList(), ZoneOffset.UTC).map { it.reminder.title }

    @Test
    fun `the list is in the order reminders fall due`() = assertEquals(
        listOf("Soon", "Later", "Latest"),
        sortedTitles(reminder("Latest", 90), reminder("Soon", 10), reminder("Later", 60)),
    )

    @Test
    fun `a snooze counts as the time it falls due`() = assertEquals(
        listOf("Next", "Snoozed"),
        sortedTitles(
            reminder("Snoozed", 10).copy(snoozedUntil = now.plusSeconds(3_600)),
            reminder("Next", 30),
        ),
    )

    @Test
    fun `reminders with nothing pending come last, by title`() {
        val off = listOf("B", "A").map { reminder(it, minutes = 1).copy(isEnabled = false) }

        assertEquals(listOf("On", "A", "B"), sortedTitles(*off.toTypedArray(), reminder("On")))
        assertNull(sortedEntries(off, ZoneOffset.UTC).first().next)
    }

    @Test
    fun `a duplicate is the same reminder with a new name and no past`() {
        val original = reminder("Tilt").copy(
            message = "Five minutes.", priority = Priority.CRITICAL, isEnabled = false,
            lastFiredAt = now, lastAcknowledgedAt = now, snoozedUntil = now,
        )
        val copy = original.duplicated()

        assertNotEquals(original.id, copy.id)
        assertEquals(
            original.copy(
                id = copy.id, title = "Tilt copy",
                lastFiredAt = null, lastAcknowledgedAt = null, snoozedUntil = null,
            ),
            copy,
        )
    }

    // MARK: - Reordering

    @Test
    fun `an item moves to where it is sent`() {
        val list = listOf("a", "b", "c")

        assertEquals(listOf("b", "a", "c"), list.moved(0, 1))
        assertEquals(listOf("b", "c", "a"), list.moved(0, 2))
        assertEquals(listOf("c", "a", "b"), list.moved(2, 0))
    }

    @Test
    fun `a move that goes nowhere changes nothing`() {
        val list = listOf("a", "b")

        for ((from, to) in listOf(1 to 1, 0 to -1, 1 to 2, -1 to 0, 2 to 0)) {
            assertEquals(list, list.moved(from, to))
        }
    }

    // MARK: - The takeover's words

    @Test
    fun `the countdown reads as minutes and seconds`() = assertEquals(
        listOf("0:00", "0:09", "1:00", "5:05", "120:00"),
        listOf(0, 9, 60, 305, 7_200).map(::clockText),
    )

    /** So a skipped exercise does not read as an unfinished one. */
    @Test
    fun `progress mentions skipped exercises once there are some`() {
        fun caption(done: Int, skipped: Int) = progressCaption(
            ExerciseCoach.State(
                completed = List(done) { UUID.randomUUID() }.toSet(),
                cancelled = List(skipped) { UUID.randomUUID() }.toSet(),
                now = now, exercises = emptyList(),
            ),
            total = 5,
        )

        assertEquals("0 of 5 done", caption(done = 0, skipped = 0))
        assertEquals("2 of 5 done", caption(done = 2, skipped = 0))
        assertEquals("2 of 5 done · 1 skipped", caption(done = 2, skipped = 1))
    }

    private fun hint(
        dismissal: TakeoverDismissal?, remaining: Int = 300, isPreview: Boolean = false,
        countdown: Int? = 300,
    ) = lockHint(
        TakeoverSession(
            reminder("Tilt").copy(
                priority = Priority.CRITICAL, dismissal = dismissal,
                activityDurationSeconds = countdown,
            ),
            isPreview, Settings(), speech = null, play = { _, _ -> }, clock = { now },
            onFinishedByItself = {},
        ),
        remaining,
    )

    @Test
    fun `a held button says what it is waiting for`() {
        assertEquals(
            "Done unlocks when the timer ends.", hint(TakeoverDismissal.SNOOZE_ONLY),
        )
        assertEquals(
            "Unlocks when the timer ends. Leaving keeps it as a notification.",
            hint(TakeoverDismissal.LOCKED),
        )
    }

    @Test
    fun `there is no hint when nothing is held`() {
        assertNull(hint(null))
        assertNull(hint(null, isPreview = true))
        assertNull(hint(TakeoverDismissal.LOCKED, remaining = 0))
        assertNull(hint(TakeoverDismissal.LOCKED, countdown = null))
    }

    @Test
    fun `a preview says what it would hold, and for how long`() {
        assertEquals(
            "Preview: would be locked for 5:00.", hint(TakeoverDismissal.LOCKED, isPreview = true),
        )
        assertEquals(
            "Preview: would be Done-locked for 5:00.",
            hint(TakeoverDismissal.SNOOZE_ONLY, isPreview = true),
        )
    }
}
