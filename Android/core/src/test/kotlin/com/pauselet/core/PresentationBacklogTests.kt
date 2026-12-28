package com.pauselet.core

import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/**
 * What happens to reminders that queued up behind a critical takeover nobody
 * acknowledged.
 *
 * The scenario: "Tilt Back" takes over the screen and the user falls asleep in
 * front of it, or leaves the desk for the afternoon. The engine keeps ticking,
 * so every reminder that falls due in those hours fires into the presenter and
 * queues behind the occupied screen. Pressing Done hours later must not replay
 * that backlog as a chain of consecutive takeovers: only what is genuinely
 * current still deserves the screen.
 */
class PresentationBacklogTests {
    private val now = epoch(1_800_000_000)

    private fun makeReminder(title: String) = Reminder(
        title = title, schedule = Schedule.Interval(30), priority = Priority.CRITICAL,
        createdAt = now,
    )

    // MARK: The pruning policy

    /**
     * A reminder that queued moments before the acknowledgment is genuinely
     * current: after sleep several criticals routinely fire on the same tick,
     * and the second must still be shown once the first is dealt with.
     */
    @Test
    fun freshlyQueuedReminderIsStillShown() {
        val queued = makeReminder("Stretch")
        val acknowledged = makeReminder("Tilt Back")

        assertTrue(
            ReminderEngine.shouldPresentQueued(
                reminderId = queued.id, queuedAt = now.minusSeconds(30),
                acknowledgedId = acknowledged.id, now = now,
            ),
        )
    }

    /**
     * The complaint this policy exists for: an entry that waited hours behind
     * an unacknowledged takeover has had its moment pass, and must not be
     * delivered as the "next" one.
     */
    @Test
    fun staleQueuedReminderIsDropped() {
        val queued = makeReminder("Stretch")
        val acknowledged = makeReminder("Tilt Back")

        assertFalse(
            ReminderEngine.shouldPresentQueued(
                reminderId = queued.id, queuedAt = now.minus(hours(3)),
                acknowledgedId = acknowledged.id, now = now,
            ),
        )
    }

    /**
     * The boundary matches `absorbBacklogFromDowntime`: exactly at the grace
     * cutoff counts as stale, strictly inside it counts as current.
     */
    @Test
    fun graceBoundary() {
        val queued = makeReminder("Stretch")
        val acknowledged = makeReminder("Tilt Back")
        val cutoff = now.minus(ReminderEngine.downtimeGrace)

        assertFalse(
            ReminderEngine.shouldPresentQueued(
                reminderId = queued.id, queuedAt = cutoff,
                acknowledgedId = acknowledged.id, now = now,
            ),
            "An entry exactly at the cutoff is stale",
        )
        assertTrue(
            ReminderEngine.shouldPresentQueued(
                reminderId = queued.id, queuedAt = cutoff.plusSeconds(1),
                acknowledgedId = acknowledged.id, now = now,
            ),
            "An entry just inside the grace window is current",
        )
    }

    /**
     * While the takeover sat unacknowledged, the same interval reminder kept
     * falling due and queueing copies of itself. Saying "done" answers all of
     * them: even a copy queued seconds ago must not reappear over an
     * acknowledgment the user just gave.
     */
    @Test
    fun queuedDuplicateOfTheAcknowledgedReminderIsDroppedHoweverFresh() {
        val tilt = makeReminder("Tilt Back")

        assertFalse(
            ReminderEngine.shouldPresentQueued(
                reminderId = tilt.id, queuedAt = now.minusSeconds(10),
                acknowledgedId = tilt.id, now = now,
            ),
        )
    }

    /**
     * The full night-asleep shape: hours of re-fires of the on-screen
     * reminder, a stale different reminder from mid-afternoon, and one other
     * reminder that fired just before the user woke up. Done must surface only
     * the last of these.
     */
    @Test
    fun hoursOfBacklogCollapseToTheOneCurrentReminder() {
        val tilt = makeReminder("Tilt Back")
        val stretch = makeReminder("Stretch")
        val meds = makeReminder("Evening Meds")

        // (reminder, how long ago it queued)
        val queue: List<Pair<Reminder, Duration>> = listOf(
            tilt to hours(3),
            stretch to hours(2),
            tilt to hours(1),
            tilt to seconds(40), // fresh, but the user just answered this reminder
            meds to seconds(60), // fresh and unanswered: still deserves the screen
        )

        val surviving = queue.filter { (reminder, age) ->
            ReminderEngine.shouldPresentQueued(
                reminderId = reminder.id, queuedAt = now.minus(age),
                acknowledgedId = tilt.id, now = now,
            )
        }

        assertEquals(listOf(meds.id), surviving.map { it.first.id })
    }

    // MARK: History

    /**
     * A dropped entry is recorded as missed, so the history tab still shows
     * what became of the fires that queued while nobody was watching.
     */
    @Test
    fun droppedPresentationsAreRecordedAsMissedAndPersisted() {
        val tilt = makeReminder("Tilt Back")
        val stretch = makeReminder("Stretch")
        val f = EngineFixture(listOf(tilt, stretch), now = now)
        val savesBefore = f.store.saveCount

        f.engine.recordMissedPresentations(listOf(tilt, stretch))

        assertEquals(
            listOf(ReminderEvent.Outcome.MISSED, ReminderEvent.Outcome.MISSED),
            f.engine.events.map { it.outcome },
        )
        assertEquals(listOf(tilt.id, stretch.id), f.engine.events.map { it.reminderId })
        assertTrue(f.store.saveCount > savesBefore, "Missed events must survive a relaunch")
    }

    /**
     * The common case, when the queue was empty or everything in it was still
     * current, must not write to disk or touch history at all.
     */
    @Test
    fun recordingNothingIsANoOp() {
        val f = EngineFixture(now = now)
        val savesBefore = f.store.saveCount

        f.engine.recordMissedPresentations(emptyList())

        assertTrue(f.engine.events.isEmpty())
        assertEquals(savesBefore, f.store.saveCount)
    }
}
