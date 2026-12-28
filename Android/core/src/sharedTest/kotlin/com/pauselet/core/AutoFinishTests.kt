package com.pauselet.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** A takeover that closes itself when its countdown ends. */
class AutoFinishTests {
    private fun critical(countdown: Int? = 300, autoFinish: Boolean? = null) = Reminder(
        title = "Tilt back",
        schedule = Schedule.Interval(60),
        priority = Priority.CRITICAL,
        activityDurationSeconds = countdown,
        autoFinish = autoFinish,
        createdAt = epoch(1_760_000_000),
    )

    private fun encode(reminder: Reminder): ByteArray =
        AppDataJson.encode(AppData(reminders = listOf(reminder)))

    @Test
    fun waitsForDoneByDefault() {
        assertFalse(Takeover.finishesAutomatically(critical()))
    }

    @Test
    fun finishesItselfWhenAskedAndThereIsACountdown() {
        assertTrue(Takeover.finishesAutomatically(critical(autoFinish = true)))
    }

    /**
     * Without a countdown there is no zero to reach; a hand-edited file must
     * not produce a takeover that closes at once.
     */
    @Test
    fun neverWithoutACountdown() {
        assertFalse(Takeover.finishesAutomatically(critical(countdown = null, autoFinish = true)))
        assertFalse(Takeover.finishesAutomatically(critical(countdown = 0, autoFinish = true)))
    }

    @Test
    fun persistsAndTheDefaultIsNotWritten() {
        val waiting = encode(critical())
        assertFalse(
            "autoFinish" in waiting.toString(Charsets.UTF_8),
            "the default encodes exactly as before the option existed",
        )
        assertNull(AppDataJson.decode(waiting).reminders.single().autoFinish)

        val automatic = encode(critical(autoFinish = true))
        assertEquals(true, AppDataJson.decode(automatic).reminders.single().autoFinish)
    }

    @Test
    fun theFinishedStateIsShownBeforeTheScreenGoes() {
        assertTrue(Takeover.autoFinishDelay >= seconds(1))
        assertTrue(Takeover.autoFinishDelay <= seconds(3))
    }
}
