package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * One projected future delivery of a reminder.
 *
 * [fireDate] is when the reminder reaches the user. [stampDate] is what
 * `lastFiredAt` is stamped with when that fire is honoured: the wall-clock
 * slot for daily/weekly schedules, the delivery time otherwise.
 */
data class ProjectedFire(val fireDate: Instant, val stampDate: Instant)

/**
 * The next [limit] times [reminder] will actually reach the user.
 *
 * It is nothing more than [Scheduler.nextStep] applied repeatedly, the same
 * step `tick()` applies once, so the projection cannot hold an opinion the
 * live engine does not share. Skipped slots are consumed but not returned;
 * they are not deliveries.
 */
fun Scheduler.projectedFires(
    reminder: Reminder, now: Instant, limit: Int, settings: Settings, zone: ZoneId,
): List<ProjectedFire> {
    if (!reminder.isEnabled || limit <= 0) return emptyList()
    var sim = reminder
    var cursor = now
    val fires = mutableListOf<ProjectedFire>()
    // Bounded so a schedule that can never deliver (every slot inside quiet
    // hours, say) terminates instead of spinning.
    var iterations = 0
    while (fires.size < limit && iterations < limit * 16 + 64) {
        iterations += 1
        val step = nextStep(sim, cursor, settings, zone) ?: break
        sim = step.applyTo(sim)
        cursor = step.fireDate
        if (step.outcome == Scheduler.FireStep.Outcome.DELIVER) {
            fires += ProjectedFire(step.fireDate, step.stampDate)
        }
    }
    return fires
}

/**
 * An advance warning of a Critical takeover: shown at [warnAt], saying the
 * screen will be taken over at [takeoverAt].
 */
data class ReminderWarning(val warnAt: Instant, val takeoverAt: Instant)

/**
 * The next [limit] advance warnings of [reminder]'s takeovers, judged from
 * [now].
 *
 * Built on the same [Scheduler.nextStep] walk as [projectedFires], so a
 * warning can only ever announce a takeover the engine will actually deliver.
 * A takeover gets no warning when:
 * - it is a snooze coming back (the user just chose when);
 * - the warning moment falls inside a pause, or inside quiet hours that the
 *   takeover itself respects;
 * - the warning moment is not after the previous fire, which happens when the
 *   lead is as long as the interval.
 *
 * A warning whose moment has passed is still returned while its takeover is
 * ahead, so an app that starts inside the window can still warn.
 */
fun Scheduler.projectedWarnings(
    reminder: Reminder, now: Instant, limit: Int, settings: Settings, zone: ZoneId,
): List<ReminderWarning> {
    val minutes = reminder.warningMinutes ?: return emptyList()
    if (!reminder.isEnabled || reminder.priority != Priority.CRITICAL ||
        minutes <= 0 || limit <= 0
    ) {
        return emptyList()
    }
    val lead = Duration.ofMinutes(minutes.toLong())
    var sim = reminder
    var cursor = now
    val warnings = mutableListOf<ReminderWarning>()
    var iterations = 0
    while (warnings.size < limit && iterations < limit * 16 + 64) {
        iterations += 1
        val wasSnoozed = sim.snoozedUntil != null
        val previous = sim.anchor
        val step = nextStep(sim, cursor, settings, zone) ?: break
        sim = step.applyTo(sim)
        cursor = step.fireDate
        if (step.outcome != Scheduler.FireStep.Outcome.DELIVER || wasSnoozed ||
            step.fireDate <= now
        ) {
            continue
        }
        val warnAt = step.fireDate.minus(lead)
        if (warnAt <= previous || isPaused(settings, warnAt) ||
            isSuppressedByQuietHours(Priority.CRITICAL, settings, warnAt, zone)
        ) {
            continue
        }
        warnings += ReminderWarning(warnAt, step.fireDate)
    }
    return warnings
}

/** The rules of the Critical takeover: its warning, its countdown and its lock. */
object Takeover {
    /**
     * The warning lead an editor accepts: one minute up to a day. Long enough
     * for any heads-up, short enough that a typo cannot set one weeks ahead.
     */
    val warningMinutesRange = 1..1440

    /**
     * Whether a warning of [minutes] would have to come before the previous
     * takeover of a repeating [schedule], so none would ever be shown.
     */
    fun warningOutlastsInterval(minutes: Int, schedule: Schedule): Boolean = when (schedule) {
        is Schedule.Interval -> minutes >= schedule.minutes
        is Schedule.TimedInterval -> minutes >= schedule.minutes
        is Schedule.DailyAt, is Schedule.WeeklyAt -> false
    }

    /**
     * Whether a reminder's advance warning chimes: sounds are on (the warning
     * follows the Important tier's rule) and the reminder has not asked for a
     * quiet one. The takeover's own sound is separate and unaffected.
     */
    fun warningPlaysSound(reminder: Reminder, settings: Settings): Boolean =
        settings.playsSound(Priority.IMPORTANT) && reminder.warningIsSilent != true

    /** The chime a warning plays when it plays one and none was chosen. */
    const val DEFAULT_WARNING_SOUND = "Glass"

    /** The sound [reminder]'s warning plays, by name. */
    fun warningSound(reminder: Reminder): String =
        reminder.warningSoundName ?: DEFAULT_WARNING_SOUND

    /**
     * Whether [reminder]'s takeover closes itself when its countdown ends.
     * Asked of the reminder rather than read from the field so a value without
     * a countdown (a hand-edited file) can never mean "close at once".
     */
    fun finishesAutomatically(reminder: Reminder): Boolean =
        reminder.autoFinish == true && (reminder.activityDurationSeconds ?: 0) > 0

    /**
     * How long the finished state stays on screen before an automatic finish
     * closes the takeover: long enough to see "complete" and hear the chime.
     */
    val autoFinishDelay: Duration = Duration.ofMillis(1500)

    /**
     * How firmly [reminder]'s takeover holds the screen: the level chosen, if
     * there is a countdown for it to run against; ANYTIME otherwise.
     */
    fun dismissal(reminder: Reminder): TakeoverDismissal =
        if ((reminder.activityDurationSeconds ?: 0) > 0) {
            reminder.dismissal ?: TakeoverDismissal.ANYTIME
        } else {
            TakeoverDismissal.ANYTIME
        }

    /** Whether Done is available with [remaining] seconds on the clock. */
    fun canFinish(dismissal: TakeoverDismissal, remaining: Int): Boolean =
        dismissal == TakeoverDismissal.ANYTIME || remaining <= 0

    /** Whether Snooze is available with [remaining] seconds on the clock. */
    fun canSnooze(dismissal: TakeoverDismissal, remaining: Int): Boolean =
        dismissal != TakeoverDismissal.LOCKED || remaining <= 0

    /** The warning's title, the same on every platform. */
    fun warningTitle(reminder: Reminder): String = "Coming up: ${reminder.title}"

    /**
     * The warning's text, naming the takeover's time rather than a countdown
     * so it stays true however long it sits on screen.
     */
    fun warningMessage(takeoverAt: Instant, zone: ZoneId): String {
        val time = takeoverAt.atZone(zone)
        return "Takes over your screen at ${Schedule.humanTime(time.hour, time.minute)}."
    }
}
