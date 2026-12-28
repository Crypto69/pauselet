package com.pauselet.pauselet.delivery

import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.Scheduler
import com.pauselet.core.Settings
import com.pauselet.core.projectedFires
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The next Critical fires, kept where they can be read after a restart but
 * before the phone's first unlock. Until then `data.json` is still encrypted,
 * and a pressure-relief alarm must not wait for someone to notice that the
 * phone restarted overnight.
 *
 * That storage is not protected by the user's PIN, so only times and the sound
 * go in: no titles, no messages.
 */
data class BootSnapshot(val fires: List<Fire>) {
    data class Fire(
        val reminderId: UUID,
        val fireDate: Instant,
        val stampDate: Instant,
        /** The bundled sound, or `null` for a silent reminder. */
        val sound: String?,
    )

    fun next(after: Instant): Fire? = fires.firstOrNull { it.fireDate > after }

    /** Everything due in the window that [from] opens and [to] closes. */
    fun due(from: Instant, to: Instant): List<Fire> =
        fires.filter { it.fireDate > from && it.fireDate <= to }

    fun encode(): String = fires.joinToString("\n") {
        listOf(it.reminderId, it.fireDate.epochSecond, it.stampDate.epochSecond, it.sound.orEmpty())
            .joinToString("|")
    }

    companion object {
        /** A whole day of a reminder every 20 minutes. */
        private const val FIRES_PER_REMINDER = 72
        private const val MAX_FIRES = 500

        fun build(
            reminders: List<Reminder>, settings: Settings, now: Instant, zone: ZoneId,
        ): BootSnapshot {
            val alarms = reminders.filter { it.isEnabled && it.priority == Priority.CRITICAL }
            // Shared out evenly, so frequent reminders never crowd out a daily one.
            val share = (MAX_FIRES / maxOf(1, alarms.size)).coerceIn(1, FIRES_PER_REMINDER)
            return BootSnapshot(
                alarms.flatMap { reminder ->
                    val sound = Sounds.critical(reminder)
                    Scheduler.projectedFires(reminder, now, share, settings, zone)
                        .map { Fire(reminder.id, it.fireDate, it.stampDate, sound) }
                }.sortedBy { it.fireDate },
            )
        }

        /** Lines that cannot be read are skipped: half a snapshot beats none. */
        fun decode(text: String): BootSnapshot = BootSnapshot(
            text.lineSequence().mapNotNull { line ->
                val parts = line.split("|")
                if (parts.size != 4) return@mapNotNull null
                runCatching {
                    Fire(
                        reminderId = UUID.fromString(parts[0]),
                        fireDate = Instant.ofEpochSecond(parts[1].toLong()),
                        stampDate = Instant.ofEpochSecond(parts[2].toLong()),
                        sound = parts[3].ifEmpty { null },
                    )
                }.getOrNull()
            }.toList(),
        )
    }
}
