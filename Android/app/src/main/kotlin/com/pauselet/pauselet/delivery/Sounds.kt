package com.pauselet.pauselet.delivery

import com.pauselet.core.Reminder

/** How in-app playback relates to the rest of the phone's audio. */
enum class SoundRoute {
    /** On the notification volume: a chime that may politely go unheard. */
    POLITE,

    /** On the media volume beside the coach's voice, whatever the ringer says. */
    COACH,

    /**
     * On the alarm volume, which Silent does not touch. For the critical tier,
     * whose whole promise is that it reaches the user.
     */
    PIERCING,
}

/**
 * The bundled sound set: the same four chimes the iPhone app ships, as
 * `res/raw/<name in lower case>.ogg`.
 */
object Sounds {
    /** Names offered in the reminder editor, and stored in the data file. */
    val available = listOf("Chime", "Glass", "Pulse", "Submarine")

    /** What a critical fire plays when the reminder names no bundled sound. */
    const val CRITICAL_DEFAULT = "Submarine"

    /** The chime when an activity countdown or an exercise finishes. */
    const val COUNTDOWN_COMPLETE = "Glass"

    /** The chime between two phases of a coached exercise. */
    const val PHASE = "Chime"

    /**
     * Resolves a stored sound name to a bundled one, or `null` when there is
     * no usable custom sound. Data files written on a Mac or a PC may carry
     * names from their own lists; anything unknown falls back to the tier's
     * default.
     */
    fun bundledName(raw: String?): String? = raw?.takeIf { it in available }

    /**
     * The sound a critical fire of [reminder] plays, on every critical
     * surface, or `null` for one set to None. Unlike an iPhone alarm, an
     * Android one really can be silent.
     *
     * The master "Play sounds" switch is not asked here: it covers what plays
     * inside the open app, while an alarm that has to reach someone who is not
     * looking always sounds, as on the iPhone.
     */
    fun critical(reminder: Reminder): String? =
        if (reminder.isSilent == true) null else bundledName(reminder.soundName) ?: CRITICAL_DEFAULT
}
