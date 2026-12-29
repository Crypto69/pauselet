package com.pauselet.core

import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * How intrusive a reminder should be when it fires.
 *
 * The tiers exist so a user can distinguish "you must stop what you are doing
 * right now" from "a gentle nudge you may ignore". This is the core of the
 * app's accessibility story: pressure-relief reminders are medically important
 * and need to interrupt, while a water reminder should not.
 *
 * Declared in rank order, so the enum's own comparison is the tier comparison.
 */
enum class Priority(val rawValue: String, val displayName: String) {
    /** A quiet, self-dismissing hint. No sound. Used for frequent micro-nudges. */
    SUBTLE("subtle", "Subtle"),

    /** A standard notification that stays in the notification shade. */
    NORMAL("normal", "Normal"),

    /** A notification with sound that stays until it is dealt with. */
    IMPORTANT("important", "Important"),

    /** A full-screen takeover that rings until acknowledged. */
    CRITICAL("critical", "Critical");

    /** SF Symbol name used to represent the tier; each platform maps it. */
    val symbolName: String
        get() = when (this) {
            SUBTLE -> "circle.dotted"
            NORMAL -> "bell"
            IMPORTANT -> "bell.badge"
            CRITICAL -> "exclamationmark.triangle.fill"
        }

    companion object {
        fun fromRaw(raw: String): Priority? = entries.firstOrNull { it.rawValue == raw }
    }
}

/**
 * Describes when a reminder recurs. Weekdays use Apple `Calendar` numbering,
 * which is what the data file stores: 1 = Sunday ... 7 = Saturday.
 */
sealed interface Schedule {
    /** Fires every [minutes] minutes, measured from the last time it fired. */
    data class Interval(val minutes: Int) : Schedule

    /**
     * Fires at a fixed wall-clock time, every [dayInterval] days. 1 means
     * daily; 2 means every second day.
     */
    data class DailyAt(val hour: Int, val minute: Int, val dayInterval: Int) : Schedule

    /** Fires at a fixed wall-clock time on specific weekdays. */
    data class WeeklyAt(val hour: Int, val minute: Int, val weekdays: Set<Int>) : Schedule

    /**
     * Fires every [minutes] minutes on a grid pinned to the clock: at the
     * start time on each selected weekday, then every [minutes] after that, up
     * to and including the end time, or until midnight when there is no end.
     * Each selected day starts the grid again at its start time.
     *
     * Unlike [Interval], the grid does not move with the last fire, so it can
     * be kept in step with another app's schedule ("every 50 minutes from
     * 05:40" lands on 05:40, 06:30, 07:20 …). The end is either both set or
     * both `null`, and when set it is after the start.
     */
    data class TimedInterval(
        val minutes: Int,
        val startHour: Int,
        val startMinute: Int,
        val endHour: Int?,
        val endMinute: Int?,
        val weekdays: Set<Int>,
    ) : Schedule

    val summary: String
        get() = when (this) {
            is Interval -> "Every ${humanDuration(minutes)}"
            is DailyAt -> {
                val time = humanTime(hour, minute)
                if (dayInterval <= 1) "Daily at $time" else "Every $dayInterval days at $time"
            }
            is WeeklyAt -> "${weekdayNames(weekdays)} at ${humanTime(hour, minute)}"
            is TimedInterval -> {
                val every = "Every ${humanDuration(minutes)}"
                val start = humanTime(startHour, startMinute)
                val names = weekdayNames(weekdays)
                if (endHour != null && endMinute != null) {
                    "$every, $start–${humanTime(endHour, endMinute)}, $names"
                } else {
                    "$every from $start, $names"
                }
            }
        }

    /**
     * Whether this schedule fires at fixed wall-clock moments (daily, weekly,
     * timed interval) rather than a rolling interval. Wall-clock slots that
     * pass unheard inside quiet hours are skipped; interval reminders are
     * delivered once the window ends.
     */
    val isWallClock: Boolean get() = this !is Interval

    companion object {
        fun humanDuration(minutes: Int): String {
            if (minutes < 60) return "$minutes min"
            if (minutes % 60 == 0) {
                val hours = minutes / 60
                return if (hours == 1) "hour" else "$hours hours"
            }
            return "${minutes / 60}h ${minutes % 60}m"
        }

        /** "09:05", in digits everyone's data and tests agree on. */
        fun humanTime(hour: Int, minute: Int): String =
            hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')

        fun weekdayName(weekday: Int): String =
            listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").getOrNull(weekday - 1) ?: "?"

        private fun weekdayNames(weekdays: Set<Int>): String =
            weekdays.sorted().joinToString(", ") { weekdayName(it) }
    }
}

/**
 * How firmly a Critical takeover holds the screen while its countdown runs.
 * Only meaningful with a countdown: without one there is no moment at which
 * the takeover would unlock, so [Scheduler.dismissal] answers [ANYTIME]
 * whatever the field says.
 */
enum class TakeoverDismissal(val rawValue: String, val title: String) {
    /**
     * Done and Snooze whenever: how every takeover behaved before this
     * existed. The default, and never stored.
     */
    ANYTIME("anytime", "Any time"),

    /**
     * Done waits for the timer. Snooze stays available, so a phone call has
     * an exit and the reminder comes back.
     */
    SNOOZE_ONLY("snoozeOnly", "Only snoozed until the timer ends"),

    /** Neither until the timer ends. */
    LOCKED("locked", "Not until the timer ends");

    /**
     * What the level means, said under the editor's picker. The first two are
     * the same everywhere; the locked level ends with the platform's own way
     * out ([lockedExit]): a held key on a desktop, the Home gesture on a phone.
     */
    fun caption(lockedExit: String): String = when (this) {
        ANYTIME -> "Done and Snooze work at any time."
        SNOOZE_ONLY ->
            "Done waits for the timer. Snooze still works, and the reminder comes back."
        LOCKED -> "Done and Snooze both wait for the timer. $lockedExit"
    }

    companion object {
        /** `null` for `null` and for a level a newer build wrote. */
        fun fromRaw(raw: String?): TakeoverDismissal? = entries.firstOrNull { it.rawValue == raw }
    }
}

/** A single user-defined recurring reminder. */
data class Reminder(
    val id: UUID = UUID.randomUUID(),
    val title: String,
    /** Longer text shown in the notification body / takeover. */
    val message: String = "",
    val schedule: Schedule,
    val priority: Priority = Priority.NORMAL,
    val isEnabled: Boolean = true,
    /** SF Symbol shown alongside the reminder; mapped per platform. */
    val symbolName: String = "bell",
    /**
     * For reminders describing a timed activity (e.g. "tilt back for 5
     * minutes"), the takeover shows a countdown of this length. `null` means
     * no countdown.
     */
    val activityDurationSeconds: Int? = null,
    /**
     * Whether the takeover closes itself when that countdown reaches zero, as
     * if Done had been pressed. `null` means it waits for Done. Only
     * meaningful with a countdown, and never stored as `false`, so a reminder
     * left at the default encodes exactly as before.
     */
    val autoFinish: Boolean? = null,
    /**
     * How firmly the takeover holds the screen while that countdown runs.
     * `null` means [TakeoverDismissal.ANYTIME], which is never stored. Read
     * leniently: a level a newer build wrote is treated as unset rather than
     * failing the whole file.
     */
    val dismissal: TakeoverDismissal? = null,
    /** Optional sound played when the reminder fires. `null` uses the tier default. */
    val soundName: String? = null,
    /**
     * Whether the reminder makes no sound at all when it fires, whatever the
     * tier and the master switch say: the "None" row of the sound picker.
     * Covers the fire itself and the countdown's finishing chime; the voice
     * coach's cues are the coach's own setting. Never stored as `false`.
     */
    val isSilent: Boolean? = null,
    /**
     * How long a subtle card stays on screen, in seconds. `null` uses the
     * global setting. Only applies to the subtle tier.
     */
    val displaySeconds: Int? = null,
    /**
     * What music this reminder starts when it fires. Not used on Android,
     * but kept so a file moved between platforms loses nothing.
     */
    val music: MusicChoice = MusicChoice.None,
    /**
     * The exercise list for an "Exercise" reminder; `null` for an ordinary
     * reminder. Never stored empty by the editor, but an empty array read
     * from disk is kept as-is so the file re-encodes byte-identically.
     */
    val exercises: List<Exercise>? = null,
    /**
     * Seconds of rest between one exercise finishing and the next one
     * starting when the takeover runs the whole list in sequence. `null`
     * means none, and it is never stored as 0.
     */
    val restBetweenExercisesSeconds: Int? = null,
    /**
     * Minutes before a Critical takeover to show a warning, so it does not
     * land unannounced. `null` means no warning; never stored as 0.
     */
    val warningMinutes: Int? = null,
    /**
     * Whether that warning appears without its chime. `null` means it chimes
     * (when sounds are on). Never stored as `false`.
     */
    val warningIsSilent: Boolean? = null,
    /**
     * The sound that warning plays, from the same list as [soundName].
     * `null` is the default chime.
     */
    val warningSoundName: String? = null,
    /** When the reminder last fired. Drives interval scheduling. */
    val lastFiredAt: Instant? = null,
    /** When the reminder was last acknowledged (completed or dismissed). */
    val lastAcknowledgedAt: Instant? = null,
    /** When set, the reminder is snoozed and must not fire before this date. */
    val snoozedUntil: Instant? = null,
    val createdAt: Instant = Instant.now(),
) {
    /**
     * [edited] with this reminder's runtime state kept: what the engine
     * stamps, the enabled switch, and [createdAt]. An editor composes its
     * result from the copy it opened with; while it was open the engine may
     * have fired, snoozed or acknowledged the reminder, and saving must not
     * rewind that, or the reminder would fire again on the next tick.
     */
    fun applyingEdits(edited: Reminder): Reminder = edited.copy(
        id = id,
        isEnabled = isEnabled,
        lastFiredAt = lastFiredAt,
        lastAcknowledgedAt = lastAcknowledgedAt,
        snoozedUntil = snoozedUntil,
        createdAt = createdAt,
    )

    /** True when the reminder carries at least one exercise. */
    val isExercise: Boolean get() = !exercises.isNullOrEmpty()

    /** [Exercise.summary] of this reminder's list; `null` for an ordinary reminder. */
    val exerciseSummary: String? get() = exercises?.let { Exercise.summary(it) }

    /**
     * The list-row subtitle: the schedule, plus the exercise summary for an
     * exercise reminder ("Every 2 hours · 3 exercises · 9 sets"). One place
     * composes it so every platform's rows read the same.
     */
    val scheduleLine: String
        get() = exerciseSummary?.let { "${schedule.summary} · $it" } ?: schedule.summary

    /** The moment every slot is measured from: the last fire, or creation. */
    val anchor: Instant get() = lastFiredAt ?: createdAt
}

/** Records that a reminder fired and what the user did about it. */
data class ReminderEvent(
    val id: UUID = UUID.randomUUID(),
    val reminderId: UUID,
    val reminderTitle: String,
    val date: Instant = Instant.now(),
    val outcome: Outcome,
) {
    enum class Outcome(val rawValue: String) {
        FIRED("fired"),
        COMPLETED("completed"),
        SNOOZED("snoozed"),
        DISMISSED("dismissed"),
        MISSED("missed");

        /** "Completed", for the History list. */
        val displayName: String get() = rawValue.replaceFirstChar { it.uppercaseChar() }

        companion object {
            fun fromRaw(raw: String): Outcome? = entries.firstOrNull { it.rawValue == raw }
        }
    }
}

/** A window of the day during which reminders are suppressed. */
data class QuietHours(
    val isEnabled: Boolean = false,
    val startHour: Int = 22,
    val startMinute: Int = 0,
    val endHour: Int = 7,
    val endMinute: Int = 0,
    /**
     * Critical reminders can be allowed to pierce quiet hours, since for some
     * users (like pressure-relief) they are medically necessary.
     */
    val allowsCritical: Boolean = true,
) {
    /** "22:00–07:00", as the editors' warnings quote the window. */
    val windowText: String
        get() = Schedule.humanTime(startHour, startMinute) + "–" +
            Schedule.humanTime(endHour, endMinute)

    /**
     * True when [date] falls inside the quiet window. Handles windows that
     * wrap past midnight (e.g. 22:00 → 07:00).
     */
    fun contains(date: Instant, zone: ZoneId): Boolean {
        val time = date.atZone(zone)
        return covers(time.hour, time.minute)
    }

    /**
     * True when a wall-clock time of day falls inside the quiet window: what
     * a daily or weekly reminder at that time would hit every day.
     */
    fun covers(hour: Int, minute: Int): Boolean {
        if (!isEnabled) return false
        val now = hour * 60 + minute
        val start = startHour * 60 + startMinute
        val end = endHour * 60 + endMinute
        if (start == end) return false
        if (start < end) return now in start until end
        // Wraps midnight.
        return now >= start || now < end
    }

    /**
     * The moment the quiet window containing [date] ends. Only meaningful
     * when [contains] is true; used to decide when a suppressed reminder will
     * actually surface.
     */
    fun nextEnd(date: Instant, zone: ZoneId): Instant? {
        if (!isEnabled) return null
        val day = CalendarMath.dayOf(date, zone)
        val endToday = CalendarMath.slotAt(day, endHour, endMinute, zone) ?: return null
        if (endToday > date) return endToday
        // Inside a window that wraps past midnight: the end is tomorrow.
        return CalendarMath.slotAt(day.plusDays(1), endHour, endMinute, zone)
    }
}

/** Global app preferences. */
data class Settings(
    val quietHours: QuietHours = QuietHours(),
    /** Master switch. When paused, nothing fires. */
    val isPaused: Boolean = false,
    /** When set, the app is paused until this date, then resumes automatically. */
    val pausedUntil: Instant? = null,
    /**
     * When the current pause began. Lets resume preserve each interval
     * reminder's phase instead of restarting them all together and collapsing
     * them onto one instant. `null` when not paused, and read leniently.
     */
    val pausedAt: Instant? = null,
    /** Minutes added when the user snoozes a reminder. */
    val snoozeMinutes: Int = 5,
    /** Seconds a subtle reminder stays on screen before self-dismissing. */
    val subtleDisplaySeconds: Int = 8,
    /** Desktop only; kept so the file round-trips. */
    val launchAtLogin: Boolean = false,
    /** Desktop only; kept so the file round-trips. */
    val showsNextReminderInMenuBar: Boolean = true,
    /** Play sound for important/critical tiers. */
    val soundEnabled: Boolean = true,
    /** Mac only; kept so the file round-trips. */
    val defaultPlaylistUri: String? = null,
    val musicEnabled: Boolean = true,
    val musicVolume: Int = 55,
    /**
     * Speak the coach's cues ("Set 1, rep 1. Hold for 5 seconds.") on the
     * exercise takeover. Off by default: a talking phone is a choice.
     */
    val voiceCoachEnabled: Boolean = false,
    /**
     * The system voice the coach speaks with, as a platform voice identifier.
     * `null`, or one this device does not have, means the best installed
     * voice for the user's language.
     */
    val voiceCoachVoiceIdentifier: String? = null,
    /**
     * How fast the coach talks, as a percentage of the platform's normal
     * speaking rate (50 = normal). A little under normal by default:
     * instructions to move to are easier to follow unhurried.
     */
    val voiceCoachRate: Int = 45,
    /**
     * Kept so the file round-trips. Whether AI import is offered is decided
     * by whether a key is stored, as on iOS.
     */
    val aiImportEnabled: Boolean = false,
    /**
     * The model used to interpret pasted text; `null` means the default. The
     * API key is deliberately *not* here: this file is plaintext and is
     * copied verbatim when it fails to decode. The key lives in the
     * platform's secret store.
     */
    val aiImportModel: String? = null,
) {
    /**
     * Whether a reminder of [priority] makes a sound when it fires: only the
     * important and critical tiers, and only while the master switch is on.
     *
     * One place decides this for every surface, so the policy cannot drift
     * between them.
     */
    fun playsSound(priority: Priority): Boolean = soundEnabled && priority >= Priority.IMPORTANT

    /**
     * Whether [reminder] makes a sound when it fires: its tier's rule, and the
     * reminder has not been set to "None". The surfaces that fire a particular
     * reminder ask this; the tier overload remains for questions about a tier
     * rather than a reminder (the coach's cues, the warning's own chime).
     */
    fun playsSound(reminder: Reminder): Boolean =
        playsSound(reminder.priority) && reminder.isSilent != true

    /** The playlist [reminder] should start when it fires, or `null` for silence. */
    fun playlistUri(reminder: Reminder): String? =
        if (musicEnabled) reminder.music.resolvedUri(defaultPlaylistUri) else null
}
