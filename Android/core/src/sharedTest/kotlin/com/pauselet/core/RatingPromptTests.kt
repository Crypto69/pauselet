package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToLong
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * When the app may ask for a store rating: only of someone who has really used
 * it, once per version, and months apart.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RatingPromptTests {
    private val now = epoch(1_770_000_000)
    private val reminderId = UUID.randomUUID()

    private class MemoryRecord : RatingRecordStoring {
        override var record = RatingPrompt.Record()
    }

    private fun days(count: Long): Duration = Duration.ofDays(count)

    private fun event(outcome: ReminderEvent.Outcome, daysAgo: Double) = ReminderEvent(
        reminderId = reminderId, reminderTitle = "Tilt Back",
        date = now.minusSeconds((daysAgo * 86_400).roundToLong()), outcome = outcome,
    )

    /** [count] completions spread evenly over the last [overDays] days. */
    private fun completions(count: Int, overDays: Int): List<ReminderEvent> =
        List(count) { event(ReminderEvent.Outcome.COMPLETED, daysAgo = it % overDays + 0.25) }

    private fun shouldAsk(
        events: List<ReminderEvent>,
        record: RatingPrompt.Record = RatingPrompt.Record(),
        version: String = "1.5.0",
    ): Boolean = RatingPrompt.shouldAsk(record, version, events, now, UTC)

    // MARK: Earning it

    @Test
    fun asksOnceTheAppHasBeenUsedEnough() {
        assertTrue(shouldAsk(completions(20, overDays = 5)))
    }

    @Test
    fun aNewInstallIsNotAsked() {
        assertFalse(shouldAsk(emptyList()))
    }

    @Test
    fun nineteenCompletionsAreNotEnough() {
        assertFalse(shouldAsk(completions(19, overDays = 7)))
    }

    /** Twenty ticks in one afternoon is a trial, not a habit. */
    @Test
    fun completionsMustFallOnFiveDifferentDays() {
        assertFalse(shouldAsk(completions(40, overDays = 4)))
        assertTrue(shouldAsk(completions(40, overDays = 5)))
    }

    @Test
    fun onlyCompletionsCount() {
        val others = listOf(
            ReminderEvent.Outcome.FIRED, ReminderEvent.Outcome.SNOOZED,
            ReminderEvent.Outcome.DISMISSED, ReminderEvent.Outcome.MISSED,
        )
        val events = completions(19, overDays = 6) +
            others.flatMap { outcome -> List(10) { event(outcome, daysAgo = it.toDouble()) } }
        assertFalse(shouldAsk(events))
        assertTrue(shouldAsk(events + event(ReminderEvent.Outcome.COMPLETED, daysAgo = 0.1)))
    }

    /** History stamped after "now" (the clock was moved back) proves nothing. */
    @Test
    fun completionsInTheFutureAreIgnored() {
        val future = List(30) { event(ReminderEvent.Outcome.COMPLETED, daysAgo = -(it + 1.0)) }
        assertFalse(shouldAsk(future))
    }

    // MARK: Not nagging

    @Test
    fun aVersionAsksOnlyOnce() {
        val record = RatingPrompt.Record("1.5.0", lastAskedAt = now.minus(days(400)))
        val events = completions(60, overDays = 30)
        assertFalse(shouldAsk(events, record, version = "1.5.0"))
        assertTrue(shouldAsk(events, record, version = "1.5.1"))
    }

    @Test
    fun aNewVersionStillWaitsOutTheGap() {
        val events = completions(60, overDays = 30)
        val recent = RatingPrompt.Record("1.4.0", lastAskedAt = now.minus(days(119)))
        assertFalse(shouldAsk(events, recent))
        val longAgo = RatingPrompt.Record("1.4.0", lastAskedAt = now.minus(days(120)))
        assertTrue(shouldAsk(events, longAgo))
    }

    /** Three requests a year is Apple's ceiling; the gap alone keeps to it. */
    @Test
    fun theGapAllowsAtMostThreeRequestsAYear() {
        assertTrue(RatingPrompt.MINIMUM_DAYS_BETWEEN_ASKS * 3 >= 360)
    }

    @Test
    fun anAskStampedInTheFutureCountsAsJustAsked() {
        val record = RatingPrompt.Record("1.4.0", lastAskedAt = now.plus(days(10)))
        assertFalse(shouldAsk(completions(60, overDays = 30), record))
    }

    // MARK: The prompter

    private fun prompter(
        scope: CoroutineScope,
        mode: RatingPrompter.Mode = RatingPrompter.Mode.WHEN_EARNED,
        version: String = "1.5.0",
        store: RatingRecordStoring = MemoryRecord(),
        clock: () -> Instant = { now },
    ) = RatingPrompter(mode, version, store, scope, clock) { UTC }

    @Test
    fun recordingAnAskUsesUpTheVersionsTurn() = runTest {
        val store = MemoryRecord()
        var clock = now
        val prompter = prompter(this, store = store, clock = { clock })
        val events = completions(30, overDays = 10)
        assertTrue(prompter.shouldAsk(events))

        prompter.recordAsked()
        assertEquals(RatingPrompt.Record("1.5.0", lastAskedAt = now), store.record)
        assertFalse(prompter.shouldAsk(events))

        // The next version reads the same record, and waits out the gap.
        val next = prompter(this, version = "1.6.0", store = store, clock = { clock })
        assertFalse(next.shouldAsk(events))
        clock = now.plus(days(121))
        assertTrue(next.shouldAsk(events + completions(5, overDays = 5)))
    }

    // MARK: After a takeover

    /** Runs the prompter's request to its end, on the test's virtual clock. */
    private fun TestScope.settle(prompter: RatingPrompter) {
        advanceUntilIdle()
        assertFalse(prompter.isWaiting, "the request never finished")
    }

    @Test
    fun aFinishedTakeoverAsksAMomentLaterAndOnlyOnce() = runTest {
        val store = MemoryRecord()
        val prompter = prompter(this, store = store)
        val events = completions(30, overDays = 10)
        var asked = 0

        prompter.takeoverFinished(events, after = Duration.ZERO) { asked += 1; true }
        // Never in the same breath as the takeover closing.
        assertEquals(0, asked)
        assertNull(store.record.lastAskedVersion)
        settle(prompter)
        assertEquals(1, asked)
        assertEquals("1.5.0", store.record.lastAskedVersion)

        prompter.takeoverFinished(events, after = Duration.ZERO) { asked += 1; true }
        settle(prompter)
        assertEquals(1, asked)
    }

    @Test
    fun nothingIsAskedBeforeItIsEarned() = runTest {
        val prompter = prompter(this)
        var asked = 0
        prompter.takeoverFinished(completions(5, overDays = 5), after = Duration.ZERO) {
            asked += 1
            true
        }
        settle(prompter)
        assertEquals(0, asked)
    }

    /**
     * Another reminder came up during the pause, or the app left the
     * foreground: nothing is asked, and the version keeps its turn.
     */
    @Test
    fun anInterruptionCallsItOffWithoutSpendingTheTurn() = runTest {
        val store = MemoryRecord()
        val prompter = prompter(this, store = store)
        val events = completions(30, overDays = 10)
        var asked = 0
        var interrupted = true

        prompter.takeoverFinished(events, Duration.ZERO, { interrupted }) { asked += 1; true }
        settle(prompter)
        assertEquals(0, asked)
        assertNull(store.record.lastAskedVersion)

        interrupted = false
        prompter.takeoverFinished(events, Duration.ZERO, { interrupted }) { asked += 1; true }
        settle(prompter)
        assertEquals(1, asked)
    }

    /**
     * The shell could not put the question on screen: not recorded, so the
     * next finished takeover tries again.
     */
    @Test
    fun aRequestThatCouldNotBeMadeIsNotRecorded() = runTest {
        val store = MemoryRecord()
        val prompter = prompter(this, store = store)
        val events = completions(30, overDays = 10)
        var attempts = 0

        prompter.takeoverFinished(events, after = Duration.ZERO) { attempts += 1; false }
        settle(prompter)
        assertEquals(1, attempts)
        assertNull(store.record.lastAskedVersion)

        prompter.takeoverFinished(events, after = Duration.ZERO) { attempts += 1; true }
        settle(prompter)
        assertEquals(2, attempts)
        assertEquals("1.5.0", store.record.lastAskedVersion)
    }

    @Test
    fun twoTakeoversInARowAskOnce() = runTest {
        val prompter = prompter(this, mode = RatingPrompter.Mode.ALWAYS)
        val pause = Duration.ofMillis(20)
        var asked = 0
        prompter.takeoverFinished(emptyList(), after = pause) { asked += 1; true }
        prompter.takeoverFinished(emptyList(), after = pause) { asked += 1; true }
        settle(prompter)
        assertEquals(1, asked)
    }

    // MARK: Modes

    @Test
    fun offNeverAsksAndAlwaysAlwaysDoes() = runTest {
        val off = prompter(this, mode = RatingPrompter.Mode.OFF)
        assertFalse(off.shouldAsk(completions(30, overDays = 10)))

        val always = prompter(this, mode = RatingPrompter.Mode.ALWAYS)
        assertTrue(always.shouldAsk(emptyList()))
        always.recordAsked()
        assertTrue(always.shouldAsk(emptyList()))
    }

    @Test
    fun onlyAStoreBuildAsksUnlessTheOverrideSaysOtherwise() {
        assertEquals(
            RatingPrompter.Mode.WHEN_EARNED,
            RatingPrompter.mode(isStoreBuild = true, override = null),
        )
        assertEquals(
            RatingPrompter.Mode.OFF, RatingPrompter.mode(isStoreBuild = false, override = null),
        )
        assertEquals(
            RatingPrompter.Mode.OFF, RatingPrompter.mode(isStoreBuild = true, override = "off"),
        )
        assertEquals(
            RatingPrompter.Mode.ALWAYS,
            RatingPrompter.mode(isStoreBuild = false, override = " Always "),
        )
        assertEquals(
            RatingPrompter.Mode.OFF, RatingPrompter.mode(isStoreBuild = false, override = "yes"),
        )
    }
}
