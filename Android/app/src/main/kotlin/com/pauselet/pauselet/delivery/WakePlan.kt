package com.pauselet.pauselet.delivery

import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.Scheduler
import com.pauselet.core.Settings
import com.pauselet.core.projectedFires
import com.pauselet.core.projectedWarnings
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * When Android should next wake Pauselet, computed purely from engine state.
 *
 * An alarm carries no content: it only wakes the app, which then ticks the
 * engine, and the engine decides what is due. So the plan is a handful of
 * moments rather than one entry per reminder.
 */
data class WakePlan(
    /**
     * Critical and Important fires and advance warnings: armed as alarm
     * clocks, which battery saving never delays.
     */
    val urgent: List<Instant> = emptyList(),
    /**
     * Subtle and Normal fires: exact too, but a phone lying still in deep
     * sleep may hold them back a few minutes.
     */
    val gentle: List<Instant> = emptyList(),
) {
    companion object {
        /**
         * Each kind is armed two moments deep. The first wake re-arms
         * everything; the second is there in case the first one crashes.
         */
        const val DEPTH = 2

        /** Something already due is delivered promptly, but never in a tight loop. */
        private val shortestDelay: Duration = Duration.ofSeconds(2)

        fun build(
            reminders: List<Reminder>, settings: Settings, now: Instant, zone: ZoneId,
        ): WakePlan {
            fun fires(reminder: Reminder) =
                Scheduler.projectedFires(reminder, now, DEPTH, settings, zone).map { it.fireDate }

            val (urgent, gentle) = reminders.filter { it.isEnabled }
                .partition { it.priority >= Priority.IMPORTANT }
            val warnings = urgent.flatMap { reminder ->
                // One more than needed: a warning whose moment has passed is
                // still listed while its takeover is ahead, and waking for it
                // again would achieve nothing.
                Scheduler.projectedWarnings(reminder, now, DEPTH + 1, settings, zone)
                    .map { it.warnAt }.filter { it > now }
            }
            return WakePlan(
                urgent = moments(urgent.flatMap(::fires) + warnings, now),
                gentle = moments(gentle.flatMap(::fires), now),
            )
        }

        private fun moments(all: List<Instant>, now: Instant): List<Instant> =
            all.map { maxOf(it, now.plus(shortestDelay)) }.distinct().sorted().take(DEPTH)
    }
}
