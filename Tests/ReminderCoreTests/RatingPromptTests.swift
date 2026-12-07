import XCTest
@testable import ReminderCore

/// When the app may ask for a store rating: only of someone who has really
/// used it, once per version, and months apart.
@MainActor
final class RatingPromptTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_770_000_000)
    private var calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }()

    private let reminderID = UUID()

    private func event(
        _ outcome: ReminderEvent.Outcome, daysAgo: Double
    ) -> ReminderEvent {
        ReminderEvent(
            reminderID: reminderID, reminderTitle: "Tilt Back",
            date: now.addingTimeInterval(-daysAgo * 86_400), outcome: outcome
        )
    }

    /// `count` completions spread evenly over the last `days` days.
    private func completions(_ count: Int, overDays days: Int) -> [ReminderEvent] {
        (0..<count).map { event(.completed, daysAgo: Double($0 % days) + 0.25) }
    }

    private func shouldAsk(
        _ record: RatingPrompt.Record = .init(),
        version: String = "1.5.0",
        events: [ReminderEvent]
    ) -> Bool {
        RatingPrompt.shouldAsk(
            record: record, version: version, events: events, now: now, calendar: calendar
        )
    }

    // MARK: - Earning it

    func testAsksOnceTheAppHasBeenUsedEnough() {
        XCTAssertTrue(shouldAsk(events: completions(20, overDays: 5)))
    }

    func testANewInstallIsNotAsked() {
        XCTAssertFalse(shouldAsk(events: []))
    }

    func testNineteenCompletionsAreNotEnough() {
        XCTAssertFalse(shouldAsk(events: completions(19, overDays: 7)))
    }

    /// Twenty ticks in one afternoon is a trial, not a habit.
    func testCompletionsMustFallOnFiveDifferentDays() {
        XCTAssertFalse(shouldAsk(events: completions(40, overDays: 4)))
        XCTAssertTrue(shouldAsk(events: completions(40, overDays: 5)))
    }

    func testOnlyCompletionsCount() {
        var events = completions(19, overDays: 6)
        for outcome in [ReminderEvent.Outcome.fired, .snoozed, .dismissed, .missed] {
            events += (0..<10).map { self.event(outcome, daysAgo: Double($0)) }
        }
        XCTAssertFalse(shouldAsk(events: events))
        events.append(event(.completed, daysAgo: 0.1))
        XCTAssertTrue(shouldAsk(events: events))
    }

    /// History stamped after "now" (the clock was moved back) proves nothing.
    func testCompletionsInTheFutureAreIgnored() {
        let future = (0..<30).map { event(.completed, daysAgo: -Double($0 + 1)) }
        XCTAssertFalse(shouldAsk(events: future))
    }

    // MARK: - Not nagging

    func testAVersionAsksOnlyOnce() {
        let record = RatingPrompt.Record(
            lastAskedVersion: "1.5.0", lastAskedAt: now.addingTimeInterval(-400 * 86_400)
        )
        XCTAssertFalse(shouldAsk(record, version: "1.5.0", events: completions(60, overDays: 30)))
        XCTAssertTrue(shouldAsk(record, version: "1.5.1", events: completions(60, overDays: 30)))
    }

    func testANewVersionStillWaitsOutTheGap() {
        let events = completions(60, overDays: 30)
        let day: TimeInterval = 86_400
        let recent = RatingPrompt.Record(
            lastAskedVersion: "1.4.0", lastAskedAt: now.addingTimeInterval(-119 * day)
        )
        XCTAssertFalse(shouldAsk(recent, events: events))
        let longAgo = RatingPrompt.Record(
            lastAskedVersion: "1.4.0", lastAskedAt: now.addingTimeInterval(-120 * day)
        )
        XCTAssertTrue(shouldAsk(longAgo, events: events))
    }

    /// Three requests a year is Apple's ceiling; the gap alone keeps to it.
    func testTheGapAllowsAtMostThreeRequestsAYear() {
        XCTAssertGreaterThanOrEqual(RatingPrompt.minimumDaysBetweenAsks * 3, 360)
    }

    func testAnAskStampedInTheFutureCountsAsJustAsked() {
        let record = RatingPrompt.Record(
            lastAskedVersion: "1.4.0", lastAskedAt: now.addingTimeInterval(10 * 86_400)
        )
        XCTAssertFalse(shouldAsk(record, events: completions(60, overDays: 30)))
    }

    // MARK: - The prompter

    private func makeDefaults() -> UserDefaults {
        let name = "RatingPromptTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        return defaults
    }

    func testRecordingAnAskUsesUpTheVersionsTurn() {
        let defaults = makeDefaults()
        var clock = now
        let prompter = RatingPrompter(
            mode: .whenEarned, version: "1.5.0", defaults: defaults,
            now: { clock }, calendar: calendar
        )
        let events = completions(30, overDays: 10)
        XCTAssertTrue(prompter.shouldAsk(events: events))

        prompter.recordAsked()
        XCTAssertEqual(
            prompter.record, RatingPrompt.Record(lastAskedVersion: "1.5.0", lastAskedAt: now)
        )
        XCTAssertFalse(prompter.shouldAsk(events: events))

        // The next version reads the same record, and waits out the gap.
        let next = RatingPrompter(
            mode: .whenEarned, version: "1.6.0", defaults: defaults,
            now: { clock }, calendar: calendar
        )
        XCTAssertFalse(next.shouldAsk(events: events))
        clock = now.addingTimeInterval(121 * 86_400)
        XCTAssertTrue(next.shouldAsk(events: events + completions(5, overDays: 5)))
    }

    // MARK: - After a takeover

    /// Waits until the prompter has finished with its request, with a
    /// ceiling far above anything a busy CI runner needs. No fixed sleep:
    /// the outcome is waited for, not guessed.
    private func settle(_ prompter: RatingPrompter, file: StaticString = #filePath, line: UInt = #line) async {
        let deadline = Date().addingTimeInterval(5)
        while prompter.isWaiting, Date() < deadline {
            try? await Task.sleep(nanoseconds: 5_000_000)
        }
        XCTAssertFalse(prompter.isWaiting, "the request never finished", file: file, line: line)
    }

    func testAFinishedTakeoverAsksAMomentLaterAndOnlyOnce() async {
        let prompter = RatingPrompter(
            mode: .whenEarned, version: "1.5.0", defaults: makeDefaults(),
            now: { self.now }, calendar: calendar
        )
        let events = completions(30, overDays: 10)
        var asked = 0

        prompter.takeoverFinished(events: events, after: 0) { asked += 1; return true }
        // Never in the same breath as the takeover closing.
        XCTAssertEqual(asked, 0)
        XCTAssertNil(prompter.record.lastAskedVersion)
        await settle(prompter)
        XCTAssertEqual(asked, 1)
        XCTAssertEqual(prompter.record.lastAskedVersion, "1.5.0")

        prompter.takeoverFinished(events: events, after: 0) { asked += 1; return true }
        await settle(prompter)
        XCTAssertEqual(asked, 1)
    }

    func testNothingIsAskedBeforeItIsEarned() async {
        let prompter = RatingPrompter(
            mode: .whenEarned, version: "1.5.0", defaults: makeDefaults(),
            now: { self.now }, calendar: calendar
        )
        var asked = 0
        prompter.takeoverFinished(events: completions(5, overDays: 5), after: 0) { asked += 1; return true }
        await settle(prompter)
        XCTAssertEqual(asked, 0)
    }

    /// Another reminder came up during the pause, or the app left the
    /// foreground: nothing is asked, and the version keeps its turn.
    func testAnInterruptionCallsItOffWithoutSpendingTheTurn() async {
        let prompter = RatingPrompter(
            mode: .whenEarned, version: "1.5.0", defaults: makeDefaults(),
            now: { self.now }, calendar: calendar
        )
        let events = completions(30, overDays: 10)
        var asked = 0
        var interrupted = true

        prompter.takeoverFinished(events: events, after: 0, unless: { interrupted }) { asked += 1; return true }
        await settle(prompter)
        XCTAssertEqual(asked, 0)
        XCTAssertNil(prompter.record.lastAskedVersion)

        interrupted = false
        prompter.takeoverFinished(events: events, after: 0, unless: { interrupted }) { asked += 1; return true }
        await settle(prompter)
        XCTAssertEqual(asked, 1)
    }

    /// The shell could not put the question on screen: not recorded, so the
    /// next finished takeover tries again.
    func testARequestThatCouldNotBeMadeIsNotRecorded() async {
        let prompter = RatingPrompter(
            mode: .whenEarned, version: "1.5.0", defaults: makeDefaults(),
            now: { self.now }, calendar: calendar
        )
        let events = completions(30, overDays: 10)
        var attempts = 0

        prompter.takeoverFinished(events: events, after: 0) { attempts += 1; return false }
        await settle(prompter)
        XCTAssertEqual(attempts, 1)
        XCTAssertNil(prompter.record.lastAskedVersion)

        prompter.takeoverFinished(events: events, after: 0) { attempts += 1; return true }
        await settle(prompter)
        XCTAssertEqual(attempts, 2)
        XCTAssertEqual(prompter.record.lastAskedVersion, "1.5.0")
    }

    func testTwoTakeoversInARowAskOnce() async {
        let prompter = RatingPrompter(mode: .always, version: "1.5.0", defaults: makeDefaults())
        var asked = 0
        prompter.takeoverFinished(events: [], after: 0.02) { asked += 1; return true }
        prompter.takeoverFinished(events: [], after: 0.02) { asked += 1; return true }
        await settle(prompter)
        XCTAssertEqual(asked, 1)
    }

    // MARK: - Modes

    func testOffNeverAsksAndAlwaysAlwaysDoes() {
        let events = completions(30, overDays: 10)
        let off = RatingPrompter(mode: .off, version: "1.5.0", defaults: makeDefaults())
        XCTAssertFalse(off.shouldAsk(events: events))

        let always = RatingPrompter(mode: .always, version: "1.5.0", defaults: makeDefaults())
        XCTAssertTrue(always.shouldAsk(events: []))
        always.recordAsked()
        XCTAssertTrue(always.shouldAsk(events: []))
    }

    func testOnlyAStoreBuildAsksUnlessTheEnvironmentSaysOtherwise() {
        XCTAssertEqual(RatingPrompter.mode(isStoreBuild: true, environment: [:]), .whenEarned)
        XCTAssertEqual(RatingPrompter.mode(isStoreBuild: false, environment: [:]), .off)
        XCTAssertEqual(
            RatingPrompter.mode(isStoreBuild: true, environment: ["PAUSELET_RATING_PROMPT": "off"]),
            .off
        )
        XCTAssertEqual(
            RatingPrompter.mode(
                isStoreBuild: false, environment: ["PAUSELET_RATING_PROMPT": " Always "]
            ),
            .always
        )
        XCTAssertEqual(
            RatingPrompter.mode(isStoreBuild: false, environment: ["PAUSELET_RATING_PROMPT": "yes"]),
            .off
        )
    }
}
