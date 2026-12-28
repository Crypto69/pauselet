import AppKit
import XCTest
@testable import ReminderApp

/// The locked takeover's emergency exit: a held Escape, measured by the
/// clock, that fires once and only when held for the whole time.
///
/// The rules are tested on a clock the test moves by hand, calling `tick()`
/// where the 50 ms timer would. They used to be tested on the real timer
/// with fixed waits, and a busy CI runner that delivered no tick in 0.15 s
/// failed the v1.4.0 release run. Only `testTheTimerDrivesTheHold` still
/// uses the real timer, and it waits for an outcome rather than for a time.
@MainActor
final class EscapeHoldTests: XCTestCase {

    /// A clock that moves only when told to.
    private final class Clock {
        var time = Date(timeIntervalSinceReferenceDate: 0)
        func advance(_ seconds: TimeInterval) { time += seconds }
    }

    private func makeHold(seconds: TimeInterval, clock: Clock) -> EscapeHold {
        EscapeHold(holdSeconds: seconds, now: { clock.time })
    }

    func testAFullHoldFiresOnce() {
        let clock = Clock()
        let hold = makeHold(seconds: 5, clock: clock)
        var fired = 0
        hold.onComplete = { fired += 1 }
        hold.began()
        clock.advance(2)
        hold.began()  // key repeat: must not restart the clock
        XCTAssertTrue(hold.isHolding)

        clock.advance(3)
        hold.tick()
        XCTAssertEqual(fired, 1)
        XCTAssertFalse(hold.isHolding, "the exit resets the hold")
        XCTAssertEqual(hold.progress, 0)

        clock.advance(10)
        hold.tick()
        XCTAssertEqual(fired, 1, "fires once, not on every later tick")
    }

    func testLettingGoEarlyFiresNothingAndResets() {
        let clock = Clock()
        let hold = makeHold(seconds: 5, clock: clock)
        var fired = 0
        hold.onComplete = { fired += 1 }
        hold.began()
        clock.advance(2.5)
        hold.tick()
        XCTAssertEqual(hold.progress, 0.5, accuracy: 1e-9)

        hold.ended()
        XCTAssertEqual(hold.progress, 0)
        XCTAssertFalse(hold.isHolding)
        clock.advance(10)
        hold.tick()
        XCTAssertEqual(fired, 0, "a released key never completes")
        XCTAssertEqual(hold.progress, 0)
    }

    /// The key-up goes wherever focus went, so a tap just before focus moved
    /// must not count on and end the takeover.
    func testLosingFocusEndsTheHold() {
        for name in [
            NSWindow.didResignKeyNotification, NSApplication.didResignActiveNotification,
        ] {
            let clock = Clock()
            let center = NotificationCenter()
            let hold = EscapeHold(holdSeconds: 5, now: { clock.time }, center: center)
            var fired = 0
            hold.onComplete = { fired += 1 }
            hold.began()
            clock.advance(1)
            center.post(name: name, object: nil)
            XCTAssertFalse(hold.isHolding)
            clock.advance(5)
            hold.tick()
            XCTAssertEqual(fired, 0)

            // Focus is back: a new hold works as before.
            hold.began()
            clock.advance(5)
            hold.tick()
            XCTAssertEqual(fired, 1)
        }
    }

    func testProgressFillsWithTheClock() {
        let clock = Clock()
        let hold = makeHold(seconds: 4, clock: clock)
        hold.began()
        for (elapsed, expected) in [(1.0, 0.25), (2.0, 0.5), (3.0, 0.75)] {
            clock.advance(elapsed - clock.time.timeIntervalSinceReferenceDate)
            hold.tick()
            XCTAssertEqual(hold.progress, expected, accuracy: 1e-9)
        }
        hold.ended()
    }

    /// The wiring: the real timer, on the real clock, completes a real hold.
    /// Waits for the outcome with a long ceiling, so a slow machine only makes
    /// it slower, never red.
    func testTheTimerDrivesTheHold() {
        let hold = EscapeHold(holdSeconds: 0.2)
        var fired = 0
        hold.onComplete = { fired += 1 }
        hold.began()
        let deadline = Date().addingTimeInterval(5)
        while fired == 0, Date() < deadline {
            RunLoop.main.run(until: Date().addingTimeInterval(0.05))
        }
        XCTAssertEqual(fired, 1)
        XCTAssertFalse(hold.isHolding)
    }
}
