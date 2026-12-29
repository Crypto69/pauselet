package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Pure scheduling logic: given a reminder and "now", when should it next fire?
 *
 * Everything here is a function over explicit inputs so the behaviour can be
 * tested exhaustively without waiting on wall-clock time. The app layers
 * alarms and a foreground timer on top; they only ever ask these questions.
 *
 * The central concept is the *pending* fire: the moment the reminder is next
 * obliged to fire, computed purely from its own anchors (`lastFiredAt`,
 * `createdAt`) and never from "now". A pending date in the past means the
 * reminder is overdue and fires at the next tick. Computing due-ness this way
 * is what lets a daily 17:00 reminder actually fire when a tick lands at
 * 17:00:04; a "next future slot" formulation can only ever see tomorrow.
 */
object Scheduler {

    /**
     * The next date at which [reminder] should fire, or `null` if it never
     * will (disabled, or a weekly schedule with no weekdays selected).
     *
     * An overdue reminder answers [now]: it fires at the next tick.
     */
    fun nextFireDate(reminder: Reminder, now: Instant, zone: ZoneId): Instant? {
        if (!reminder.isEnabled) return null
        // A snooze is authoritative: it is the user saying "not before this
        // time", and also a promise that the reminder *will* come back. It
        // wins over the natural slot in both directions, and stays the answer
        // once elapsed, so a snooze whose moment passed between two ticks
        // fires late rather than silently evaporating.
        reminder.snoozedUntil?.let { return it }
        val pending = pendingFireDate(reminder, zone) ?: return null
        return maxOf(pending, now)
    }

    /**
     * The moment [reminder] is next obliged to fire, independent of "now".
     *
     * A date in the past means the reminder is overdue. Firing stamps
     * `lastFiredAt`, which moves the pending date forward; that stamp is the
     * only thing that consumes a slot, so a slot that passes while the device
     * is asleep is delivered late rather than silently skipped.
     */
    fun pendingFireDate(reminder: Reminder, zone: ZoneId): Instant? {
        if (!reminder.isEnabled) return null
        return reminder.snoozedUntil ?: nextScheduleSlot(reminder, zone)
    }

    /**
     * The first slot of [reminder]'s schedule strictly after its anchor,
     * ignoring any snooze. This is the schedule's own opinion of when it
     * fires next.
     */
    fun nextScheduleSlot(reminder: Reminder, zone: ZoneId): Instant? {
        val anchor = reminder.anchor
        return when (val schedule = reminder.schedule) {
            // Intervals run from the last fire; a brand new reminder starts
            // its first interval from when it was created, so a 20-minute
            // reminder added now fires in 20 minutes rather than immediately.
            is Schedule.Interval -> anchor.plus(schedule.duration)
            is Schedule.DailyAt -> firstDailySlot(
                anchor, schedule.hour, schedule.minute, maxOf(1, schedule.dayInterval), zone,
            )
            is Schedule.WeeklyAt -> firstWeeklySlot(
                anchor, schedule.hour, schedule.minute, schedule.weekdays, zone,
            )
            is Schedule.TimedInterval -> TimedGrid.of(schedule)?.firstSlot(anchor, zone)
        }
    }

    /**
     * The first daily-grid slot strictly after [anchor]. The grid is anchored
     * on the anchor's day, so "every 2 days" stays in phase.
     */
    internal fun firstDailySlot(
        anchor: Instant, hour: Int, minute: Int, dayInterval: Int, zone: ZoneId,
    ): Instant? {
        val anchorDay = CalendarMath.dayOf(anchor, zone)
        // Starting at step 0 catches an anchor-day slot that is still ahead of
        // the anchor itself (a reminder created in the morning for 17:00).
        // Bounded so a pathological input cannot spin forever; a slot always
        // exists within the first two grid days unless the time is invalid.
        var step = 0L
        val interval = dayInterval.toLong()
        repeat(MAX_DAILY_STEPS) {
            // A grid so sparse it runs off the calendar never fires again.
            val day = runCatching { anchorDay.plusDays(step) }.getOrNull() ?: return null
            val slot = CalendarMath.slotAt(day, hour, minute, zone)
            if (slot != null && slot > anchor) return slot
            step += interval
        }
        return null
    }

    private const val MAX_DAILY_STEPS = 400

    /** The first selected-weekday slot strictly after [anchor]. */
    internal fun firstWeeklySlot(
        anchor: Instant, hour: Int, minute: Int, weekdays: Set<Int>, zone: ZoneId,
    ): Instant? {
        if (weekdays.isEmpty()) return null
        val anchorDay = CalendarMath.dayOf(anchor, zone)
        // The anchor day plus the next 7, so every weekday is covered even if
        // the anchor day's own slot has already passed.
        for (offset in 0L..7L) {
            val day = anchorDay.plusDays(offset)
            if (CalendarMath.weekday(day) !in weekdays) continue
            val slot = CalendarMath.slotAt(day, hour, minute, zone) ?: continue
            if (slot > anchor) return slot
        }
        return null
    }

    /**
     * For a wall-clock schedule, the most recent slot that has already
     * passed: after the anchor, at or before [now]. `null` for interval
     * schedules and when no slot has elapsed.
     *
     * This is what the engine stamps into `lastFiredAt` when a wall-clock
     * reminder fires. Stamping the slot rather than the tick time keeps an
     * "every 2 days" grid in phase, and collapsing to the *latest* elapsed
     * slot turns a week of missed slots into a single catch-up fire.
     */
    fun latestElapsedSlot(reminder: Reminder, now: Instant, zone: ZoneId): Instant? {
        val anchor = reminder.anchor
        return when (val schedule = reminder.schedule) {
            is Schedule.Interval -> null

            is Schedule.DailyAt -> {
                val interval = maxOf(1, schedule.dayInterval)
                val anchorDay = CalendarMath.dayOf(anchor, zone)
                val days = CalendarMath.daysBetween(anchorDay, CalendarMath.dayOf(now, zone))
                if (days < 0) return null
                // Jump straight to the last grid day at or before today, then
                // walk back a step at a time.
                var step = (days / interval) * interval
                while (step >= 0) {
                    val slot = CalendarMath.slotAt(
                        anchorDay.plusDays(step.toLong()), schedule.hour, schedule.minute, zone,
                    )
                    if (slot != null && slot <= now) return slot.takeIf { it > anchor }
                    step -= interval
                }
                null
            }

            is Schedule.WeeklyAt -> {
                val today = CalendarMath.dayOf(now, zone)
                // The most recent selected slot is within the last 7 days if
                // one exists at all.
                for (offset in 0L..7L) {
                    val day = today.minusDays(offset)
                    if (CalendarMath.weekday(day) !in schedule.weekdays) continue
                    val slot = CalendarMath.slotAt(day, schedule.hour, schedule.minute, zone)
                        ?: continue
                    if (slot <= now) return slot.takeIf { it > anchor }
                }
                null
            }

            is Schedule.TimedInterval ->
                TimedGrid.of(schedule)?.latestSlot(now, zone)?.takeIf { it > anchor }
        }
    }

    // MARK: Timed-interval grid

    /**
     * The slots of a [Schedule.TimedInterval], as minutes past midnight on
     * each selected weekday: `start`, `start + step`, … up to `last`.
     *
     * Slots are wall-clock times materialised through the zone, so a clock
     * change moves none of them. Walking a day's slots starts from an
     * arithmetic guess, so a one-minute grid costs a few iterations, not a
     * thousand.
     */
    internal class TimedGrid private constructor(
        val step: Int, val start: Int, val last: Int, val weekdays: Set<Int>,
    ) {
        private fun slot(minuteOfDay: Int, day: LocalDate, zone: ZoneId): Instant? =
            CalendarMath.slotAt(day, minuteOfDay / 60, minuteOfDay % 60, zone)

        /** The first slot strictly after [anchor]. */
        fun firstSlot(anchor: Instant, zone: ZoneId): Instant? {
            val anchorDay = CalendarMath.dayOf(anchor, zone)
            for (offset in 0L..7L) {
                val day = anchorDay.plusDays(offset)
                if (CalendarMath.weekday(day) !in weekdays) continue
                var m = start
                if (offset == 0L) {
                    // Jump to the slot at or just before the anchor; the loop
                    // then steps past it.
                    val elapsed = CalendarMath.minuteOfDay(anchor, zone) - start
                    if (elapsed > 0) m = start + (elapsed / step) * step
                }
                while (m <= last) {
                    val slot = slot(m, day, zone)
                    if (slot != null && slot > anchor) return slot
                    m += step
                }
            }
            return null
        }

        /** The latest slot at or before [now], on any selected day in the last week. */
        fun latestSlot(now: Instant, zone: ZoneId): Instant? {
            val today = CalendarMath.dayOf(now, zone)
            for (offset in 0L..7L) {
                val day = today.minusDays(offset)
                if (CalendarMath.weekday(day) !in weekdays) continue
                var m = last
                if (offset == 0L) {
                    val elapsed = CalendarMath.minuteOfDay(now, zone) - start
                    if (elapsed < 0) continue
                    m = minOf(last, start + (elapsed / step + 1) * step)
                }
                while (m >= start) {
                    val slot = slot(m, day, zone)
                    if (slot != null && slot <= now) return slot
                    m -= step
                }
            }
            return null
        }

        companion object {
            private const val LAST_MINUTE_OF_DAY = 24 * 60 - 1

            /** `null` when the schedule has no days or its window holds no slots. */
            fun of(schedule: Schedule): TimedGrid? {
                if (schedule !is Schedule.TimedInterval || schedule.weekdays.isEmpty()) return null
                // A step past a day gives the same single daily slot, and
                // keeps the arithmetic clear of overflow.
                val step = schedule.minutes.coerceIn(1, 24 * 60)
                val start = schedule.startHour * 60 + schedule.startMinute
                val end = if (schedule.endHour != null && schedule.endMinute != null) {
                    minOf(schedule.endHour * 60 + schedule.endMinute, LAST_MINUTE_OF_DAY)
                } else {
                    LAST_MINUTE_OF_DAY
                }
                if (end < start) return null
                return TimedGrid(step, start, start + ((end - start) / step) * step, schedule.weekdays)
            }
        }
    }

    /**
     * How late a timed-interval slot may be delivered before it is recorded
     * as missed instead: half its interval, and never under a minute.
     *
     * A timed interval usually exists to stay in step with something else
     * ("five minutes before the break"), so a slot delivered most of an
     * interval late is wrong rather than merely late.
     */
    fun lateDeliveryLimit(timedIntervalMinutes: Int): Duration =
        Duration.ofSeconds(maxOf(60L, maxOf(1, timedIntervalMinutes) * 30L))

    /** How many of a day's slots quiet hours skip, out of how many there are. */
    data class SilencedSlots(val silenced: Int, val total: Int)

    /** For the editor's quiet-hours warning. */
    fun timedIntervalSilencedSlots(
        schedule: Schedule, priority: Priority, settings: Settings,
    ): SilencedSlots {
        val grid = TimedGrid.of(schedule) ?: return SilencedSlots(0, 0)
        var silenced = 0
        var total = 0
        for (m in grid.start..grid.last step grid.step) {
            total += 1
            if (wallClockTimeIsSilenced(m / 60, m % 60, priority, settings)) silenced += 1
        }
        return SilencedSlots(silenced, total)
    }

    /**
     * The editor's quiet-hours warning for a timed interval, or `null` when
     * quiet hours skip none of its times.
     */
    fun timedIntervalQuietHoursWarning(
        schedule: Schedule, priority: Priority, settings: Settings,
    ): String? {
        val slots = timedIntervalSilencedSlots(schedule, priority, settings)
        if (slots.silenced == 0) return null
        val window = settings.quietHours.windowText
        if (slots.silenced == slots.total) {
            return "Every time falls inside quiet hours ($window), so it will never fire."
        }
        return "${slots.silenced} of the ${slots.total} daily times fall inside " +
            "quiet hours ($window) and will be skipped."
    }

    // MARK: Re-anchoring after downtime

    /**
     * How far apart staggered catch-up fires are placed when several interval
     * reminders all came due during downtime: big enough that two takeovers
     * never land on top of each other, small enough that the whole backlog is
     * delivered within a few minutes of coming back.
     */
    val staggerStep: Duration = Duration.ofSeconds(90)

    /**
     * The anchor an interval reminder should carry after a stretch of downtime
     * ending at [resumeDate]: a pause being lifted, or a timed pause expiring.
     *
     * Each reminder keeps its *phase*, how far through its interval it had got
     * when the downtime began, so a set of reminders keeps its spacing instead
     * of collapsing onto one instant for good.
     *
     * A reminder whose interval fully elapsed during the downtime has no phase
     * left to preserve, so it is genuinely due; the caller stakes out a
     * distinct slot for each of those via [staggerOffset].
     *
     * @return the new `lastFiredAt`, or `null` to leave it untouched. Always
     *   `null` for a wall-clock schedule, which is anchored to the clock.
     */
    fun reanchorForDowntime(
        reminder: Reminder,
        downtimeStart: Instant,
        resumeDate: Instant,
        staggerOffset: Duration = Duration.ZERO,
    ): Instant? {
        val schedule = reminder.schedule as? Schedule.Interval ?: return null
        val anchor = reminder.anchor
        // An anchor already past the resume point belongs to a fire that
        // happened after the downtime; it is current, so leave it alone.
        if (anchor >= resumeDate) return null

        val due = anchor.plus(schedule.duration)
        if (due > downtimeStart) {
            // Still mid-interval when the downtime began: shift the anchor
            // forward by the length of the downtime, so the countdown resumes
            // where it left off. An anchor set *inside* the downtime (a
            // reminder added or re-enabled while paused) has only been idle
            // since it was set, so that is where its downtime starts.
            val idleSince = maxOf(downtimeStart, anchor)
            val elapsed = Duration.between(idleSince, resumeDate)
            if (elapsed <= Duration.ZERO) return null
            return anchor.plus(elapsed)
        }

        // Fully overdue: no phase survives. Restart the interval from the
        // resume, offset so this reminder gets a slot of its own.
        return resumeDate.plus(staggerOffset)
    }

    /**
     * Applies [reanchorForDowntime] across a whole set of reminders,
     * allocating a distinct stagger slot to each one that went fully overdue,
     * ordered by when they were *originally* due.
     *
     * @return the new anchor for each reminder that needs one, keyed by ID.
     */
    fun reanchorAllForDowntime(
        reminders: List<Reminder>,
        downtimeStart: Instant,
        resumeDate: Instant,
        includeReminder: (Reminder) -> Boolean = { true },
    ): Map<UUID, Instant> {
        val included = reminders.filter(includeReminder)
        val overdue = included
            .mapNotNull { reminder ->
                val schedule = reminder.schedule as? Schedule.Interval ?: return@mapNotNull null
                if (reminder.anchor >= resumeDate) return@mapNotNull null
                val due = reminder.anchor.plus(schedule.duration)
                if (due <= downtimeStart) reminder.id to due else null
            }
            .sortedWith(compareBy({ it.second }, { it.first.toString() }))
        val slot = overdue.withIndex().associate { (index, item) -> item.first to index.toLong() }

        return buildMap {
            for (reminder in included) {
                val offset = staggerStep.multipliedBy(slot[reminder.id] ?: 0)
                reanchorForDowntime(reminder, downtimeStart, resumeDate, offset)
                    ?.let { put(reminder.id, it) }
            }
        }
    }

    // MARK: The advance step

    /**
     * The engine's next action on a reminder: the one decision that
     * [ReminderEngine.tick] applies when its moment arrives and that
     * [projectedFires] applies over and over to look ahead.
     *
     * Keeping this a single pure function is what stops the live engine and
     * the alarms scheduled ahead of it from disagreeing about when a reminder
     * reaches the user or what it is stamped with.
     */
    data class FireStep(
        /** When the engine acts: delivers the reminder, or notices the skip. */
        val fireDate: Instant,
        /**
         * What `lastFiredAt` becomes: the wall-clock slot the fire honours, or
         * the delivery moment for interval and snoozed fires.
         */
        val stampDate: Instant,
        val outcome: Outcome,
    ) {
        enum class Outcome {
            /** The reminder reaches the user at `fireDate`. */
            DELIVER,

            /**
             * A wall-clock slot that passed inside quiet hours is consumed
             * unheard and recorded as missed: "daily at 23:00" must not arrive
             * at 07:00.
             */
            SKIP,
        }

        /** Writes the step into [reminder], exactly as the engine does. */
        fun applyTo(reminder: Reminder): Reminder =
            reminder.copy(lastFiredAt = stampDate, snoozedUntil = null)
    }

    /**
     * The next thing the engine will do with [reminder] at or after [now], or
     * `null` if nothing will ever happen (disabled, paused indefinitely, a
     * weekly schedule with no days).
     *
     * The rules, in order:
     * - An indefinite pause schedules nothing. A timed pause schedules nothing
     *   before it ends, and re-anchors interval reminders to its end.
     * - A snooze is authoritative and fires exactly once, at its moment.
     * - A fire that falls due inside quiet hours waits for the window to end.
     *   Interval and snoozed fires are then delivered ("it has been an hour
     *   since water" is still true at 07:00); a wall-clock slot is judged *at
     *   the slot*: one that passed inside the window is skipped, one that
     *   passed outside it is delivered late, stamped with the slot.
     * - Overdue wall-clock slots collapse to the latest elapsed one, so a week
     *   away becomes a single catch-up rather than a cascade.
     */
    fun nextStep(reminder: Reminder, now: Instant, settings: Settings, zone: ZoneId): FireStep? {
        if (!reminder.isEnabled) return null
        val pausedUntil = settings.pausedUntil
        if (pausedUntil == null && settings.isPaused) return null

        var sim = reminder
        var cursor = now
        if (pausedUntil != null && pausedUntil > now) {
            cursor = pausedUntil
            // Re-anchor exactly as the engine will when the pause expires. The
            // downtime began when the pause did, not at the moment of asking:
            // projecting from `now` would make the answer drift later as the
            // pause wore on. There is no stagger slot here; the engine assigns
            // those when the pause actually lifts.
            reanchorForDowntime(sim, minOf(now, settings.pausedAt ?: now), pausedUntil)
                ?.let { sim = sim.copy(lastFiredAt = it) }
        }

        val pending = pendingFireDate(sim, zone) ?: return null
        val due = maxOf(pending, cursor)
        val fireAt = deliveryMoment(due, sim.priority, settings, zone) ?: return null

        if (!sim.schedule.isWallClock) return FireStep(fireAt, fireAt, FireStep.Outcome.DELIVER)

        if (sim.snoozedUntil != null) {
            // A snoozed wall-clock fire is still the slot's fire: stamping the
            // delivery moment would move the anchor onto another day when the
            // snooze crosses midnight and drag an "every N days" grid out of
            // phase.
            val slot = latestElapsedSlot(sim, fireAt, zone) ?: sim.lastFiredAt ?: fireAt
            return FireStep(fireAt, slot, FireStep.Outcome.DELIVER)
        }

        val slot = latestElapsedSlot(sim, fireAt, zone) ?: fireAt
        var skipped = isSuppressedByQuietHours(sim.priority, settings, slot, zone)
        val schedule = sim.schedule
        if (schedule is Schedule.TimedInterval &&
            Duration.between(slot, fireAt) > lateDeliveryLimit(schedule.minutes)
        ) {
            // Missed by too much to still be useful; see `lateDeliveryLimit`.
            skipped = true
        }
        return FireStep(
            fireAt, slot, if (skipped) FireStep.Outcome.SKIP else FireStep.Outcome.DELIVER,
        )
    }

    /**
     * When a fire that falls due at [due] is actually acted on: [due] itself,
     * or, if quiet hours cover it, the moment the window ends. `null` only
     * when the window's end cannot be computed.
     */
    fun deliveryMoment(
        due: Instant, priority: Priority, settings: Settings, zone: ZoneId,
    ): Instant? {
        if (!isSuppressedByQuietHours(priority, settings, due, zone)) return due
        return settings.quietHours.nextEnd(due, zone)
    }

    /** Whether [reminder] is due to fire at [now], pause and quiet hours included. */
    fun isDue(reminder: Reminder, now: Instant, settings: Settings, zone: ZoneId): Boolean {
        val step = nextStep(reminder, now, settings, zone) ?: return false
        return step.fireDate <= now
    }

    /** True when the master pause is active. A timed pause expires on its own. */
    fun isPaused(settings: Settings, now: Instant): Boolean =
        settings.pausedUntil?.let { now < it } ?: settings.isPaused

    /** True when quiet hours should suppress a reminder of this priority. */
    fun isSuppressedByQuietHours(
        priority: Priority, settings: Settings, now: Instant, zone: ZoneId,
    ): Boolean {
        val quiet = settings.quietHours
        if (!quiet.contains(now, zone)) return false
        return !(quiet.allowsCritical && priority == Priority.CRITICAL)
    }

    /**
     * Whether a daily or weekly reminder at this time of day would be skipped
     * by quiet hours every time it came round.
     */
    fun wallClockTimeIsSilenced(
        hour: Int, minute: Int, priority: Priority, settings: Settings,
    ): Boolean {
        val quiet = settings.quietHours
        if (!quiet.covers(hour, minute)) return false
        return !(quiet.allowsCritical && priority == Priority.CRITICAL)
    }

    /** A reminder and the moment it is next due. */
    data class Upcoming(val reminder: Reminder, val date: Instant)

    /**
     * The soonest upcoming reminder across [reminders]. Ties break toward the
     * higher priority.
     */
    fun nextUpcoming(reminders: List<Reminder>, now: Instant, zone: ZoneId): Upcoming? =
        soonest(reminders) { nextFireDate(it, now, zone) }

    /** The earliest [date] over [reminders]; the first of the highest priority on a tie. */
    internal fun soonest(reminders: List<Reminder>, date: (Reminder) -> Instant?): Upcoming? {
        var best: Upcoming? = null
        for (reminder in reminders) {
            val candidate = Upcoming(reminder, date(reminder) ?: continue)
            val current = best
            if (current == null || candidate.date < current.date ||
                (candidate.date == current.date && reminder.priority > current.reminder.priority)
            ) {
                best = candidate
            }
        }
        return best
    }

    /** Human-readable countdown such as "4 min" or "2h 10m". */
    fun countdownText(now: Instant, date: Instant): String {
        val remaining = Duration.between(now, date)
        if (remaining <= Duration.ZERO) return "now"
        val seconds = remaining.seconds + if (remaining.nano > 0) 1 else 0
        val totalMinutes = seconds / 60
        if (totalMinutes < 1) return "<1 min"
        if (totalMinutes < 60) return "$totalMinutes min"
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (minutes == 0L) "${hours}h" else "${hours}h ${minutes}m"
    }
}

/** The length of an interval schedule, at least a minute. */
internal val Schedule.Interval.duration: Duration
    get() = Duration.ofMinutes(maxOf(1, minutes).toLong())
