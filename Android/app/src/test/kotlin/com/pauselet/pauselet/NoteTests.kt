package com.pauselet.pauselet

import com.pauselet.core.Exercise
import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.Settings
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.delivery.Channel
import com.pauselet.pauselet.delivery.ChannelSound
import com.pauselet.pauselet.delivery.Note
import com.pauselet.pauselet.delivery.Note.Button
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** What each notification says, sounds like and offers. */
class NoteTests {
    private val soundsOff = Settings(soundEnabled = false)
    private val important = reminder(Priority.IMPORTANT)
    private val takeoverAt = march(9, 5, 45)

    private fun warning(
        reminder: Reminder = critical(), settings: Settings = Settings(),
    ) = Note.warning(reminder, takeoverAt, settings, UTC)

    private fun sound(reminder: Reminder, settings: Settings = Settings()) =
        Note.channel(reminder, settings).sound

    // MARK: Channels

    @Test
    fun `each tier has its own channel, and only Subtle stays out of the way`() {
        val kinds = Priority.entries.map { Note.channel(reminder(it), Settings()).kind }
        assertEquals(
            listOf(
                Channel.Kind.SUBTLE, Channel.Kind.NORMAL, Channel.Kind.IMPORTANT,
                Channel.Kind.CRITICAL,
            ),
            kinds,
        )
        assertEquals(
            listOf(Channel.Kind.SUBTLE),
            Channel.Kind.entries.filter { !Channel(it, ChannelSound.None).isIntrusive },
        )
    }

    @Test
    fun `only Critical plays on the alarm volume`() {
        assertEquals(
            listOf(Channel.Kind.CRITICAL),
            Channel.Kind.entries.filter { Channel(it, ChannelSound.None).usesAlarmVolume },
        )
    }

    /** Android never lets a channel's sound change, so another sound needs another channel. */
    @Test
    fun `every sound gets a channel of its own`() {
        val sounds = listOf(
            ChannelSound.None, ChannelSound.SystemDefault,
            ChannelSound.Bundled("Glass"), ChannelSound.Bundled("Pulse"),
        )
        val channels = sounds.map { Channel(Channel.Kind.IMPORTANT, it) }
        assertEquals(4, channels.map { it.id }.toSet().size)
        assertEquals(4, channels.map { it.title }.toSet().size)
    }

    // MARK: Sound

    @Test
    fun `Subtle and Normal are silent even with a sound chosen`() {
        for (priority in listOf(Priority.SUBTLE, Priority.NORMAL)) {
            val channel = Note.channel(reminder(priority).copy(soundName = "Glass"), Settings())
            assertEquals(ChannelSound.None, channel.sound, "$priority")
            assertFalse(channel.vibrates, "$priority")
        }
    }

    @Test
    fun `Important plays its sound, or the phone's own`() {
        assertEquals(ChannelSound.SystemDefault, sound(important))
        assertEquals(ChannelSound.Bundled("Glass"), sound(important.copy(soundName = "Glass")))
        // "Funk" comes from a data file written on a Mac.
        assertEquals(ChannelSound.SystemDefault, sound(important.copy(soundName = "Funk")))
    }

    @Test
    fun `Critical plays its sound, or the alarm default`() {
        assertEquals(ChannelSound.Bundled("Submarine"), sound(critical()))
        assertEquals(ChannelSound.Bundled("Pulse"), sound(critical().copy(soundName = "Pulse")))
        assertEquals(ChannelSound.Bundled("Submarine"), sound(critical().copy(soundName = "Funk")))
    }

    @Test
    fun `sound None is silent and does not buzz`() {
        for (reminder in listOf(important, critical())) {
            val channel = Note.channel(
                reminder.copy(isSilent = true, soundName = "Glass"), Settings(),
            )
            assertEquals(ChannelSound.None, channel.sound)
            assertFalse(channel.vibrates)
        }
    }

    /** An alarm has to reach someone who is not looking, so the switch does not cover it. */
    @Test
    fun `the master switch silences Important but not a Critical alarm`() {
        assertEquals(ChannelSound.None, sound(important, soundsOff))
        assertEquals(ChannelSound.Bundled("Submarine"), sound(critical(), soundsOff))
    }

    @Test
    fun `a waiting copy keeps the reminder's place but makes no sound`() {
        val ringing = Note.ringing(critical(), Settings())
        val waiting = Note.waiting(critical().copy(id = ringing.reminderId!!))
        assertEquals(ringing.tag, waiting.tag)
        assertEquals(Channel(Channel.Kind.CRITICAL, ChannelSound.None), waiting.channel)
        assertTrue(ringing.opensTakeover && waiting.opensTakeover)
    }

    // MARK: Buttons

    @Test
    fun `a reminder below Critical offers Done and Snooze`() {
        val note = Note.reminder(important.copy(dismissal = TakeoverDismissal.LOCKED), Settings())
        assertEquals(listOf(Button.DONE, Button.SNOOZE), note.buttons)
        assertFalse(note.opensTakeover)
    }

    @Test
    fun `a takeover's notification offers only the exits its lock does`() {
        val expected = mapOf(
            null to listOf(Button.DONE, Button.SNOOZE),
            TakeoverDismissal.ANYTIME to listOf(Button.DONE, Button.SNOOZE),
            TakeoverDismissal.SNOOZE_ONLY to listOf(Button.SNOOZE),
            TakeoverDismissal.LOCKED to emptyList(),
        )
        for ((lock, buttons) in expected) {
            val held = critical(dismissal = lock)
            assertEquals(buttons, Note.ringing(held, Settings()).buttons, "$lock, ringing")
            assertEquals(buttons, Note.waiting(held).buttons, "$lock, waiting")
        }
    }

    @Test
    fun `without a countdown there is no lock`() {
        for (countdown in listOf(null, 0)) {
            val free = critical(dismissal = TakeoverDismissal.LOCKED, countdown = countdown)
            assertEquals(
                listOf(Button.DONE, Button.SNOOZE), Note.ringing(free, Settings()).buttons,
            )
        }
    }

    // MARK: Text

    @Test
    fun `the title and message are the reminder's own`() {
        val note = Note.reminder(important.copy(message = "A whole glass."), Settings())
        assertEquals("Drink water", note.title)
        assertEquals("A whole glass.", note.body)
        assertEquals("", Note.reminder(important, Settings()).body)
    }

    @Test
    fun `an exercise reminder without a message says what is waiting`() {
        val stretches = critical().copy(
            exercises = listOf(Exercise(name = "Reach", sets = 3), Exercise(name = "Twist")),
        )
        assertEquals("2 exercises · 4 sets", Note.ringing(stretches, Settings()).body)
        assertEquals(
            "Slowly.", Note.ringing(stretches.copy(message = "Slowly."), Settings()).body,
        )
    }

    // MARK: Warnings

    @Test
    fun `a warning names the reminder and the time, and only clears itself`() {
        val reminder = critical("Screen break", TakeoverDismissal.LOCKED)
        val note = warning(reminder)
        assertEquals("Coming up: Screen break", note.title)
        assertEquals("Takes over your screen at 05:45.", note.body)
        assertEquals(listOf(Button.GOT_IT), note.buttons)
        assertEquals(takeoverAt, note.expiresAt)
        assertFalse(note.opensTakeover)
        assertNotEquals(Note.reminderTag(reminder.id), note.tag)
    }

    @Test
    fun `a warning has a sound of its own, not the takeover's`() {
        val loud = critical().copy(soundName = "Pulse")
        assertEquals(
            Channel(Channel.Kind.WARNING, ChannelSound.SystemDefault), warning(loud).channel,
        )
        assertEquals(
            ChannelSound.Bundled("Glass"),
            warning(loud.copy(warningSoundName = "Glass")).channel.sound,
        )
    }

    @Test
    fun `a warning is silenced by its own setting and by the master switch`() {
        val quiet = critical().copy(warningIsSilent = true, warningSoundName = "Glass")
        assertEquals(ChannelSound.None, warning(quiet).channel.sound)
        assertEquals(ChannelSound.Bundled("Submarine"), sound(quiet))
        assertEquals(ChannelSound.None, warning(settings = soundsOff).channel.sound)
    }

    // MARK: Previews

    @Test
    fun `a preview looks the same but cannot be traced to the reminder`() {
        val real = Note.reminder(important, Settings())
        val preview = Note.preview(important, Settings())
        assertEquals(
            listOf(real.title, real.body, real.channel, real.buttons),
            listOf(preview.title, preview.body, preview.channel, preview.buttons),
        )
        assertNull(preview.reminderId)
        assertFalse(important.id.toString() in preview.tag)
    }
}
