package com.pauselet.pauselet.delivery

import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.Settings
import com.pauselet.core.Takeover
import com.pauselet.core.TakeoverDismissal
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** What a notification channel sounds like. */
sealed interface ChannelSound {
    data object None : ChannelSound

    /** Whatever the phone's own notification sound is. */
    data object SystemDefault : ChannelSound
    data class Bundled(val name: String) : ChannelSound

    companion object {
        fun of(playsSound: Boolean, name: String?): ChannelSound = when {
            !playsSound -> None
            name == null -> SystemDefault
            else -> Bundled(name)
        }
    }
}

/**
 * One notification channel. Android fixes a channel's sound when it is created
 * and never lets the app change it again, so every pair of kind and sound is a
 * channel of its own, created the first time something uses it.
 */
data class Channel(val kind: Kind, val sound: ChannelSound) {
    enum class Kind(val title: String, val description: String) {
        SUBTLE("Subtle", "Quiet reminders that go straight to the notification list."),
        NORMAL("Normal", "Reminders that appear at the top of the screen without a sound."),
        IMPORTANT("Important", "Reminders with a sound that stay until you deal with them."),
        CRITICAL("Critical", "Reminders that ring at the alarm volume and take over the screen."),
        WARNING("Advance warnings", "A heads-up shortly before a Critical reminder."),
    }

    val id: String
        get() = kind.name.lowercase() + "." + when (sound) {
            ChannelSound.None -> "silent"
            ChannelSound.SystemDefault -> "default"
            is ChannelSound.Bundled -> sound.name.lowercase()
        }

    /** As the phone's own notification settings list it. */
    val title: String
        get() = when (kind) {
            Kind.SUBTLE, Kind.NORMAL -> kind.title
            else -> kind.title + when (sound) {
                ChannelSound.None -> " (no sound)"
                ChannelSound.SystemDefault -> ""
                is ChannelSound.Bundled -> " (${sound.name})"
            }
        }

    /** Whether it may appear over what the user is doing. */
    val isIntrusive: Boolean get() = kind != Kind.SUBTLE

    /**
     * Whether it plays on the alarm volume, which Silent does not touch and
     * Do Not Disturb lets through unless the user has said otherwise.
     */
    val usesAlarmVolume: Boolean get() = kind == Kind.CRITICAL

    /** "None" means none: a silent reminder does not buzz either. */
    val vibrates: Boolean get() = sound != ChannelSound.None
}

/**
 * Everything that goes into one notification, decided without touching
 * Android so the rules can be tested. `Notifier` turns it into a real one.
 */
data class Note(
    val tag: String,
    val kind: Kind,
    val channel: Channel,
    val title: String,
    val body: String,
    /** `null` for a preview, whose buttons must never touch the real reminder. */
    val reminderId: UUID?,
    val buttons: List<Button>,
    /** For a warning: when it has said its piece and clears itself. */
    val expiresAt: Instant? = null,
) {
    enum class Kind {
        /** A subtle, normal or important reminder. */
        REMINDER,

        /** A Critical reminder ringing now: loops its sound and opens the takeover. */
        RINGING,

        /**
         * A Critical reminder still waiting for an answer, without the ringing:
         * the user left the takeover, or it rang for [RING_LIMIT_MINUTES].
         */
        WAITING,
        WARNING,
        PREVIEW,
    }

    enum class Button(val title: String) {
        DONE("Done"),
        SNOOZE("Snooze"),

        /** Only clears the warning. */
        GOT_IT("Got it"),
    }

    val opensTakeover: Boolean get() = kind == Kind.RINGING || kind == Kind.WAITING

    companion object {
        /** After this long the ringing stops and the notification stays. */
        const val RING_LIMIT_MINUTES = 10L

        fun reminderTag(id: UUID) = "reminder-$id"
        fun warningTag(id: UUID) = "warning-$id"

        /** Shown before the phone's first unlock, when nothing can be read. */
        const val BOOT_TAG = "before-unlock"

        /** A fired reminder of any tier below Critical. */
        fun reminder(reminder: Reminder, settings: Settings): Note = Note(
            tag = reminderTag(reminder.id),
            kind = Kind.REMINDER,
            channel = channel(reminder, settings),
            title = reminder.title,
            body = body(reminder),
            reminderId = reminder.id,
            buttons = listOf(Button.DONE, Button.SNOOZE),
        )

        fun ringing(reminder: Reminder, settings: Settings): Note = Note(
            tag = reminderTag(reminder.id),
            kind = Kind.RINGING,
            channel = channel(reminder, settings),
            title = reminder.title,
            body = body(reminder),
            reminderId = reminder.id,
            buttons = buttons(Takeover.dismissal(reminder)),
        )

        /** The silent copy of an unanswered takeover. */
        fun waiting(reminder: Reminder): Note = Note(
            tag = reminderTag(reminder.id),
            kind = Kind.WAITING,
            channel = Channel(Channel.Kind.CRITICAL, ChannelSound.None),
            title = reminder.title,
            body = body(reminder),
            reminderId = reminder.id,
            buttons = buttons(Takeover.dismissal(reminder)),
        )

        fun warning(
            reminder: Reminder, takeoverAt: Instant, settings: Settings, zone: ZoneId,
        ): Note = Note(
            tag = warningTag(reminder.id),
            kind = Kind.WARNING,
            channel = Channel(
                Channel.Kind.WARNING,
                // Its own sound (the default chime unless one was chosen), not
                // the reminder's, which belongs to the takeover.
                ChannelSound.of(
                    Takeover.warningPlaysSound(reminder, settings),
                    Sounds.bundledName(reminder.warningSoundName),
                ),
            ),
            title = Takeover.warningTitle(reminder),
            body = Takeover.warningMessage(takeoverAt, zone),
            reminderId = reminder.id,
            buttons = listOf(Button.GOT_IT),
            expiresAt = takeoverAt,
        )

        /** A one-off preview from the editor. */
        fun preview(reminder: Reminder, settings: Settings): Note =
            reminder(reminder, settings).copy(
                tag = "preview-${UUID.randomUUID()}", kind = Kind.PREVIEW, reminderId = null,
            )

        /**
         * Only the exits the takeover itself offers while its timer runs. A
         * tap on the notification always opens the takeover.
         */
        fun buttons(dismissal: TakeoverDismissal): List<Button> = when (dismissal) {
            TakeoverDismissal.ANYTIME -> listOf(Button.DONE, Button.SNOOZE)
            TakeoverDismissal.SNOOZE_ONLY -> listOf(Button.SNOOZE)
            TakeoverDismissal.LOCKED -> emptyList()
        }

        fun channel(reminder: Reminder, settings: Settings): Channel = when (reminder.priority) {
            Priority.SUBTLE -> Channel(Channel.Kind.SUBTLE, ChannelSound.None)
            Priority.NORMAL -> Channel(Channel.Kind.NORMAL, ChannelSound.None)
            // Asked of the reminder, not its tier: one set to None is silent.
            Priority.IMPORTANT -> Channel(
                Channel.Kind.IMPORTANT,
                ChannelSound.of(
                    settings.playsSound(reminder), Sounds.bundledName(reminder.soundName),
                ),
            )
            Priority.CRITICAL -> Channel(
                Channel.Kind.CRITICAL,
                Sounds.critical(reminder)?.let { ChannelSound.Bundled(it) }
                    ?: ChannelSound.None,
            )
        }

        /**
         * With no message of its own, an exercise reminder at least says what
         * is waiting.
         */
        fun body(reminder: Reminder): String =
            reminder.message.ifEmpty { reminder.exerciseSummary.orEmpty() }
    }
}
