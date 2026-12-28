package com.pauselet.pauselet.delivery

import com.pauselet.core.ReminderEngine
import java.time.Instant
import java.util.UUID

/** A notification of ours that is on screen or in the shade right now. */
data class ShownNote(val tag: String, val kind: Note.Kind, val reminderId: UUID?)

/**
 * What [com.pauselet.pauselet.AppModel] asks of Android. An interface so every
 * delivery rule can be tested on a desktop JVM with a recording stand-in.
 */
interface Platform {
    /** Whether the display is on, so that something in the app could be seen. */
    val isDisplayOn: Boolean

    fun post(note: Note)
    fun cancel(tag: String)
    fun shown(): List<ShownNote>

    /** Replaces every armed wake-up with those of [plan]. */
    fun arm(plan: WakePlan)

    /** Arms the end of a ring, or with `null` calls it off. */
    fun armRingLimit(reminderId: UUID, at: Instant?)

    /** Brings the takeover screen up over whatever is showing. */
    fun openTakeover()

    fun play(sound: String, route: SoundRoute)

    fun saveBootSnapshot(snapshot: BootSnapshot)

    /** The fires delivered before the first unlock, handed over once. */
    fun takeBootDeliveries(): List<ReminderEngine.ExternalFire>

    /** `ReminderEngine.shownWarnings`, kept across the process being ended. */
    var shownWarnings: Map<UUID, Instant>
}
