import XCTest
import ReminderCore
@testable import ReminderApp

/// The Mac's side of the rating request: only the App Store build asks, only
/// after the screen has been handed back, and never over another reminder.
@MainActor
final class RatingRequestTests: XCTestCase {
    private func makeDefaults() -> UserDefaults {
        let name = "RatingRequestTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        return defaults
    }

    /// Enough History to have earned a request: 30 completions over 10 days.
    private var earned: [ReminderEvent] {
        let id = UUID()
        return (0..<30).map {
            ReminderEvent(
                reminderID: id, reminderTitle: "Tilt Back",
                date: Date().addingTimeInterval(-Double($0 % 10) * 86_400 - 60),
                outcome: .completed
            )
        }
    }

    private func settle() async {
        for _ in 0..<20 { await Task.yield() }
        try? await Task.sleep(nanoseconds: 50_000_000)
    }

    func testAFinishedTakeoverAsksTheStoreOnceItIsEarned() async {
        let prompter = RatingPrompter(mode: .whenEarned, version: "1.5.0", defaults: makeDefaults())
        var asked = 0
        let rating = RatingRequest(prompter: prompter) { asked += 1; return true }

        rating.takeoverFinished(events: Array(earned.prefix(5)), after: 0)
        await settle()
        XCTAssertEqual(asked, 0)

        rating.takeoverFinished(events: earned, after: 0)
        // Not in the same breath as the takeover closing.
        XCTAssertEqual(asked, 0)
        await settle()
        XCTAssertEqual(asked, 1)
        XCTAssertEqual(prompter.record.lastAskedVersion, "1.5.0")
    }

    /// Another reminder came up during the pause: no sheet over it.
    func testAReminderOnScreenCallsItOff() async {
        let prompter = RatingPrompter(mode: .whenEarned, version: "1.5.0", defaults: makeDefaults())
        var asked = 0
        var busy = true
        let rating = RatingRequest(prompter: prompter) { asked += 1; return true }
        rating.isInterrupting = { busy }

        rating.takeoverFinished(events: earned, after: 0)
        await settle()
        XCTAssertEqual(asked, 0)
        XCTAssertNil(prompter.record.lastAskedVersion)

        busy = false
        rating.takeoverFinished(events: earned, after: 0)
        await settle()
        XCTAssertEqual(asked, 1)
    }

    /// The test bundle has no `PauseletAsksForRating` key, like the
    /// direct-download build: nothing to ask with unless the environment
    /// turns it on.
    func testABuildWithoutTheKeyHasNoRatingRequest() {
        XCTAssertNil(RatingRequest.makeIfEnabled(environment: [:], defaults: makeDefaults()))
        XCTAssertNotNil(
            RatingRequest.makeIfEnabled(
                environment: ["PAUSELET_RATING_PROMPT": "always"], defaults: makeDefaults()
            )
        )
    }
}
