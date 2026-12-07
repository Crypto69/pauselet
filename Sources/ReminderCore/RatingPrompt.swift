import Foundation

/// When Pauselet may ask for a rating in the store it was installed from.
///
/// The question itself is the system's own sheet (StoreKit on the Mac and
/// iOS), which the app can request but never see: not whether it appeared,
/// not what was answered. Apple shows it at most three times a year and the
/// App Store guidelines forbid an app drawing its own, so the only thing
/// decided here is *when to request it*, and the answer is "rarely, and only
/// to someone the app is evidently working for".
///
/// The moment is chosen by the caller: straight after the person presses
/// Done on a takeover, when an exercise session or a Critical break has just
/// been finished. Not when a takeover finishes by itself, which may be on an
/// empty desk; never while a reminder is demanding attention; and never from
/// a notification, where there is no app on screen to show it in.
public enum RatingPrompt {
    /// Completed reminders in History before the first request.
    public static let minimumCompletions = 20

    /// Different days those completions must fall on. Twenty ticks in one
    /// afternoon is someone trying the app; five days is someone using it.
    public static let minimumActiveDays = 5

    /// Days between two requests, whatever the version. Apple's own ceiling
    /// is three sheets in 365 days; this stays inside it without help.
    public static let minimumDaysBetweenAsks = 120

    /// How long after the takeover closes before the request is made, so the
    /// screen is handed back first and the sheet arrives on its own.
    public static let delayAfterTakeover: TimeInterval = 1.5

    /// What has been asked so far. Kept outside `data.json`: it is not the
    /// user's data, and it belongs to this install rather than to a backup.
    public struct Record: Equatable, Sendable {
        /// The app version that last requested a rating.
        public var lastAskedVersion: String?
        public var lastAskedAt: Date?

        public init(lastAskedVersion: String? = nil, lastAskedAt: Date? = nil) {
            self.lastAskedVersion = lastAskedVersion
            self.lastAskedAt = lastAskedAt
        }
    }

    /// Whether to request a rating now, given History and what was asked
    /// before.
    ///
    /// All of: enough completed reminders, spread over enough days; this
    /// version has not asked yet; and the last request, by any version, was
    /// long enough ago.
    public static func shouldAsk(
        record: Record,
        version: String,
        events: [ReminderEvent],
        now: Date,
        calendar: Calendar = .current
    ) -> Bool {
        if let lastVersion = record.lastAskedVersion, lastVersion == version {
            return false
        }
        if let lastAsked = record.lastAskedAt {
            // A stamp in the future (the clock was moved) counts as "just
            // asked": waiting is the safe side to err on.
            let gap = TimeInterval(minimumDaysBetweenAsks) * 86_400
            if now.timeIntervalSince(lastAsked) < gap { return false }
        }

        var completions = 0
        var days = Set<Date>()
        for event in events where event.outcome == .completed && event.date <= now {
            completions += 1
            days.insert(calendar.startOfDay(for: event.date))
        }
        return completions >= minimumCompletions && days.count >= minimumActiveDays
    }
}

/// Holds the rule and its record for one running app. The shell calls
/// `takeoverFinished` when a takeover ends in Done, and is called back a
/// moment later if the store should be asked.
///
/// The request is recorded when it is made, not when it is decided: it may
/// be called off in between (another takeover came up, the app left the
/// foreground), and only a request that was really made should use up this
/// version's turn.
@MainActor
public final class RatingPrompter {
    public enum Mode: Equatable, Sendable {
        /// This build never asks: it did not come from a store.
        case off
        /// Asks when `RatingPrompt.shouldAsk` says so.
        case whenEarned
        /// Asks after every finished takeover, for testing the sheet.
        case always
    }

    public let mode: Mode
    private let version: String
    private let defaults: UserDefaults
    private let now: () -> Date
    private let calendar: Calendar
    private var pending: Task<Void, Never>?

    static let versionKey = "RatingPromptLastAskedVersion"
    static let dateKey = "RatingPromptLastAskedAt"

    public init(
        mode: Mode,
        version: String,
        defaults: UserDefaults = .standard,
        now: @escaping () -> Date = Date.init,
        calendar: Calendar = .current
    ) {
        self.mode = mode
        self.version = version
        self.defaults = defaults
        self.now = now
        self.calendar = calendar
    }

    /// The mode for this launch. `PAUSELET_RATING_PROMPT=off` silences a
    /// store build; `=always` makes any build request the sheet after every
    /// finished takeover, which is how it is tested: in a development build
    /// the system always shows it, and nothing is submitted.
    public static func mode(
        isStoreBuild: Bool,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> Mode {
        switch environment["PAUSELET_RATING_PROMPT"]?
            .trimmingCharacters(in: .whitespaces).lowercased() {
        case "off": return .off
        case "always": return .always
        default: return isStoreBuild ? .whenEarned : .off
        }
    }

    public var record: RatingPrompt.Record {
        RatingPrompt.Record(
            lastAskedVersion: defaults.string(forKey: Self.versionKey),
            lastAskedAt: defaults.object(forKey: Self.dateKey) as? Date
        )
    }

    /// Whether a takeover that just ended in Done should be followed by a
    /// rating request.
    public func shouldAsk(events: [ReminderEvent]) -> Bool {
        switch mode {
        case .off: return false
        case .always: return true
        case .whenEarned:
            return RatingPrompt.shouldAsk(
                record: record, version: version, events: events,
                now: now(), calendar: calendar
            )
        }
    }

    /// The request is being made now: this version has had its turn.
    public func recordAsked() {
        defaults.set(version, forKey: Self.versionKey)
        defaults.set(now(), forKey: Self.dateKey)
    }

    /// Whether a request is waiting out its delay or being made. Tests wait
    /// on this rather than on a fixed sleep.
    public var isWaiting: Bool { pending != nil }

    /// A takeover was just finished with Done and nothing is queued behind
    /// it. If the rating has been earned, `ask` is called once the screen has
    /// had `delay` seconds to be handed back, unless `isInterrupted` says a
    /// reminder is on screen again or the app is no longer in front.
    ///
    /// `ask` answers whether the request really reached the store. Only then
    /// is it recorded: a request called off, or one the shell could not
    /// make, leaves the turn for the next finished takeover.
    public func takeoverFinished(
        events: [ReminderEvent],
        after delay: TimeInterval = RatingPrompt.delayAfterTakeover,
        unless isInterrupted: @escaping @MainActor () -> Bool = { false },
        ask: @escaping @MainActor () async -> Bool
    ) {
        guard pending == nil, shouldAsk(events: events) else { return }
        pending = Task { @MainActor [weak self] in
            if delay > 0 {
                try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            }
            if !isInterrupted(), await ask() {
                self?.recordAsked()
            }
            self?.pending = nil
        }
    }
}
