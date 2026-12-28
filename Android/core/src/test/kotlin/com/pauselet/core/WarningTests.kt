package com.pauselet.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/**
 * Advance warnings before a Critical takeover: when they come, when they do
 * not, and that the engine shows each one once.
 */
class WarningTests {
    /**
     * The screen breaks: every 50 minutes from 05:45, Mon-Fri. 9 Mar 2026 is a
     * Monday.
     */
    private val breaks = Schedule.TimedInterval(
        minutes = 50, startHour = 5, startMinute = 45,
        endHour = 13, endMinute = 0, weekdays = setOf(2, 3, 4, 5, 6),
    )

    private fun critical(
        schedule: Schedule,
        createdAt: Instant,
        warning: Int? = 5,
        lastFiredAt: Instant? = null,
        snoozedUntil: Instant? = null,
        priority: Priority = Priority.CRITICAL,
    ) = Reminder(
        title = "Screen break", schedule = schedule, priority = priority,
        warningMinutes = warning, lastFiredAt = lastFiredAt,
        snoozedUntil = snoozedUntil, createdAt = createdAt,
    )

    private fun warnings(
        reminder: Reminder, now: Instant, limit: Int = 3, settings: Settings = Settings(),
    ): List<ReminderWarning> = Scheduler.projectedWarnings(reminder, now, limit, settings, UTC)

    private fun encode(reminder: Reminder): String =
        AppDataJson.encode(AppData(reminders = listOf(reminder))).toString(Charsets.UTF_8)

    private fun decode(text: String): Reminder =
        AppDataJson.decode(text.toByteArray()).reminders.single()

    // MARK: When warnings come

    @Test
    fun warnsTheLeadAheadOfEachTakeover() {
        val r = critical(breaks, createdAt = date(2026, 3, 9, 5, 0))
        assertEquals(
            listOf(
                ReminderWarning(date(2026, 3, 9, 5, 40), takeoverAt = date(2026, 3, 9, 5, 45)),
                ReminderWarning(date(2026, 3, 9, 6, 30), takeoverAt = date(2026, 3, 9, 6, 35)),
                ReminderWarning(date(2026, 3, 9, 7, 20), takeoverAt = date(2026, 3, 9, 7, 25)),
            ),
            warnings(r, date(2026, 3, 9, 5, 0)),
        )
    }

    @Test
    fun intervalReminderWarnsBeforeItsNextFire() {
        val r = critical(
            Schedule.Interval(60), createdAt = date(2026, 3, 9), warning = 10,
            lastFiredAt = date(2026, 3, 9, 9, 0),
        )
        assertEquals(
            listOf(
                ReminderWarning(date(2026, 3, 9, 9, 50), takeoverAt = date(2026, 3, 9, 10, 0)),
            ),
            warnings(r, date(2026, 3, 9, 9, 5), limit = 1),
        )
    }

    /** Already inside the window: still warned, since the takeover is ahead. */
    @Test
    fun aWarningWhoseMomentPassedIsStillDueBeforeTheTakeover() {
        val r = critical(breaks, createdAt = date(2026, 3, 9, 5, 0))
        assertEquals(
            date(2026, 3, 9, 5, 45),
            warnings(r, date(2026, 3, 9, 5, 43), limit = 1).firstOrNull()?.takeoverAt,
        )
    }

    // MARK: When they do not

    @Test
    fun aLeadAsLongAsTheIntervalCannotWarn() {
        val r = critical(
            Schedule.Interval(10), createdAt = date(2026, 3, 9), warning = 10,
            lastFiredAt = date(2026, 3, 9, 9, 0),
        )
        assertTrue(warnings(r, date(2026, 3, 9, 9, 1)).isEmpty())
    }

    @Test
    fun aSnoozeComingBackIsNotWarnedButTheNextTakeoverIs() {
        val r = critical(
            Schedule.Interval(60), createdAt = date(2026, 3, 9),
            lastFiredAt = date(2026, 3, 9, 9, 0), snoozedUntil = date(2026, 3, 9, 9, 20),
        )
        assertEquals(
            listOf(
                ReminderWarning(date(2026, 3, 9, 10, 15), takeoverAt = date(2026, 3, 9, 10, 20)),
            ),
            warnings(r, date(2026, 3, 9, 9, 10), limit = 1),
        )
    }

    @Test
    fun aWarningInsideATimedPauseIsDropped() {
        val settings = Settings(
            pausedUntil = date(2026, 3, 9, 9, 58), pausedAt = date(2026, 3, 9, 9, 0),
        )
        val r = critical(
            Schedule.DailyAt(hour = 10, minute = 0, dayInterval = 1),
            createdAt = date(2026, 3, 8), lastFiredAt = date(2026, 3, 8, 10, 0),
        )
        assertEquals(
            listOf(
                ReminderWarning(date(2026, 3, 10, 9, 55), takeoverAt = date(2026, 3, 10, 10, 0)),
            ),
            warnings(r, date(2026, 3, 9, 9, 30), limit = 1, settings = settings),
        )
    }

    @Test
    fun quietHoursTheTakeoverRespectsSilenceItsWarning() {
        val quiet = QuietHours(
            isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
            allowsCritical = false,
        )
        val r = critical(
            Schedule.DailyAt(hour = 7, minute = 2, dayInterval = 1), createdAt = date(2026, 3, 9),
        )
        assertTrue(
            warnings(r, date(2026, 3, 9), settings = Settings(quietHours = quiet)).isEmpty(),
        )

        // When critical may pierce quiet hours, so may its warning.
        val piercing = Settings(quietHours = quiet.copy(allowsCritical = true))
        assertEquals(
            date(2026, 3, 9, 6, 57),
            warnings(r, date(2026, 3, 9), limit = 1, settings = piercing).firstOrNull()?.warnAt,
        )
    }

    @Test
    fun anIndefinitePauseWarnsOfNothing() {
        val r = critical(breaks, createdAt = date(2026, 3, 9, 5, 0))
        assertTrue(
            warnings(r, date(2026, 3, 9, 5, 0), settings = Settings(isPaused = true)).isEmpty(),
        )
    }

    @Test
    fun onlyCriticalRemindersWarn() {
        val r = critical(
            breaks, createdAt = date(2026, 3, 9, 5, 0), priority = Priority.IMPORTANT,
        )
        assertTrue(warnings(r, date(2026, 3, 9, 5, 0)).isEmpty())
        val off = critical(breaks, createdAt = date(2026, 3, 9, 5, 0), warning = null)
        assertTrue(warnings(off, date(2026, 3, 9, 5, 0)).isEmpty())
    }

    // MARK: Through the engine

    @Test
    fun theEngineWarnsOnceThenTakesOver() {
        val r = critical(breaks, createdAt = date(2026, 3, 9, 5, 0))
        val f = EngineFixture(listOf(r), now = date(2026, 3, 9, 5, 39, 58))
        f.engine.tick()
        assertTrue(f.presenter.warnings.isEmpty())

        f.clock.set(date(2026, 3, 9, 5, 40, 3))
        f.engine.tick()
        assertEquals(listOf(date(2026, 3, 9, 5, 45)), f.presenter.warnings.map { it.second })
        assertEquals("Screen break", f.presenter.warnings.first().first)

        repeat(5) {
            f.clock.advance(seconds(5))
            f.engine.tick()
        }
        assertEquals(1, f.presenter.warnings.size, "Shown once, not every tick")
        assertTrue(f.presenter.presented.isEmpty(), "The warning is not the reminder")
        assertTrue(f.engine.events.isEmpty(), "Nor is it history")

        f.clock.set(date(2026, 3, 9, 5, 45, 3))
        assertEquals(1, f.engine.tick().size)
        assertEquals(1, f.presenter.presented.size)
        assertEquals(1, f.presenter.warnings.size)

        f.clock.set(date(2026, 3, 9, 6, 30, 2))
        f.engine.tick()
        assertEquals(date(2026, 3, 9, 6, 35), f.presenter.warnings.last().second)
    }

    @Test
    fun startingInsideTheWindowWarnsAtOnce() {
        val r = critical(breaks, createdAt = date(2026, 3, 9, 5, 0))
        val f = EngineFixture(listOf(r), now = date(2026, 3, 9, 5, 43))
        f.engine.tick()
        assertEquals(listOf(date(2026, 3, 9, 5, 45)), f.presenter.warnings.map { it.second })
    }

    @Test
    fun aTakeoverAlreadyDueIsNotWarnedAbout() {
        val r = critical(breaks, createdAt = date(2026, 3, 9, 5, 0))
        val f = EngineFixture(listOf(r), now = date(2026, 3, 9, 5, 46))
        assertEquals(1, f.engine.tick().size)
        assertTrue(f.presenter.warnings.isEmpty())
    }

    // MARK: Text and persistence

    @Test
    fun warningText() {
        val r = critical(breaks, createdAt = date(2026, 3, 9))
        assertEquals("Coming up: Screen break", Takeover.warningTitle(r))
        assertEquals(
            "Takes over your screen at 05:45.",
            Takeover.warningMessage(takeoverAt = date(2026, 3, 9, 5, 45), zone = UTC),
        )
    }

    @Test
    fun warningMinutesPersistAndOldFilesLoadWithout() {
        val text = encode(critical(breaks, createdAt = date(2026, 3, 9), warning = 15))
        assertEquals(15, decode(text).warningMinutes)

        val root = Json.parseToJsonElement(text).jsonObject
        val reminder = root.getValue("reminders").jsonArray.single().jsonObject
        assertTrue("warningMinutes" in reminder)
        val old = JsonObject(
            root + ("reminders" to JsonArray(listOf(JsonObject(reminder - "warningMinutes")))),
        )
        assertNull(decode(old.toString()).warningMinutes)
    }

    // MARK: Sound

    @Test
    fun warningChimesByDefaultAndCanBeQuiet() {
        val r = critical(breaks, createdAt = date(2026, 3, 9))
        assertTrue(Takeover.warningPlaysSound(r, Settings()))
        assertFalse(Takeover.warningPlaysSound(r.copy(warningIsSilent = true), Settings()))
    }

    @Test
    fun soundsOffSilencesEveryWarning() {
        val r = critical(breaks, createdAt = date(2026, 3, 9))
        assertFalse(Takeover.warningPlaysSound(r, Settings(soundEnabled = false)))
    }

    /** A quiet warning must not quiet the takeover it announces. */
    @Test
    fun quietWarningLeavesTheTakeoverSound() {
        val r = critical(breaks, createdAt = date(2026, 3, 9)).copy(warningIsSilent = true)
        assertTrue(Settings().playsSound(r.priority))
    }

    @Test
    fun quietWarningPersistsAndTheDefaultIsNotWritten() {
        val r = critical(breaks, createdAt = date(2026, 3, 9), warning = 15)
        val chiming = encode(r)
        assertFalse(
            "warningIsSilent" in chiming,
            "the default encodes exactly as before the option existed",
        )
        assertNull(decode(chiming).warningIsSilent)

        val quiet = encode(r.copy(warningIsSilent = true))
        assertEquals(true, decode(quiet).warningIsSilent)
    }

    @Test
    fun warningPlaysTheChosenSoundOrTheDefault() {
        val r = critical(breaks, createdAt = date(2026, 3, 9))
        assertEquals("Glass", Takeover.warningSound(r))
        val chosen = r.copy(warningSoundName = "Submarine")
        assertEquals("Submarine", Takeover.warningSound(chosen))
        assertNull(chosen.soundName, "the takeover's sound is separate")
    }

    @Test
    fun warningSoundPersistsAndTheDefaultIsNotWritten() {
        val r = critical(breaks, createdAt = date(2026, 3, 9), warning = 15)
        assertFalse("warningSoundName" in encode(r))
        assertEquals("Hero", decode(encode(r.copy(warningSoundName = "Hero"))).warningSoundName)
    }

    /** The pause took the warning down, and the takeover still comes at its time. */
    @Test
    fun pausingAndResumingInsideTheWindowWarnsAgain() {
        val r = critical(Schedule.DailyAt(17, 0, 1), createdAt = date(2026, 3, 9), warning = 10)
        val f = EngineFixture(listOf(r), now = date(2026, 3, 9, 16, 50, 1))
        f.engine.tick()
        f.engine.pause(30)
        f.clock.set(date(2026, 3, 9, 16, 53))
        f.engine.resume()
        f.engine.tick()
        f.engine.tick()
        assertEquals(2, f.presenter.warnings.size)
    }
}
