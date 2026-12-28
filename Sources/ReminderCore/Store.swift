import Foundation

/// The on-disk shape of everything the app persists.
public struct AppData: Codable, Equatable, Sendable {
    /// Bumped when the on-disk format changes, so migrations have something to
    /// branch on.
    public var schemaVersion: Int
    public var reminders: [Reminder]
    public var settings: Settings
    public var events: [ReminderEvent]

    public static let currentSchemaVersion = 1

    public init(
        schemaVersion: Int = AppData.currentSchemaVersion,
        reminders: [Reminder] = [],
        settings: Settings = Settings(),
        events: [ReminderEvent] = []
    ) {
        self.schemaVersion = schemaVersion
        self.reminders = reminders
        self.settings = settings
        self.events = events
    }
}

/// Thrown by `DataStoring.load()` when there is data but it cannot be read at
/// the moment, as opposed to being damaged.
public struct UnreadableDataError: Error {
    public let underlying: Error

    public init(underlying: Error) {
        self.underlying = underlying
    }
}

/// Abstracts the filesystem so tests can run against a temp directory.
public protocol DataStoring: AnyObject {
    func load() throws -> AppData
    func save(_ data: AppData) throws
    /// Whether anything has actually been written yet. Lets the engine tell a
    /// genuine first launch from a returning one, so it can persist the starter
    /// set once rather than reseeding timing anchors on every launch.
    var hasPersistedData: Bool { get }
}

/// Persists `AppData` as pretty-printed JSON in a single local file.
///
/// Everything stays on this machine — there is no network path out of this
/// type, by design.
public final class FileDataStore: DataStoring, @unchecked Sendable {
    public let fileURL: URL
    private let queue = DispatchQueue(label: "com.reminder.filedatastore")
    /// The file was there but `load()` could not read it, so what comes to be
    /// saved is not what was in it. Only touched on `queue`.
    private var isUnread = false

    /// The folder the app stores data in, under Application Support.
    static let directoryName = "Pauselet"

    /// What that folder was called before the app was renamed. Data found here
    /// is moved across once; see `migrateLegacyDirectoryIfNeeded`.
    static let legacyDirectoryName = "Reminder"

    /// The default location: `~/Library/Application Support/Pauselet/data.json`.
    public static func defaultFileURL(
        fileManager: FileManager = .default
    ) throws -> URL {
        let base = try fileManager.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        )
        let directory = base.appendingPathComponent(directoryName, isDirectory: true)
        try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        migrateLegacyDirectoryIfNeeded(into: directory, base: base, fileManager: fileManager)
        return directory.appendingPathComponent("data.json")
    }

    /// Moves data written under the app's old name into the current folder.
    ///
    /// The rename to Pauselet would otherwise orphan every existing install:
    /// the app would find no file, fall back to the starter set, and the user's
    /// reminders and history would look deleted. Copying rather than moving
    /// leaves the old folder untouched as a safety net.
    ///
    /// Only ever runs when the new folder has no data of its own, so it cannot
    /// overwrite newer state with older.
    static func migrateLegacyDirectoryIfNeeded(
        into directory: URL,
        base: URL,
        fileManager: FileManager
    ) {
        let destination = directory.appendingPathComponent("data.json")
        guard !fileManager.fileExists(atPath: destination.path) else { return }

        let legacy = base
            .appendingPathComponent(legacyDirectoryName, isDirectory: true)
            .appendingPathComponent("data.json")
        guard fileManager.fileExists(atPath: legacy.path) else { return }

        try? fileManager.copyItem(at: legacy, to: destination)
    }

    public init(fileURL: URL) {
        self.fileURL = fileURL
    }

    public var hasPersistedData: Bool {
        guard let size = try? FileManager.default
            .attributesOfItem(atPath: fileURL.path)[.size] as? Int else { return false }
        return size > 0
    }

    public convenience init(fileManager: FileManager = .default) throws {
        self.init(fileURL: try FileDataStore.defaultFileURL(fileManager: fileManager))
    }

    private static func makeEncoder() -> JSONEncoder {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        // Whole seconds since 1970.
        //
        // ISO8601 was tried first and silently truncated fractional seconds,
        // which rounded `lastFiredAt` on every save/load cycle. Raw
        // `.secondsSince1970` keeps the fraction but loses the low bits of the
        // Double in the JSON round trip, so a reloaded `Reminder` compared
        // unequal to the one just written even though both printed the same.
        //
        // Rounding to whole seconds makes the round trip exact. Nothing in a
        // reminder app schedules on sub-second boundaries, so the precision is
        // not worth the surprise.
        encoder.dateEncodingStrategy = .custom { date, encoder in
            var container = encoder.singleValueContainer()
            try container.encode(date.timeIntervalSince1970.rounded())
        }
        return encoder
    }

    private static func makeDecoder() -> JSONDecoder {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { decoder in
            let container = try decoder.singleValueContainer()
            let seconds = try container.decode(Double.self)
            return Date(timeIntervalSince1970: seconds.rounded())
        }
        return decoder
    }

    /// Rounds every date in `data` to whole seconds, matching what a save/load
    /// cycle produces. The engine stamps this on values it holds in memory so
    /// they stay equal to what is on disk.
    public static func normalizingDates(_ data: AppData) -> AppData {
        var copy = data
        copy.reminders = data.reminders.map { reminder in
            var reminder = reminder
            reminder.createdAt = reminder.createdAt.roundedToSecond
            reminder.lastFiredAt = reminder.lastFiredAt?.roundedToSecond
            reminder.lastAcknowledgedAt = reminder.lastAcknowledgedAt?.roundedToSecond
            reminder.snoozedUntil = reminder.snoozedUntil?.roundedToSecond
            return reminder
        }
        copy.events = data.events.map { event in
            var event = event
            event.date = event.date.roundedToSecond
            return event
        }
        copy.settings.pausedUntil = data.settings.pausedUntil?.roundedToSecond
        copy.settings.pausedAt = data.settings.pausedAt?.roundedToSecond
        return copy
    }

    /// Where an unreadable data file is preserved before the engine's fallback
    /// path overwrites it with defaults.
    public var corruptBackupURL: URL {
        fileURL.deletingPathExtension().appendingPathExtension("corrupt.json")
    }

    public func load() throws -> AppData {
        try queue.sync {
            guard FileManager.default.fileExists(atPath: fileURL.path) else {
                isUnread = false
                return AppData(reminders: DefaultReminders.starterSet())
            }
            let raw: Data
            do {
                raw = try Data(contentsOf: fileURL)
            } catch {
                isUnread = true
                throw UnreadableDataError(underlying: error)
            }
            isUnread = false
            guard !raw.isEmpty else {
                return AppData(reminders: DefaultReminders.starterSet())
            }
            do {
                return try Self.makeDecoder().decode(AppData.self, from: raw)
            } catch {
                // The engine reacts to an unreadable file by starting from the
                // defaults, and its next persist overwrites this file. Keep
                // the bytes around first, so a decode bug degrades into a
                // recoverable incident instead of silently destroying every
                // reminder the user configured.
                try? FileManager.default.removeItem(at: corruptBackupURL)
                try? FileManager.default.copyItem(at: fileURL, to: corruptBackupURL)
                throw error
            }
        }
    }

    public func save(_ data: AppData) throws {
        try queue.sync {
            if isUnread { try makeWayForUnreadFile() }
            let encoded = try Self.makeEncoder().encode(Self.normalizingDates(data))
            let directory = fileURL.deletingLastPathComponent()
            try FileManager.default.createDirectory(
                at: directory, withIntermediateDirectories: true
            )
            // Atomic write: a crash mid-save must not leave a truncated file
            // that loses every reminder the user configured.
            try encoded.write(to: fileURL, options: .atomic)
        }
    }

    /// Keeps the starter set from replacing a file nobody has managed to read.
    /// Throws, so that nothing is saved, when the file can be read after all:
    /// the engine's next tick loads it. Otherwise moves it aside, to be
    /// recovered by hand, so that the app can go on saving.
    private func makeWayForUnreadFile() throws {
        do {
            _ = try Data(contentsOf: fileURL)
        } catch {
            #if os(iOS)
            // Protected until the first unlock after a restart. That passes,
            // so the file stays where it is.
            throw UnreadableDataError(underlying: error)
            #else
            try? FileManager.default.removeItem(at: corruptBackupURL)
            try FileManager.default.moveItem(at: fileURL, to: corruptBackupURL)
            isUnread = false
            return
            #endif
        }
        throw CocoaError(.fileWriteFileExists)
    }
}

/// An in-memory store for tests and previews.
public final class InMemoryDataStore: DataStoring, @unchecked Sendable {
    public private(set) var data: AppData
    public private(set) var saveCount = 0

    public init(data: AppData = AppData()) {
        self.data = data
    }

    public var hasPersistedData: Bool { saveCount > 0 }

    public func load() throws -> AppData { data }

    public func save(_ data: AppData) throws {
        self.data = data
        saveCount += 1
    }
}

/// The reminders a brand-new install starts with.
public enum DefaultReminders {
    /// Pressure relief and movement prompts, plus a couple of general examples
    /// so the concept of priority tiers is visible immediately.
    public static func starterSet(now: Date = Date()) -> [Reminder] {
        [
            Reminder(
                title: "Tilt Back",
                message: "Tilt your chair back for 5 minutes. Stop working and listen to calming music.",
                schedule: .interval(minutes: 60),
                priority: .critical,
                symbolName: "figure.seated.side",
                activityDurationSeconds: 5 * 60,
                createdAt: now
            ),
            Reminder(
                title: "Weight Shift",
                message: "Activate your glutes and redistribute your weight.",
                schedule: .interval(minutes: 20),
                priority: .subtle,
                symbolName: "arrow.up.and.down.circle",
                createdAt: now
            ),
            Reminder(
                title: "Drink Water",
                message: "Have a drink of water.",
                schedule: .interval(minutes: 60),
                priority: .normal,
                symbolName: "drop.fill",
                createdAt: now
            ),
            Reminder(
                title: "Stretch & Range of Motion",
                message: "Run through your physio stretches.",
                schedule: .dailyAt(hour: 17, minute: 0, dayInterval: 2),
                priority: .important,
                symbolName: "figure.flexibility",
                activityDurationSeconds: 10 * 60,
                isEnabledDefault: false,
                createdAt: now
            ),
        ]
    }
}

private extension Reminder {
    /// Convenience for the starter set: some examples ship switched off so the
    /// user opts in rather than being surprised by them.
    init(
        title: String,
        message: String,
        schedule: Schedule,
        priority: Priority,
        symbolName: String,
        activityDurationSeconds: Int? = nil,
        isEnabledDefault: Bool,
        createdAt: Date
    ) {
        self.init(
            title: title,
            message: message,
            schedule: schedule,
            priority: priority,
            isEnabled: isEnabledDefault,
            symbolName: symbolName,
            activityDurationSeconds: activityDurationSeconds,
            createdAt: createdAt
        )
    }
}

extension Date {
    /// The date rounded to a whole second, matching the on-disk precision.
    var roundedToSecond: Date {
        Date(timeIntervalSince1970: timeIntervalSince1970.rounded())
    }
}
