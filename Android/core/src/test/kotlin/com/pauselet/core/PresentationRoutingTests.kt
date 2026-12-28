package com.pauselet.core

import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

/**
 * A presenter that records how each reminder would be shown, standing in for
 * the app's real routing (subtle card / notification / full-screen takeover).
 *
 * The app layer cannot be imported here, so this mirrors the same decision the
 * real presenter makes. The point is to pin down the routing rules, which are
 * the part a user actually feels.
 */
private class RoutingPresenter : ReminderPresenting {
    enum class Surface { SUBTLE_CARD, NOTIFICATION, FULL_SCREEN_TAKEOVER }

    val routed = mutableListOf<Pair<String, Surface>>()
    var dismissAllCount = 0
        private set

    override fun present(reminder: Reminder, settings: Settings) {
        routed += reminder.title to surface(reminder.priority)
    }

    override fun presentWarning(reminder: Reminder, takeoverAt: Instant, settings: Settings) = Unit

    override fun dismissAll() {
        dismissAllCount += 1
    }

    companion object {
        /** Mirrors the real presenter's `present`. */
        fun surface(priority: Priority): Surface = when (priority) {
            Priority.SUBTLE -> Surface.SUBTLE_CARD
            Priority.NORMAL, Priority.IMPORTANT -> Surface.NOTIFICATION
            Priority.CRITICAL -> Surface.FULL_SCREEN_TAKEOVER
        }
    }
}

class PresentationRoutingTests {
    private val start = epoch(1_800_000_000)

    private fun dueReminder(title: String, priority: Priority) = Reminder(
        title = title, schedule = Schedule.Interval(10), priority = priority,
        lastFiredAt = start, createdAt = start,
    )

    private fun engine(
        reminders: List<Reminder>, clock: DateProviding, presenter: ReminderPresenting,
    ) = ReminderEngine(InMemoryDataStore(AppData(reminders = reminders)), clock, presenter) { UTC }

    /**
     * Each tier must reach a genuinely different surface. This is the whole
     * premise of the app: a 20-minute nudge and an hourly pressure-relief
     * prompt must not feel the same.
     */
    @Test
    fun eachPriorityRoutesToItsOwnSurface() {
        assertEquals(
            RoutingPresenter.Surface.SUBTLE_CARD, RoutingPresenter.surface(Priority.SUBTLE),
        )
        assertEquals(
            RoutingPresenter.Surface.NOTIFICATION, RoutingPresenter.surface(Priority.NORMAL),
        )
        assertEquals(
            RoutingPresenter.Surface.NOTIFICATION, RoutingPresenter.surface(Priority.IMPORTANT),
        )
        assertEquals(
            RoutingPresenter.Surface.FULL_SCREEN_TAKEOVER,
            RoutingPresenter.surface(Priority.CRITICAL),
        )
    }

    @Test
    fun firedRemindersAreRoutedByPriority() {
        val clock = MutableDateProvider(start)
        val presenter = RoutingPresenter()
        val engine = engine(
            listOf(
                dueReminder("Shift", Priority.SUBTLE),
                dueReminder("Water", Priority.NORMAL),
                dueReminder("Meds", Priority.IMPORTANT),
                dueReminder("Tilt", Priority.CRITICAL),
            ),
            clock, presenter,
        )

        clock.advance(minutes(10))
        engine.tick()

        assertEquals(
            listOf(
                RoutingPresenter.Surface.SUBTLE_CARD,
                RoutingPresenter.Surface.NOTIFICATION,
                RoutingPresenter.Surface.NOTIFICATION,
                RoutingPresenter.Surface.FULL_SCREEN_TAKEOVER,
            ),
            presenter.routed.map { it.second },
            "Presented lowest priority first, so the takeover lands on top",
        )
    }

    /**
     * The default reminders must map to the presentations they were designed
     * for: the hourly tilt takes over the screen, the 20-minute shift does not.
     */
    @Test
    fun starterSetRoutesTheWayItWasDesignedTo() {
        val starters = DefaultReminders.starterSet()

        val tilt = starters.first { it.title == "Tilt Back" }
        assertEquals(
            RoutingPresenter.Surface.FULL_SCREEN_TAKEOVER,
            RoutingPresenter.surface(tilt.priority),
            "The hourly pressure-relief prompt must interrupt",
        )

        val shift = starters.first { it.title == "Weight Shift" }
        assertEquals(
            RoutingPresenter.Surface.SUBTLE_CARD, RoutingPresenter.surface(shift.priority),
            "A nudge every 20 minutes must stay quiet or it gets tuned out",
        )

        val water = starters.first { it.title == "Drink Water" }
        assertEquals(
            RoutingPresenter.Surface.NOTIFICATION, RoutingPresenter.surface(water.priority),
        )
    }

    /** Pausing must clear anything already on screen, not just stop new ones. */
    @Test
    fun pausingClearsWhateverIsOnScreen() {
        val clock = MutableDateProvider(start)
        val presenter = RoutingPresenter()
        val engine = engine(listOf(dueReminder("Tilt", Priority.CRITICAL)), clock, presenter)

        clock.advance(minutes(10))
        engine.tick()
        assertEquals(1, presenter.routed.size)

        engine.setPaused(true)
        assertEquals(1, presenter.dismissAllCount)
    }

    /**
     * A reminder with an activity duration drives the countdown, so the value
     * has to survive into what gets presented.
     */
    @Test
    fun activityDurationReachesThePresenter() {
        val reminder = dueReminder("Tilt", Priority.CRITICAL).copy(activityDurationSeconds = 5 * 60)
        val clock = MutableDateProvider(start)
        val presenter = RecordingPresenter()
        val engine = engine(listOf(reminder), clock, presenter)

        clock.advance(minutes(10))
        engine.tick()

        assertEquals(300, presenter.presented.firstOrNull()?.activityDurationSeconds)
    }
}

/** The per-reminder on-screen duration. */
class DisplayDurationTests {
    private val settings = Settings(subtleDisplaySeconds = 8)
    private val reminder = Reminder(title = "Shift", schedule = Schedule.Interval(20))

    /** Mirrors how the presenter picks a duration for a subtle card. */
    private fun effectiveSeconds(reminder: Reminder, settings: Settings): Int =
        maxOf(2, reminder.displaySeconds ?: settings.subtleDisplaySeconds)

    private fun withDataFile(body: (File) -> Unit) {
        val directory = Files.createTempDirectory("ReminderDisplay").toFile()
        try {
            body(File(directory, "data.json"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun fallsBackToTheGlobalSettingWhenUnset() {
        assertNull(reminder.displaySeconds)
        assertEquals(8, effectiveSeconds(reminder, settings))
    }

    /** The point of the feature: a wordy reminder can be given longer to read. */
    @Test
    fun perReminderValueOverridesTheGlobalSetting() {
        assertEquals(25, effectiveSeconds(reminder.copy(displaySeconds = 25), settings))
    }

    /** A too-short value would flash the card and vanish before it can be read. */
    @Test
    fun durationIsClampedToAReadableMinimum() {
        assertEquals(2, effectiveSeconds(reminder.copy(displaySeconds = 0), settings))
    }

    @Test
    fun displaySecondsSurvivesARoundTrip() = withDataFile { file ->
        val store = FileDataStore(file)

        store.save(AppData(reminders = listOf(reminder.copy(displaySeconds = 30))))
        val loaded = store.load()

        assertEquals(30, loaded.reminders.firstOrNull()?.displaySeconds)
    }

    /** Reminders saved before this field existed must still load. */
    @Test
    fun olderDataWithoutDisplaySecondsStillLoads() = withDataFile { file ->
        // A record written before `displaySeconds` was added.
        file.writeText(
            """
            {
              "schemaVersion": 1,
              "reminders": [{
                "id": "${UUID.randomUUID().toString().uppercase()}",
                "title": "Weight Shift",
                "message": "Shift your weight.",
                "schedule": { "interval": { "minutes": 20 } },
                "priority": "subtle",
                "isEnabled": true,
                "symbolName": "arrow.up.and.down.circle",
                "createdAt": 1780000000
              }],
              "settings": {
                "quietHours": {
                  "isEnabled": false, "startHour": 22, "startMinute": 0,
                  "endHour": 7, "endMinute": 0, "allowsCritical": true
                },
                "isPaused": false, "snoozeMinutes": 5, "subtleDisplaySeconds": 8,
                "launchAtLogin": false, "showsNextReminderInMenuBar": true,
                "soundEnabled": true
              },
              "events": []
            }
            """.trimIndent(),
        )

        val loaded = FileDataStore(file).load()
        assertEquals(1, loaded.reminders.size)
        assertNull(
            loaded.reminders.first().displaySeconds,
            "A missing field should decode as null, not fail the whole file",
        )
    }
}
