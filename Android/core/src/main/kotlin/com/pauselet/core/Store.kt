package com.pauselet.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant

/** The on-disk shape of everything the app persists. */
data class AppData(
    /**
     * Bumped when the on-disk format changes, so migrations have something to
     * branch on.
     */
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val reminders: List<Reminder> = emptyList(),
    val settings: Settings = Settings(),
    val events: List<ReminderEvent> = emptyList(),
) {
    /**
     * Every date rounded to whole seconds, matching what a save/load cycle
     * produces, so values held in memory stay equal to what is on disk.
     */
    fun withNormalizedDates(): AppData = copy(
        reminders = reminders.map {
            it.copy(
                createdAt = it.createdAt.roundedToSecond(),
                lastFiredAt = it.lastFiredAt?.roundedToSecond(),
                lastAcknowledgedAt = it.lastAcknowledgedAt?.roundedToSecond(),
                snoozedUntil = it.snoozedUntil?.roundedToSecond(),
            )
        },
        settings = settings.copy(
            pausedUntil = settings.pausedUntil?.roundedToSecond(),
            pausedAt = settings.pausedAt?.roundedToSecond(),
        ),
        events = events.map {
            val rounded = it.date.roundedToSecond()
            if (rounded == it.date) it else it.copy(date = rounded)
        },
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/** Abstracts the filesystem so tests can run in memory. */
interface DataStoring {
    /** Throws when what is stored cannot be read. */
    fun load(): AppData

    /** Throws when it cannot be written. */
    fun save(data: AppData)

    /**
     * Whether anything has actually been written yet. Lets the engine tell a
     * genuine first launch from a returning one.
     */
    val hasPersistedData: Boolean
}

/**
 * Persists [AppData] as pretty-printed JSON in a single local file, in the
 * same format the Mac, iPhone and Windows apps use.
 */
class FileDataStore(val file: File) : DataStoring {
    private val lock = Any()

    override val hasPersistedData: Boolean get() = file.length() > 0

    /**
     * Where an unreadable data file is preserved before the engine's fallback
     * overwrites it with defaults.
     */
    val corruptBackup: File
        get() = File(file.parentFile, file.nameWithoutExtension + ".corrupt.json")

    override fun load(): AppData = synchronized(lock) {
        if (!hasPersistedData) return AppData(reminders = DefaultReminders.starterSet())
        val raw = try {
            file.readBytes()
        } catch (_: IOException) {
            // Tried once more. If it still cannot be read, it is moved out of
            // the way of the defaults that are about to be saved.
            try {
                file.readBytes()
            } catch (error: IOException) {
                file.renameTo(corruptBackup)
                throw error
            }
        }
        try {
            AppDataJson.decode(raw)
        } catch (error: DataFormatException) {
            // The engine reacts to an unreadable file by starting from the
            // defaults, and its next persist overwrites this file. Keep the
            // bytes first, so a decode bug degrades into a recoverable
            // incident instead of destroying every reminder.
            val _ = runCatching { file.copyTo(corruptBackup, overwrite = true) }
            throw error
        }
    }

    override fun save(data: AppData): Unit = synchronized(lock) {
        writeAtomically(file, AppDataJson.encode(data.withNormalizedDates()))
    }

    companion object {
        const val FILE_NAME = "data.json"

        /**
         * Written whole or not at all: a crash mid-save must not leave a
         * truncated file that loses every reminder the user configured.
         */
        @Throws(IOException::class)
        fun writeAtomically(file: File, bytes: ByteArray) {
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(temporary).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(
                temporary.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )
        }
    }
}

/** An in-memory store for tests, and for a device whose storage is unwritable. */
class InMemoryDataStore(var data: AppData = AppData()) : DataStoring {
    var saveCount = 0
        private set

    override val hasPersistedData: Boolean get() = saveCount > 0

    override fun load(): AppData = data

    override fun save(data: AppData) {
        this.data = data
        saveCount += 1
    }
}

/** The reminders a brand-new install starts with. */
object DefaultReminders {
    /**
     * Pressure relief and movement prompts, plus a couple of general examples
     * so the concept of priority tiers is visible immediately.
     */
    fun starterSet(now: Instant = Instant.now()): List<Reminder> = listOf(
        Reminder(
            title = "Tilt Back",
            message = "Tilt your chair back for 5 minutes. Stop working and listen to calming music.",
            schedule = Schedule.Interval(60),
            priority = Priority.CRITICAL,
            symbolName = "figure.seated.side",
            activityDurationSeconds = 5 * 60,
            createdAt = now,
        ),
        Reminder(
            title = "Weight Shift",
            message = "Activate your glutes and redistribute your weight.",
            schedule = Schedule.Interval(20),
            priority = Priority.SUBTLE,
            symbolName = "arrow.up.and.down.circle",
            createdAt = now,
        ),
        Reminder(
            title = "Drink Water",
            message = "Have a drink of water.",
            schedule = Schedule.Interval(60),
            priority = Priority.NORMAL,
            symbolName = "drop.fill",
            createdAt = now,
        ),
        // Ships switched off, so the user opts in rather than being surprised.
        Reminder(
            title = "Stretch & Range of Motion",
            message = "Run through your physio stretches.",
            schedule = Schedule.DailyAt(hour = 17, minute = 0, dayInterval = 2),
            priority = Priority.IMPORTANT,
            isEnabled = false,
            symbolName = "figure.flexibility",
            activityDurationSeconds = 10 * 60,
            createdAt = now,
        ),
    )
}
