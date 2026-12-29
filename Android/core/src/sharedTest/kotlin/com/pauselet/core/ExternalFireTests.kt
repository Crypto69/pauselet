package com.pauselet.core

import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * `recordExternalFire`, the reconciliation entry point for fires the system
 * delivered while the engine could not run. It must produce the state a live
 * `tick()` would have, and it must be safe to call repeatedly with the same
 * facts.
 */
class ExternalFireTests {
    private val created = date(2026, 3, 10, 9, 0)

    private fun hourly(
        title: String, lastFiredAt: Instant? = null, snoozedUntil: Instant? = null,
    ) = Reminder(
        title = title, schedule = Schedule.Interval(60), lastFiredAt = lastFiredAt,
        snoozedUntil = snoozedUntil, createdAt = created,
    )

    private fun makeEngine(reminders: List<Reminder>, now: Instant) = ReminderEngine(
        InMemoryDataStore(AppData(reminders = reminders)), MutableDateProvider(now),
        presenter = null,
    ) { UTC }

    private val ReminderEngine.firedCount: Int
        get() = events.count { it.outcome == ReminderEvent.Outcome.FIRED }

    @Test
    fun stampsAnchorAndRecordsFiredEvent() {
        val reminder = hourly("Water")
        val engine = makeEngine(listOf(reminder), date(2026, 3, 10, 11, 0))

        val stamp = date(2026, 3, 10, 10, 0)
        engine.recordExternalFire(reminder.id, stamp)

        assertEquals(stamp, engine.reminder(reminder.id)?.lastFiredAt)
        assertEquals(1, engine.firedCount)
        assertEquals(stamp, engine.events.firstOrNull()?.date)
    }

    @Test
    fun repeatedReconciliationDoesNotDuplicate() {
        val reminder = hourly("Water")
        val engine = makeEngine(listOf(reminder), date(2026, 3, 10, 11, 0))

        val stamp = date(2026, 3, 10, 10, 0)
        engine.recordExternalFire(reminder.id, stamp)
        engine.recordExternalFire(reminder.id, stamp)
        engine.recordExternalFire(reminder.id, stamp)

        assertEquals(1, engine.firedCount)
    }

    @Test
    fun olderStampThanExistingAnchorIsIgnored() {
        val reminder = hourly("Water", lastFiredAt = date(2026, 3, 10, 11, 0))
        val engine = makeEngine(listOf(reminder), date(2026, 3, 10, 11, 30))

        engine.recordExternalFire(reminder.id, date(2026, 3, 10, 10, 0))

        assertEquals(
            date(2026, 3, 10, 11, 0), engine.reminder(reminder.id)?.lastFiredAt,
            "An anchor must never move backwards",
        )
        assertTrue(engine.events.isEmpty())
    }

    @Test
    fun elapsedSnoozeIsConsumedByTheFireThatHonouredIt() {
        val reminder = hourly("Tilt", snoozedUntil = date(2026, 3, 10, 9, 40))
        val engine = makeEngine(listOf(reminder), date(2026, 3, 10, 10, 0))

        engine.recordExternalFire(reminder.id, date(2026, 3, 10, 9, 40))

        val stored = engine.reminders.single()
        assertNull(stored.snoozedUntil)
        assertEquals(date(2026, 3, 10, 9, 40), stored.lastFiredAt)
    }

    @Test
    fun futureSnoozeSurvivesAnEarlierExternalFire() {
        // The user snoozed *after* the notification was delivered; the snooze
        // is a promise about the future and must not be consumed by the past
        // fire being reconciled.
        val reminder = hourly("Tilt", snoozedUntil = date(2026, 3, 10, 12, 0))
        val engine = makeEngine(listOf(reminder), date(2026, 3, 10, 10, 30))

        engine.recordExternalFire(reminder.id, date(2026, 3, 10, 10, 0))

        assertEquals(date(2026, 3, 10, 12, 0), engine.reminder(reminder.id)?.snoozedUntil)
    }

    /**
     * A snoozed daily reminder comes back stamped with its own slot, which is
     * on record already; the delivery still uses the snooze up.
     */
    @Test
    fun aSnoozedSlotDeliveredOutsideTheAppIsRecordedOnce() {
        val slot = date(2026, 3, 10, 17, 0)
        val reminder = hourly("Tablets", lastFiredAt = slot, snoozedUntil = date(2026, 3, 10, 17, 10))
            .copy(schedule = Schedule.DailyAt(17, 0, 1))
        val engine = makeEngine(listOf(reminder), date(2026, 3, 10, 17, 11))

        // The first delivery, reported again.
        engine.recordExternalFire(reminder.id, slot)
        assertEquals(date(2026, 3, 10, 17, 10), engine.reminder(reminder.id)?.snoozedUntil)

        repeat(2) { engine.recordExternalFire(reminder.id, slot, date(2026, 3, 10, 17, 10)) }
        assertEquals(null, engine.reminder(reminder.id)?.snoozedUntil)
        assertEquals(listOf(date(2026, 3, 10, 17, 10)), engine.events.map { it.date })
        assertTrue(engine.tick().isEmpty(), "Not shown a second time")
    }

    @Test
    fun unknownReminderIsANoOp() {
        val engine = makeEngine(emptyList(), date(2026, 3, 10, 10, 0))
        engine.recordExternalFire(UUID.randomUUID(), date(2026, 3, 10, 9, 0))
        assertTrue(engine.events.isEmpty())
    }

    @Test
    fun reconciledFireCountsTowardAdherence() {
        val reminder = hourly("Water")
        val engine = makeEngine(listOf(reminder), date(2026, 3, 10, 11, 0))

        engine.recordExternalFire(reminder.id, date(2026, 3, 10, 10, 0))
        engine.complete(reminder.id)

        assertEquals(1.0, engine.adherence(reminder.id, since = created))
    }
}
