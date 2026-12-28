package com.pauselet.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * How firmly a Critical takeover holds the screen while its countdown runs.
 *
 * The Swift suite also pins how long Esc is held to leave a locked takeover.
 * That exit is a desktop's; a phone has its Home gesture, so there is nothing
 * to measure here.
 */
class DismissalTests {
    private fun critical(countdown: Int? = 300, dismissal: TakeoverDismissal? = null) = Reminder(
        title = "Tilt back",
        schedule = Schedule.Interval(60),
        priority = Priority.CRITICAL,
        activityDurationSeconds = countdown,
        dismissal = dismissal,
        createdAt = epoch(1_760_000_000),
    )

    private fun encode(reminder: Reminder): String =
        AppDataJson.encode(AppData(reminders = listOf(reminder))).toString(Charsets.UTF_8)

    private fun decode(text: String): Reminder =
        AppDataJson.decode(text.toByteArray()).reminders.single()

    @Test
    fun anyTimeByDefault() {
        assertEquals(TakeoverDismissal.ANYTIME, Takeover.dismissal(critical()))
    }

    @Test
    fun theChosenLevelAppliesWithACountdown() {
        assertEquals(
            TakeoverDismissal.SNOOZE_ONLY,
            Takeover.dismissal(critical(dismissal = TakeoverDismissal.SNOOZE_ONLY)),
        )
        assertEquals(
            TakeoverDismissal.LOCKED,
            Takeover.dismissal(critical(dismissal = TakeoverDismissal.LOCKED)),
        )
    }

    /**
     * Without a countdown there is no moment to unlock at: a hand-edited file
     * must not produce a screen that can never be dismissed.
     */
    @Test
    fun noLevelWithoutACountdown() {
        assertEquals(
            TakeoverDismissal.ANYTIME,
            Takeover.dismissal(critical(countdown = null, dismissal = TakeoverDismissal.LOCKED)),
        )
        assertEquals(
            TakeoverDismissal.ANYTIME,
            Takeover.dismissal(critical(countdown = 0, dismissal = TakeoverDismissal.LOCKED)),
        )
    }

    @Test
    fun anyTimeAllowsBothThroughout() {
        assertTrue(Takeover.canFinish(TakeoverDismissal.ANYTIME, remaining = 299))
        assertTrue(Takeover.canSnooze(TakeoverDismissal.ANYTIME, remaining = 299))
    }

    @Test
    fun snoozeOnlyHoldsDoneUntilTheTimerEnds() {
        assertFalse(Takeover.canFinish(TakeoverDismissal.SNOOZE_ONLY, remaining = 1))
        assertTrue(Takeover.canSnooze(TakeoverDismissal.SNOOZE_ONLY, remaining = 1))
        assertTrue(Takeover.canFinish(TakeoverDismissal.SNOOZE_ONLY, remaining = 0))
    }

    @Test
    fun lockedHoldsBothUntilTheTimerEnds() {
        assertFalse(Takeover.canFinish(TakeoverDismissal.LOCKED, remaining = 1))
        assertFalse(Takeover.canSnooze(TakeoverDismissal.LOCKED, remaining = 1))
        assertTrue(Takeover.canFinish(TakeoverDismissal.LOCKED, remaining = 0))
        assertTrue(Takeover.canSnooze(TakeoverDismissal.LOCKED, remaining = 0))
    }

    @Test
    fun persistsAndTheDefaultIsNotWritten() {
        val open = encode(critical())
        assertFalse(
            "dismissal" in open, "the default encodes exactly as before the option existed",
        )
        assertNull(decode(open).dismissal)

        val locked = encode(critical(dismissal = TakeoverDismissal.LOCKED))
        assertTrue("\"dismissal\" : \"locked\"" in locked)
        assertEquals(TakeoverDismissal.LOCKED, decode(locked).dismissal)
    }

    /**
     * A level this build does not know, written by a newer one, reads as
     * unset. The alternative is a decode failure, which costs the user every
     * reminder in the file.
     */
    @Test
    fun anUnknownLevelReadsAsUnset() {
        val locked = encode(critical(dismissal = TakeoverDismissal.LOCKED))
        val newer = locked.replace("\"locked\"", "\"handcuffed\"")
        assertTrue("\"dismissal\" : \"handcuffed\"" in newer)

        val reminder = decode(newer)
        assertNull(reminder.dismissal)
        assertEquals("Tilt back", reminder.title)
    }

    @Test
    fun everyLevelHasATitle() {
        for (level in TakeoverDismissal.entries) assertTrue(level.title.isNotEmpty())
    }

    /**
     * The captions are shared; only the locked level's last sentence is the
     * platform's.
     */
    @Test
    fun captionsAreSharedAndTheLockedOneEndsWithThePlatformsExit() {
        assertEquals(
            "Done and Snooze work at any time.",
            TakeoverDismissal.ANYTIME.caption(lockedExit = "x"),
        )
        assertFalse("x" in TakeoverDismissal.SNOOZE_ONLY.caption(lockedExit = "x"))
        assertTrue(
            TakeoverDismissal.LOCKED.caption(lockedExit = "Hold Esc.").endsWith("Hold Esc."),
        )
    }

    /** From the Windows suite: the stored names are the Swift enum's. */
    @Test
    fun rawValuesRoundTripAndMatchTheSwiftEnum() {
        for (level in TakeoverDismissal.entries) {
            assertEquals(level, TakeoverDismissal.fromRaw(level.rawValue))
        }
        assertEquals(
            listOf("anytime", "snoozeOnly", "locked"),
            TakeoverDismissal.entries.map { it.rawValue },
        )
        val snoozeOnly = encode(critical(dismissal = TakeoverDismissal.SNOOZE_ONLY))
        assertTrue("\"dismissal\" : \"snoozeOnly\"" in snoozeOnly)
    }
}
