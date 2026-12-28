package com.pauselet.core

import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Data survives a round trip to disk, and a damaged file cannot take the app
 * down on launch.
 *
 * The Mac store also adopts data written under the app's old name. No Android
 * install ever existed under it, so there is nothing to migrate from.
 */
class StoreTests {
    private lateinit var directory: File

    /** The data file, not yet written. */
    private val file: File get() = File(directory, FileDataStore.FILE_NAME)

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("ReminderTests").toFile()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun titled(title: String, minutes: Int) =
        AppData(reminders = listOf(Reminder(title = title, schedule = Schedule.Interval(minutes))))

    // MARK: Round trip

    @Test
    fun saveThenLoadPreservesEverything() {
        val store = FileDataStore(file)
        val reminder = Reminder(
            title = "Tilt Back",
            message = "Tilt for 5 minutes.",
            schedule = Schedule.Interval(60),
            priority = Priority.CRITICAL,
            symbolName = "figure.seated.side",
            activityDurationSeconds = 300,
            lastFiredAt = epoch(1_700_000_000),
        )
        val settings = Settings(
            snoozeMinutes = 12,
            quietHours = QuietHours(
                isEnabled = true, startHour = 21, startMinute = 30,
                endHour = 6, endMinute = 45, allowsCritical = true,
            ),
        )
        val event = ReminderEvent(
            reminderId = reminder.id, reminderTitle = reminder.title,
            date = epoch(1_700_000_100), outcome = ReminderEvent.Outcome.COMPLETED,
        )
        val data = AppData(
            reminders = listOf(reminder), settings = settings, events = listOf(event),
        )

        store.save(data)
        val loaded = store.load()

        // Exact equality: dates are stored at whole-second precision precisely
        // so a reloaded value compares equal to the one written.
        assertEquals(data.withNormalizedDates(), loaded)
    }

    @Test
    fun eachScheduleKindSurvivesRoundTrip() {
        val store = FileDataStore(file)
        val schedules = listOf(
            Schedule.Interval(20),
            Schedule.DailyAt(hour = 17, minute = 30, dayInterval = 2),
            Schedule.WeeklyAt(hour = 8, minute = 0, weekdays = setOf(2, 4, 6)),
            Schedule.TimedInterval(
                minutes = 50, startHour = 5, startMinute = 40,
                endHour = 13, endMinute = 0, weekdays = setOf(2, 3, 4, 5, 6),
            ),
            Schedule.TimedInterval(
                minutes = 45, startHour = 9, startMinute = 0,
                endHour = null, endMinute = null, weekdays = setOf(1, 7),
            ),
        )
        val reminders = schedules.mapIndexed { index, schedule ->
            Reminder(title = "R$index", schedule = schedule)
        }

        store.save(AppData(reminders = reminders))
        val loaded = store.load()

        assertEquals(schedules, loaded.reminders.map { it.schedule })
    }

    // MARK: First launch

    @Test
    fun missingFileYieldsStarterSet() {
        val loaded = FileDataStore(file).load()

        assertTrue(loaded.reminders.isNotEmpty())
        assertTrue(
            loaded.reminders.any { it.title == "Tilt Back" },
            "The hourly pressure-relief reminder should ship by default",
        )
        assertTrue(loaded.reminders.any { it.title == "Weight Shift" })
    }

    @Test
    fun starterSetUsesTheRequestedSchedulesAndPriorities() {
        val reminders = DefaultReminders.starterSet()

        val tilt = reminders.first { it.title == "Tilt Back" }
        assertEquals(Schedule.Interval(60), tilt.schedule)
        assertEquals(Priority.CRITICAL, tilt.priority, "Hourly tilt must be intrusive")
        assertEquals(300, tilt.activityDurationSeconds, "Five-minute tilt countdown")
        assertTrue(tilt.isEnabled)

        val shift = reminders.first { it.title == "Weight Shift" }
        assertEquals(Schedule.Interval(20), shift.schedule)
        assertEquals(Priority.SUBTLE, shift.priority, "Twenty-minute nudge must be subtle")
        assertTrue(shift.isEnabled)

        // Optional examples ship switched off so nothing surprises a new user.
        val physio = reminders.first { it.title == "Stretch & Range of Motion" }
        assertEquals(Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 2), physio.schedule)
        assertFalse(physio.isEnabled)
    }

    @Test
    fun emptyFileYieldsStarterSetRatherThanThrowing() {
        file.writeBytes(ByteArray(0))

        val loaded = FileDataStore(file).load()
        assertTrue(loaded.reminders.isNotEmpty())
    }

    /**
     * A first launch must write the starter set to disk immediately. Without
     * this the file stays absent until the user changes something, so every
     * relaunch reseeds `createdAt` and the interval anchors slide forward.
     */
    @Test
    fun firstLaunchPersistsStarterSetSoAnchorsSurviveRelaunch() {
        val store = FileDataStore(file)
        assertFalse(store.hasPersistedData)

        val first = ReminderEngine(store)
        assertTrue(store.hasPersistedData, "Starting with no data file should write one")
        val originalAnchors = first.reminders.map { it.createdAt.toEpochMilli() }.sorted()

        // A second launch against the same file must reuse the stored anchors.
        val second = ReminderEngine(FileDataStore(store.file))
        val reloadedAnchors = second.reminders.map { it.createdAt.toEpochMilli() }.sorted()

        assertEquals(originalAnchors.size, reloadedAnchors.size)
        for ((original, reloaded) in originalAnchors.zip(reloadedAnchors)) {
            assertTrue(abs(original - reloaded) <= 1, "$original != $reloaded")
        }
    }

    // MARK: Corruption

    @Test
    fun corruptFileThrowsSoTheEngineCanFallBack() {
        file.writeText("{ this is not json")

        assertFailsWith<DataFormatException> { FileDataStore(file).load() }
    }

    /**
     * An unreadable file must be preserved before the fallback path can
     * overwrite it, so the user's data survives a decode bug.
     */
    @Test
    fun corruptFileIsBackedUpBeforeFallback() {
        val corruptBytes = "{ this is not json".toByteArray()
        file.writeBytes(corruptBytes)
        val store = FileDataStore(file)

        assertFailsWith<DataFormatException> { store.load() }

        assertContentEquals(
            corruptBytes, store.corruptBackup.readBytes(), "The original bytes are kept intact",
        )

        // The fallback overwrite must not touch the backup.
        store.save(AppData(reminders = DefaultReminders.starterSet()))
        assertContentEquals(corruptBytes, store.corruptBackup.readBytes())
    }

    /** The defaults are saved next, and must not be saved over the user's file. */
    @Test
    fun aFileThatCannotBeReadIsMovedAside() {
        val store = FileDataStore(file)
        store.save(AppData(reminders = listOf(Reminder(title = "Mine", schedule = Schedule.Interval(20)))))
        val bytes = file.readBytes()
        assertTrue(file.setReadable(false))

        ReminderEngine(store).persist()

        assertTrue(store.corruptBackup.setReadable(true))
        assertContentEquals(bytes, store.corruptBackup.readBytes())
        assertTrue(store.load().reminders.none { it.title == "Mine" })
    }

    /**
     * The engine must start with defaults rather than crashing when the file
     * on disk is unreadable.
     */
    @Test
    fun engineRecoversFromCorruptFile() {
        file.writeText("not json at all")

        val engine = ReminderEngine(FileDataStore(file))
        assertTrue(engine.reminders.isNotEmpty(), "Falls back to the starter set")
    }

    // MARK: Writes

    @Test
    fun saveOverwritesPreviousContents() {
        val store = FileDataStore(file)
        store.save(titled("First", 10))
        store.save(titled("Second", 10))

        assertEquals(listOf("Second"), store.load().reminders.map { it.title })
    }

    @Test
    fun saveCreatesMissingDirectory() {
        val nested = File(directory, "a/b/c/data.json")

        FileDataStore(nested).save(titled("Deep", 5))
        assertTrue(nested.exists())
    }

    @Test
    fun schemaVersionIsRecorded() {
        val store = FileDataStore(file)
        store.save(AppData())
        assertEquals(AppData.CURRENT_SCHEMA_VERSION, store.load().schemaVersion)
    }

    /** Data is written as plain local JSON: no network, no cloud. */
    @Test
    fun dataIsStoredAsReadableLocalJson() {
        val store = FileDataStore(file)
        store.save(titled("Local Only", 30))

        val raw = store.file.readText()
        assertTrue("Local Only" in raw)
        assertTrue("schemaVersion" in raw)
    }

    /**
     * The Swift test also pins the folder. Here the app supplies that, from
     * its private files directory; the core only names the file.
     */
    @Test
    fun defaultFileNameIsTheOneEveryPlatformUses() {
        assertEquals("data.json", FileDataStore.FILE_NAME)
    }
}
