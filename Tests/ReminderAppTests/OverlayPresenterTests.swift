import AppKit
import ReminderCore
import XCTest
@testable import ReminderApp

/// What the presenter does when displays come and go. The displays are
/// pretend ones, so nothing appears on the real screen, and sounds are off.
@MainActor
final class OverlayPresenterTests: XCTestCase {
    private let display = NSRect(x: 0, y: 0, width: 800, height: 600)
    private var screens: [NSRect] = []
    private let settings = ReminderCore.Settings(soundEnabled: false, voiceCoachEnabled: false)

    private func makePresenter() -> OverlayPresenter {
        _ = NSApplication.shared
        return OverlayPresenter(
            notifier: NotificationPresenter(), music: MusicPlayer(), speech: SpeechCoach(),
            testScreens: { [unowned self] in screens }
        )
    }

    private func reminder(_ title: String, _ priority: Priority) -> Reminder {
        Reminder(title: title, schedule: .interval(minutes: 60), priority: priority)
    }

    /// The Mac has no display for a moment: the takeover is back with it.
    func testATakeoverSurvivesHavingNoDisplay() {
        screens = [display]
        let presenter = makePresenter()
        presenter.present(reminder("Tilt Back", .critical), settings: settings)
        XCTAssertEqual(presenter.criticalPanels.count, 1)

        screens = []
        presenter.displaysChanged()
        XCTAssertTrue(presenter.criticalPanels.isEmpty)
        // Queues behind the takeover rather than taking its place.
        presenter.present(reminder("Another", .critical), settings: settings)

        screens = [display, display.offsetBy(dx: 800, dy: 0)]
        presenter.displaysChanged()
        XCTAssertEqual(presenter.criticalPanels.map(\.frame), screens)

        presenter.dismissAll()
        XCTAssertTrue(presenter.criticalPanels.isEmpty)
        presenter.displaysChanged()
        XCTAssertTrue(presenter.criticalPanels.isEmpty, "Taken down for good")
    }

    func testATakeoverThatFiresWithNoDisplayAppearsOnTheNextOne() {
        let presenter = makePresenter()
        presenter.present(reminder("Tilt Back", .critical), settings: settings)
        screens = [display]
        presenter.displaysChanged()
        XCTAssertEqual(presenter.criticalPanels.count, 1)
        presenter.dismissAll()
    }

    /// Cards wait for a display instead of being dropped, one per reminder.
    func testCardsWaitForADisplay() {
        let presenter = makePresenter()
        let shift = reminder("Weight Shift", .subtle)
        let stretch = reminder("Stretch", .important)
        for _ in 0..<3 {
            presenter.present(shift, settings: settings)
            presenter.present(stretch, settings: settings)
        }
        presenter.displaysChanged()
        XCTAssertEqual(presenter.subtleQueue.map(\.reminder.title), ["Weight Shift"])
        XCTAssertEqual(presenter.importantQueue.map(\.reminder.title), ["Stretch"])
    }
}
