package com.pauselet.pauselet.ui

import com.pauselet.core.DefaultReminders
import com.pauselet.core.EditorCatalog
import com.pauselet.core.Exercise
import com.pauselet.core.MusicChoice
import com.pauselet.core.Priority
import com.pauselet.core.QuietHours
import com.pauselet.core.Reminder
import com.pauselet.core.Schedule
import com.pauselet.core.Settings
import com.pauselet.core.TakeoverDismissal
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** The editor's rules, as `ReminderEditorView.swift` has them. */
class EditorDraftTests {
    private val squats = Exercise(name = "Squats", sets = 3)
    private val lunges = Exercise(name = "Lunges", instructions = "Slowly.\nBoth sides.")

    private val workdayGrid = Schedule.TimedInterval(50, 5, 40, 17, 5, setOf(2, 4, 6))

    private val valid = EditorDraft(title = "Stretch")
    private val critical = valid.copy(priority = Priority.CRITICAL)
    private val timed = valid.copy(hasStartTime = true)
    private val exercising =
        valid.copy(type = ReminderType.EXERCISE, exercises = listOf(squats, lunges))

    /** What a brand new reminder made from this draft would be. */
    private fun EditorDraft.saved(): Reminder = composed(null)

    /** Between them, every field and every kind of schedule. */
    private val richReminders = listOf(
        Reminder(
            title = "Tilt back", message = "Five minutes.", schedule = workdayGrid,
            priority = Priority.CRITICAL, symbolName = "figure.seated.side",
            soundName = "Pulse", activityDurationSeconds = 600, autoFinish = true,
            dismissal = TakeoverDismissal.LOCKED, warningMinutes = 10, warningSoundName = "Chime",
        ),
        Reminder(
            title = "Quiet tilt", schedule = Schedule.Interval(45), priority = Priority.CRITICAL,
            isSilent = true, warningMinutes = 5, warningIsSilent = true,
        ),
        Reminder(
            title = "Physio", schedule = Schedule.WeeklyAt(18, 30, setOf(1, 7)),
            priority = Priority.CRITICAL, symbolName = "dumbbell.fill",
            exercises = listOf(squats, lunges), restBetweenExercisesSeconds = 45,
        ),
        Reminder(
            title = "Shift", schedule = Schedule.TimedInterval(20, 9, 0, null, null, setOf(3)),
            priority = Priority.SUBTLE, displaySeconds = 30,
        ),
        // What only another platform or the engine writes.
        Reminder(
            title = "Call mum", schedule = Schedule.DailyAt(0, 5, 3), isEnabled = false,
            symbolName = "gamecontroller.fill", soundName = "Basso",
            music = MusicChoice.DefaultPlaylist,
            lastFiredAt = Instant.ofEpochSecond(1_700_000_000),
            lastAcknowledgedAt = Instant.ofEpochSecond(1_700_000_060),
            snoozedUntil = Instant.ofEpochSecond(1_700_000_360),
            createdAt = Instant.ofEpochSecond(1_600_000_000),
        ),
    )

    // MARK: - Opening and saving

    @Test
    fun `a new reminder starts with sensible choices`() {
        val draft = EditorDraft.of(null)

        assertEquals(EditorDraft(), draft)
        assertFalse(draft.isValid, "It still needs a title")
        val saved = draft.copy(title = "Stretch").saved()
        assertEquals(
            Reminder(
                id = saved.id, title = "Stretch", schedule = Schedule.Interval(30),
                createdAt = saved.createdAt,
            ),
            saved,
        )
    }

    /** Switching kinds of schedule must never land on an empty one. */
    @Test
    fun `every kind of schedule has a default`() {
        val workweek = setOf(2, 3, 4, 5, 6)

        assertEquals(
            listOf(
                Schedule.Interval(30), Schedule.DailyAt(9, 0, 1), Schedule.WeeklyAt(9, 0, workweek),
            ),
            ScheduleKind.entries.map { valid.copy(scheduleKind = it).schedule },
        )
        assertEquals(
            Schedule.TimedInterval(30, 9, 0, 17, 0, workweek),
            timed.copy(hasEndTime = true).schedule,
        )
    }

    /**
     * Unchanged but for one thing every platform's editor does: a countdown on
     * a tier that cannot show one is cleared, and "Stretch & Range of Motion"
     * ships as Important with one.
     */
    @Test
    fun `starter reminders survive being opened and saved`() {
        for (reminder in DefaultReminders.starterSet()) {
            val expected = if (reminder.priority == Priority.CRITICAL) {
                reminder
            } else {
                reminder.copy(activityDurationSeconds = null)
            }
            assertEquals(expected, EditorDraft.of(reminder).composed(reminder))
        }
    }

    @Test
    fun `fully configured reminders survive being opened and saved`() {
        for (reminder in richReminders) {
            assertEquals(reminder, EditorDraft.of(reminder).composed(reminder))
        }
    }

    @Test
    fun `an edit changes only what was edited`() {
        for (reminder in richReminders) {
            assertEquals(
                reminder.copy(title = "Renamed"),
                EditorDraft.of(reminder).copy(title = "Renamed").composed(reminder),
            )
        }
    }

    /** The draft is kept in saved state while the user is in another app. */
    @Test
    fun `a draft survives serialization`() {
        val opened = (richReminders + DefaultReminders.starterSet()).map { EditorDraft.of(it) }
        val edited = exercising.copy(
            exercises = exercising.exercises.moved(0, 1), weekdays = timed.weekdays - 2,
        ).withImported(listOf(Exercise(name = "Wall slides")))

        for (draft in opened + edited + EditorDraft() + valid.copy(weekdays = emptySet())) {
            val bytes = ByteArrayOutputStream()
            ObjectOutputStream(bytes).use { it.writeObject(draft) }
            val restored = ObjectInputStream(ByteArrayInputStream(bytes.toByteArray()))
                .use { it.readObject() }
            assertEquals(draft, restored)
        }
    }

    // MARK: - What can be saved

    @Test
    fun `a title is required, and trimmed`() {
        assertTrue(valid.isValid)
        assertFalse(valid.copy(title = "   ").isValid)

        val saved = valid.copy(title = "  Stretch ", message = " Reach up. ").saved()
        assertEquals("Stretch" to "Reach up.", saved.title to saved.message)
        // Preview works before a title has been typed.
        assertEquals("Untitled reminder", valid.copy(title = " ").saved().title)
    }

    @Test
    fun `a schedule on weekdays needs at least one`() {
        val weekly = valid.copy(scheduleKind = ScheduleKind.WEEKLY)

        assertTrue(weekly.isValid)
        assertFalse(weekly.copy(weekdays = emptySet()).isValid)
        assertFalse(timed.copy(weekdays = emptySet()).isValid)
        // These do not use them.
        assertTrue(valid.copy(weekdays = emptySet()).isValid)
        assertTrue(valid.copy(scheduleKind = ScheduleKind.DAILY, weekdays = emptySet()).isValid)
    }

    @Test
    fun `a set end time must come after the start`() {
        val backwards = timed.copy(hasEndTime = true, timeMinutes = 600, endTimeMinutes = 599)

        for (draft in listOf(backwards, backwards.copy(endTimeMinutes = 600))) {
            assertTrue(draft.endIsBeforeStart)
            assertFalse(draft.isValid)
        }
        assertTrue(backwards.copy(endTimeMinutes = 601).isValid)
    }

    @Test
    fun `an end time that is not in use is not judged`() {
        val backwards = timed.copy(hasEndTime = true, timeMinutes = 600, endTimeMinutes = 0)

        assertTrue(backwards.copy(hasEndTime = false).isValid)
        assertTrue(backwards.copy(hasStartTime = false).isValid)
        assertTrue(backwards.copy(scheduleKind = ScheduleKind.DAILY).isValid)
    }

    @Test
    fun `an exercise reminder needs exercises, all of them complete`() {
        assertTrue(exercising.isValid)
        assertFalse(exercising.copy(exercises = emptyList()).isValid)
        assertFalse(exercising.copy(exercises = listOf(squats, Exercise(name = " "))).isValid)
        // Rows left behind by switching back do not count against it.
        assertTrue(valid.copy(exercises = listOf(Exercise(name = ""))).isValid)
    }

    // MARK: - Schedule

    @Test
    fun `each kind of schedule composes from the shared controls`() {
        val draft = valid.copy(
            intervalMinutes = 50, timeMinutes = 5 * 60 + 40, endTimeMinutes = 17 * 60 + 5,
            weekdays = setOf(2, 4, 6), dayInterval = 3,
        )
        val grid = draft.copy(hasStartTime = true)

        assertEquals(Schedule.Interval(50), draft.schedule)
        assertEquals(workdayGrid.copy(endHour = null, endMinute = null), grid.schedule)
        assertEquals(workdayGrid, grid.copy(hasEndTime = true).schedule)
        assertEquals(
            Schedule.DailyAt(5, 40, 3), draft.copy(scheduleKind = ScheduleKind.DAILY).schedule,
        )
        assertEquals(
            Schedule.WeeklyAt(5, 40, setOf(2, 4, 6)),
            draft.copy(scheduleKind = ScheduleKind.WEEKLY).schedule,
        )
    }

    @Test
    fun `a repeat is at least one minute, or one day`() {
        val zero = valid.copy(intervalMinutes = 0, dayInterval = 0)

        assertEquals(Schedule.Interval(1), zero.schedule)
        assertEquals(1, (zero.copy(hasStartTime = true).schedule as Schedule.TimedInterval).minutes)
        assertEquals(
            Schedule.DailyAt(9, 0, 1), zero.copy(scheduleKind = ScheduleKind.DAILY).schedule,
        )
    }

    // MARK: - Exercise reminders

    @Test
    fun `an exercise reminder is Critical without losing the picked tier`() {
        val draft = valid.copy(priority = Priority.SUBTLE).withType(ReminderType.EXERCISE)

        assertEquals(Priority.CRITICAL, draft.effectivePriority)
        assertEquals(Priority.CRITICAL, draft.saved().priority)
        assertEquals(Priority.SUBTLE, draft.withType(ReminderType.STANDARD).saved().priority)
    }

    @Test
    fun `choosing Exercise seeds a blank row and swaps the placeholder bell`() {
        val draft = valid.withType(ReminderType.EXERCISE)

        assertEquals(listOf(""), draft.exercises.map { it.name })
        assertEquals("dumbbell.fill", draft.symbolName)
    }

    @Test
    fun `choosing Exercise keeps an existing list and icon`() {
        val draft = valid.copy(exercises = listOf(squats), symbolName = "wind")
            .withType(ReminderType.EXERCISE)

        assertEquals(listOf(squats), draft.exercises)
        assertEquals("wind", draft.symbolName)
    }

    @Test
    fun `a standard reminder keeps no exercises`() {
        val saved = exercising.copy(restBetweenExercisesSeconds = 30)
            .withType(ReminderType.STANDARD).saved()

        assertNull(saved.exercises)
        assertNull(saved.restBetweenExercisesSeconds)
    }

    @Test
    fun `importing replaces the blank row and keeps typed ones`() {
        assertEquals(
            listOf(lunges),
            valid.withType(ReminderType.EXERCISE).withImported(listOf(lunges)).exercises,
        )
        assertEquals(
            listOf(squats, lunges),
            exercising.copy(exercises = listOf(squats)).withImported(listOf(lunges)).exercises,
        )
    }

    @Test
    fun `exercises are tidied on the way out`() {
        val typed = squats.copy(name = " Squats ", instructions = "Slowly.\r\nBreathe. ")

        assertEquals(
            listOf(squats.copy(instructions = "Slowly.\nBreathe.")),
            exercising.copy(exercises = listOf(typed)).saved().exercises,
        )
    }

    @Test
    fun `a rest is stored only between exercises, and only in range`() {
        fun rest(seconds: Int, vararg exercises: Exercise) = exercising.copy(
            exercises = exercises.toList(), restBetweenExercisesSeconds = seconds,
        ).saved().restBetweenExercisesSeconds

        assertEquals(30, rest(30, squats, lunges))
        assertEquals(600, rest(601, squats, lunges))
        assertNull(rest(0, squats, lunges))
        assertNull(rest(30, squats))
    }

    // MARK: - Countdown and lock

    @Test
    fun `a countdown carries its automatic finish and its lock`() {
        val saved = critical.copy(
            hasActivityDuration = true, activityMinutes = 7, autoFinish = true,
            dismissal = TakeoverDismissal.SNOOZE_ONLY,
        ).saved()

        assertEquals(420, saved.activityDurationSeconds)
        assertEquals(true, saved.autoFinish)
        assertEquals(TakeoverDismissal.SNOOZE_ONLY, saved.dismissal)
    }

    @Test
    fun `countdown choices at their defaults are not written`() {
        val saved = critical.copy(hasActivityDuration = true).saved()

        assertEquals(300, saved.activityDurationSeconds)
        assertNull(saved.autoFinish)
        assertNull(saved.dismissal)
    }

    @Test
    fun `without a countdown on a takeover none of its choices are kept`() {
        val chosen = critical.copy(
            hasActivityDuration = true, autoFinish = true, dismissal = TakeoverDismissal.LOCKED,
        )
        val drafts = listOf(
            chosen.copy(hasActivityDuration = false), chosen.copy(priority = Priority.IMPORTANT),
        )

        for (saved in drafts.map { it.saved() }) {
            assertNull(saved.activityDurationSeconds)
            assertNull(saved.autoFinish)
            assertNull(saved.dismissal)
        }
    }

    // MARK: - Warning

    @Test
    fun `a warning is written only when a takeover has one`() {
        val warned = critical.copy(hasWarning = true, warningMinutes = 10)
        val normal = warned.copy(priority = Priority.NORMAL)

        assertEquals(10, warned.saved().warningMinutes)
        assertEquals(10, normal.withType(ReminderType.EXERCISE).saved().warningMinutes)
        assertNull(warned.copy(hasWarning = false).saved().warningMinutes)
        assertNull(normal.saved().warningMinutes)
    }

    @Test
    fun `a warning's lead is kept between a minute and a day`() {
        fun lead(minutes: Int) =
            critical.copy(hasWarning = true, warningMinutes = minutes).saved().warningMinutes

        assertEquals(listOf<Int?>(1, 1440), listOf(lead(0), lead(1441)))
    }

    @Test
    fun `a warning keeps a sound or its silence, never both`() {
        val warned = critical.copy(hasWarning = true, warningSoundName = "Glass")
        fun EditorDraft.sound() = saved().let { it.warningIsSilent to it.warningSoundName }

        assertEquals(null to "Glass", warned.sound())
        assertEquals(null to null, warned.copy(warningSoundName = null).sound())
        assertEquals(true to null, warned.copy(warningPlaysSound = false).sound())
        assertEquals(
            null to null, warned.copy(hasWarning = false, warningPlaysSound = false).sound(),
        )
    }

    @Test
    fun `a warning as long as the repeat interval is pointed out`() {
        val everyTen = critical.copy(intervalMinutes = 10, warningMinutes = 10)

        assertTrue(everyTen.warningOutlastsInterval)
        assertTrue(everyTen.copy(hasStartTime = true).warningOutlastsInterval)
        assertFalse(everyTen.copy(warningMinutes = 9).warningOutlastsInterval)
        assertFalse(everyTen.copy(scheduleKind = ScheduleKind.DAILY).warningOutlastsInterval)
        assertFalse(everyTen.copy(scheduleKind = ScheduleKind.WEEKLY).warningOutlastsInterval)
    }

    // MARK: - Sound and on-screen time

    /** None is not a sound called "None", so it can never collide with one. */
    @Test
    fun `None, Default and a named sound are stored apart`() {
        fun EditorDraft.sound() = saved().let { it.isSilent to it.soundName }

        assertEquals(null to null, valid.sound())
        assertEquals(null to "Glass", valid.copy(soundName = "Glass").sound())
        assertEquals(true to null, valid.copy(isSilent = true).sound())
    }

    @Test
    fun `an on-screen time is written only when customised`() {
        assertNull(valid.copy(displaySeconds = 20).saved().displaySeconds)
        assertEquals(
            20,
            valid.copy(usesCustomDisplaySeconds = true, displaySeconds = 20).saved().displaySeconds,
        )
    }

    // MARK: - Quiet hours

    private val lunchBreak = Settings(
        quietHours = QuietHours(isEnabled = true, startHour = 12, endHour = 14),
    )

    private fun EditorDraft.at(hour: Int) = copy(timeMinutes = hour * 60)

    @Test
    fun `a daily or weekly time inside quiet hours is pointed out`() {
        for (kind in listOf(ScheduleKind.DAILY, ScheduleKind.WEEKLY)) {
            val draft = valid.copy(scheduleKind = kind)

            assertEquals(
                "Falls inside quiet hours (12:00–14:00), so it will be skipped.",
                draft.at(13).quietHoursWarning(lunchBreak),
            )
            assertNull(draft.at(14).quietHoursWarning(lunchBreak))
            assertNull(draft.at(13).quietHoursWarning(Settings()))
        }
    }

    @Test
    fun `quiet hours that let Critical through are no concern of a takeover`() {
        val strict = lunchBreak.copy(
            quietHours = lunchBreak.quietHours.copy(allowsCritical = false),
        )

        for (takeover in listOf(critical, exercising)) {
            val draft = takeover.copy(scheduleKind = ScheduleKind.DAILY).at(13)
            assertNull(draft.quietHoursWarning(lunchBreak))
            assertEquals(
                "Falls inside quiet hours (12:00–14:00), so it will be skipped.",
                draft.quietHoursWarning(strict),
            )
        }
    }

    /** It is delivered once the window ends, not skipped. */
    @Test
    fun `a rolling interval has no quiet hours warning`() =
        assertNull(valid.at(13).quietHoursWarning(lunchBreak))

    @Test
    fun `a timed interval says how many of its times are skipped`() {
        val hourly = timed.copy(intervalMinutes = 60, hasEndTime = true)

        assertEquals(
            "2 of the 9 daily times fall inside quiet hours (12:00–14:00) and will be skipped.",
            hourly.quietHoursWarning(lunchBreak),
        )
        assertEquals(
            "Every time falls inside quiet hours (12:00–14:00), so it will never fire.",
            hourly.at(12).copy(endTimeMinutes = 13 * 60).quietHoursWarning(lunchBreak),
        )
        assertNull(hourly.at(14).quietHoursWarning(lunchBreak))
    }

    // MARK: - Icons

    @Test
    fun `the picker offers the catalog, plus an icon from elsewhere`() {
        assertEquals(EditorCatalog.symbols, EditorDraft.symbols("wind"))
        assertEquals(EditorCatalog.symbols + "alarm", EditorDraft.symbols("alarm"))
    }
}
