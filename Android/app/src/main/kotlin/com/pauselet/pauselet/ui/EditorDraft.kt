package com.pauselet.pauselet.ui

import com.pauselet.core.EditorCatalog
import com.pauselet.core.Exercise
import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.Schedule
import com.pauselet.core.Scheduler
import com.pauselet.core.Settings
import com.pauselet.core.Takeover
import com.pauselet.core.TakeoverDismissal
import java.io.Serializable

enum class ReminderType(val title: String) { STANDARD("Standard"), EXERCISE("Exercise") }

enum class ScheduleKind(val title: String) {
    INTERVAL("Repeating"), DAILY("Daily"), WEEKLY("Weekly")
}

/** A time of day, in minutes since midnight. */
@JvmInline
value class TimeOfDay(val minutes: Int) : Serializable {
    val hour: Int get() = minutes / 60
    val minute: Int get() = minutes % 60

    companion object {
        fun of(hour: Int, minute: Int) = TimeOfDay(hour * 60 + minute)
    }
}

/**
 * Everything the reminder editor holds while it is open, and the rules for
 * turning it into a reminder. Every control has a sensible value from the
 * start, so switching between kinds of schedule never lands on an empty one.
 *
 * `Serializable` so Android can keep a half-finished reminder while the user
 * is away copying their physiotherapist's text from another app.
 */
data class EditorDraft(
    val type: ReminderType = ReminderType.STANDARD,
    val title: String = "",
    val message: String = "",
    val symbolName: String = "bell",
    val priority: Priority = Priority.NORMAL,
    val scheduleKind: ScheduleKind = ScheduleKind.INTERVAL,
    val intervalMinutes: Int = 30,
    /**
     * Repeating on a grid pinned to the clock rather than from the last fire.
     * [timeMinutes] is the grid's start.
     */
    val hasStartTime: Boolean = false,
    val timeMinutes: Int = 9 * 60,
    val hasEndTime: Boolean = false,
    val endTimeMinutes: Int = 17 * 60,
    val dayInterval: Int = 1,
    val weekdays: Set<Int> = setOf(2, 3, 4, 5, 6),
    val soundName: String? = null,
    val isSilent: Boolean = false,
    val usesCustomDisplaySeconds: Boolean = false,
    val displaySeconds: Int = 8,
    val hasActivityDuration: Boolean = false,
    val activityMinutes: Int = 5,
    val autoFinish: Boolean = false,
    val dismissal: TakeoverDismissal = TakeoverDismissal.ANYTIME,
    val hasWarning: Boolean = false,
    val warningMinutes: Int = 5,
    val warningPlaysSound: Boolean = true,
    val warningSoundName: String? = null,
    val exercises: List<Exercise> = emptyList(),
    val restBetweenExercisesSeconds: Int = 0,
) : Serializable {

    /**
     * The tier the reminder will actually have. The Exercise type imposes
     * Critical on top of the user's choice without overwriting it, so
     * switching to Exercise and back leaves the picked tier alone.
     */
    val effectivePriority: Priority
        get() = if (type == ReminderType.EXERCISE) Priority.CRITICAL else priority

    /**
     * A timed interval's end must come after its start: the grid does not run
     * past midnight.
     */
    val endIsBeforeStart: Boolean
        get() = scheduleKind == ScheduleKind.INTERVAL && hasStartTime && hasEndTime &&
            endTimeMinutes <= timeMinutes

    val isValid: Boolean
        get() = when {
            title.isBlank() -> false
            scheduleKind == ScheduleKind.WEEKLY && weekdays.isEmpty() -> false
            scheduleKind == ScheduleKind.INTERVAL && hasStartTime && weekdays.isEmpty() -> false
            endIsBeforeStart -> false
            type == ReminderType.EXERCISE ->
                exercises.isNotEmpty() && exercises.all { it.isValid }
            else -> true
        }

    val schedule: Schedule
        get() {
            val time = TimeOfDay(timeMinutes)
            val end = TimeOfDay(endTimeMinutes)
            return when (scheduleKind) {
                ScheduleKind.INTERVAL -> if (hasStartTime) {
                    Schedule.TimedInterval(
                        minutes = maxOf(1, intervalMinutes),
                        startHour = time.hour, startMinute = time.minute,
                        endHour = if (hasEndTime) end.hour else null,
                        endMinute = if (hasEndTime) end.minute else null,
                        weekdays = weekdays,
                    )
                } else {
                    Schedule.Interval(maxOf(1, intervalMinutes))
                }
                ScheduleKind.DAILY ->
                    Schedule.DailyAt(time.hour, time.minute, maxOf(1, dayInterval))
                ScheduleKind.WEEKLY -> Schedule.WeeklyAt(time.hour, time.minute, weekdays)
            }
        }

    /**
     * A daily or weekly time inside quiet hours is skipped every time it comes
     * round; better said here than discovered from a silent history.
     */
    fun quietHoursWarning(settings: Settings): String? {
        val schedule = schedule
        return when (schedule) {
            is Schedule.Interval -> null
            is Schedule.TimedInterval ->
                Scheduler.timedIntervalQuietHoursWarning(schedule, effectivePriority, settings)
            is Schedule.DailyAt, is Schedule.WeeklyAt -> {
                val time = TimeOfDay(timeMinutes)
                val isSilenced = Scheduler.wallClockTimeIsSilenced(
                    time.hour, time.minute, effectivePriority, settings,
                )
                if (isSilenced) {
                    "Falls inside quiet hours (${settings.quietHours.windowText}), " +
                        "so it will be skipped."
                } else {
                    null
                }
            }
        }
    }

    val warningOutlastsInterval: Boolean
        get() = Takeover.warningOutlastsInterval(warningMinutes, schedule)

    /** Choosing a type, with what the Exercise type needs to make sense. */
    fun withType(type: ReminderType): EditorDraft {
        if (type != ReminderType.EXERCISE) return copy(type = type)
        return copy(
            type = type,
            // The shape of a row is the explanation, so never show an empty
            // list; and a reminder about exercise should not keep the
            // placeholder bell.
            exercises = exercises.ifEmpty { listOf(Exercise(name = "")) },
            symbolName = if (symbolName == "bell") "dumbbell.fill" else symbolName,
        )
    }

    /**
     * Importing is the alternative to typing, so the untouched placeholder row
     * is replaced rather than left above the imported ones.
     */
    fun withImported(imported: List<Exercise>): EditorDraft =
        copy(exercises = exercises.filter { it.name.isNotBlank() } + imported)

    /**
     * The reminder as configured, on top of [base]. A choice left at its
     * default, or one that cannot apply (a countdown on a tier that shows
     * none), is left off entirely, so an older build reads the file unchanged.
     */
    fun composed(base: Reminder?): Reminder {
        val isCritical = effectivePriority == Priority.CRITICAL
        val duration = if (isCritical && hasActivityDuration) activityMinutes * 60 else null
        val warning = if (isCritical && hasWarning) {
            warningMinutes.coerceIn(Takeover.warningMinutesRange)
        } else {
            null
        }
        val kept = if (type == ReminderType.EXERCISE) Exercise.normalized(exercises) else null
        return (base ?: Reminder(title = "", schedule = schedule)).copy(
            title = title.trim().ifEmpty { "Untitled reminder" },
            message = message.trim(),
            schedule = schedule,
            priority = effectivePriority,
            symbolName = symbolName,
            soundName = soundName,
            isSilent = true.takeIf { isSilent },
            displaySeconds = displaySeconds.takeIf { usesCustomDisplaySeconds },
            activityDurationSeconds = duration,
            autoFinish = true.takeIf { duration != null && autoFinish },
            dismissal = dismissal.takeIf {
                duration != null && it != TakeoverDismissal.ANYTIME
            },
            warningMinutes = warning,
            warningIsSilent = true.takeIf { warning != null && !warningPlaysSound },
            warningSoundName = warningSoundName.takeIf { warning != null && warningPlaysSound },
            exercises = kept,
            // A rest only exists between exercises.
            restBetweenExercisesSeconds = restBetweenExercisesSeconds
                .coerceAtMost(Exercise.restRange.last)
                .takeIf { it > 0 && (kept?.size ?: 0) > 1 },
        )
    }

    companion object {
        fun of(reminder: Reminder?): EditorDraft {
            if (reminder == null) return EditorDraft()
            val duration = reminder.activityDurationSeconds
            val draft = EditorDraft(
                type = if (reminder.isExercise) ReminderType.EXERCISE else ReminderType.STANDARD,
                title = reminder.title,
                message = reminder.message,
                symbolName = reminder.symbolName,
                priority = reminder.priority,
                intervalMinutes = 60,
                soundName = reminder.soundName,
                isSilent = reminder.isSilent == true,
                usesCustomDisplaySeconds = reminder.displaySeconds != null,
                displaySeconds = reminder.displaySeconds ?: 8,
                hasActivityDuration = duration != null,
                activityMinutes = maxOf(1, (duration ?: 300) / 60),
                autoFinish = reminder.autoFinish == true,
                dismissal = reminder.dismissal ?: TakeoverDismissal.ANYTIME,
                hasWarning = reminder.warningMinutes != null,
                warningMinutes = reminder.warningMinutes ?: 5,
                warningPlaysSound = reminder.warningIsSilent != true,
                warningSoundName = reminder.warningSoundName,
                exercises = reminder.exercises.orEmpty(),
                restBetweenExercisesSeconds = reminder.restBetweenExercisesSeconds ?: 0,
            )
            return when (val schedule = reminder.schedule) {
                is Schedule.Interval -> draft.copy(intervalMinutes = schedule.minutes)
                is Schedule.TimedInterval -> {
                    val endHour = schedule.endHour
                    val endMinute = schedule.endMinute
                    val hasEnd = endHour != null && endMinute != null
                    draft.copy(
                        intervalMinutes = schedule.minutes,
                        hasStartTime = true,
                        timeMinutes = schedule.startHour * 60 + schedule.startMinute,
                        hasEndTime = hasEnd,
                        endTimeMinutes = if (hasEnd) {
                            endHour * 60 + endMinute
                        } else {
                            draft.endTimeMinutes
                        },
                        weekdays = schedule.weekdays.toSet(),
                    )
                }
                is Schedule.DailyAt -> draft.copy(
                    scheduleKind = ScheduleKind.DAILY,
                    timeMinutes = schedule.hour * 60 + schedule.minute,
                    dayInterval = schedule.dayInterval,
                )
                is Schedule.WeeklyAt -> draft.copy(
                    scheduleKind = ScheduleKind.WEEKLY,
                    timeMinutes = schedule.hour * 60 + schedule.minute,
                    weekdays = schedule.weekdays.toSet(),
                )
            }
        }

        /**
         * The picker's icons: the ones every platform offers, plus the
         * reminder's own if it came from elsewhere, so that saving an edit
         * never quietly drops it.
         */
        fun symbols(current: String): List<String> =
            if (current in EditorCatalog.symbols) {
                EditorCatalog.symbols
            } else {
                EditorCatalog.symbols + current
            }
    }
}
