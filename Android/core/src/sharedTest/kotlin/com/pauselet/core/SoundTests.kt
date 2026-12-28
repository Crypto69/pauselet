package com.pauselet.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The "None" row of the sound picker: a reminder that makes no sound at all
 * when it fires, whatever the tier and the master switch say.
 */
class SoundTests {
    private fun critical(isSilent: Boolean? = null) = Reminder(
        title = "Tilt back",
        schedule = Schedule.Interval(60),
        priority = Priority.CRITICAL,
        activityDurationSeconds = 300,
        isSilent = isSilent,
        warningMinutes = 5,
        createdAt = epoch(1_760_000_000),
    )

    private fun encode(reminder: Reminder): ByteArray =
        AppDataJson.encode(AppData(reminders = listOf(reminder)))

    @Test
    fun aReminderSoundsByDefault() {
        assertTrue(Settings().playsSound(critical()))
    }

    @Test
    fun silentReminderPlaysNothingEvenWithSoundsOn() {
        assertFalse(Settings(soundEnabled = true).playsSound(critical(isSilent = true)))
    }

    @Test
    fun soundsOffIsStillOff() {
        assertFalse(Settings(soundEnabled = false).playsSound(critical()))
        assertFalse(Settings(soundEnabled = false).playsSound(critical(isSilent = true)))
    }

    /**
     * The tier rule is unchanged: Subtle and Normal never sound, and a silent
     * reminder of a sounding tier is the only new way to be quiet.
     */
    @Test
    fun tierRuleIsUntouched() {
        val r = critical()
        assertFalse(Settings().playsSound(r.copy(priority = Priority.NORMAL)))
        val important = r.copy(priority = Priority.IMPORTANT)
        assertTrue(Settings().playsSound(important))
        assertFalse(Settings().playsSound(important.copy(isSilent = true)))
    }

    /**
     * The warning has its own rule and its own quiet switch; silencing the
     * takeover must not silence the heads-up before it, nor the reverse.
     */
    @Test
    fun silentDoesNotSilenceTheWarning() {
        assertTrue(Takeover.warningPlaysSound(critical(isSilent = true), Settings()))
        assertTrue(Settings().playsSound(critical().copy(warningIsSilent = true)))
    }

    @Test
    fun silentPersistsAndTheDefaultIsNotWritten() {
        val sounding = encode(critical())
        assertFalse(
            "isSilent" in sounding.toString(Charsets.UTF_8),
            "the default encodes exactly as before the option existed",
        )
        assertNull(AppDataJson.decode(sounding).reminders.single().isSilent)

        val silent = encode(critical(isSilent = true))
        assertEquals(true, AppDataJson.decode(silent).reminders.single().isSilent)
    }

    /**
     * A silent reminder keeps no sound name: the picker's None row replaces
     * the chosen sound rather than sitting beside it.
     */
    @Test
    fun silentReminderCarriesNoSoundName() {
        val r = critical(isSilent = true)
        assertNull(r.soundName)
        assertFalse("soundName" in encode(r).toString(Charsets.UTF_8))
    }
}
