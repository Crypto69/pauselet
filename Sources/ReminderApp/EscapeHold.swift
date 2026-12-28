import AppKit
import ReminderCore

/// The emergency exit from a locked takeover: Escape held for a few seconds.
///
/// Key events arrive as `began()` and `ended()`; the hold is measured from
/// the wall clock on a short timer so a progress bar can fill, and
/// `onComplete` fires once when the full time has been held. Letting go
/// early resets it, and so does focus going elsewhere, since the key-up then
/// goes there too: a tap must not turn into a hold. Kept apart from
/// `NSEvent`, and given its clock, so a test can drive it without racing the
/// timer.
@MainActor
final class EscapeHold: ObservableObject {
    /// 0 while not holding, 1 the moment the exit fires.
    @Published private(set) var progress: Double = 0
    let holdSeconds: TimeInterval
    var onComplete: (() -> Void)?
    private var startedAt: Date?
    private var timer: Timer?
    /// The wall clock; a test passes its own.
    private let now: () -> Date
    /// Where AppKit says focus has gone; a test passes its own.
    private let center: NotificationCenter
    private var focusObservers: [NSObjectProtocol] = []

    init(
        holdSeconds: TimeInterval = Scheduler.emergencyExitHoldSeconds,
        now: @escaping () -> Date = Date.init,
        center: NotificationCenter = .default
    ) {
        self.holdSeconds = max(0.05, holdSeconds)
        self.now = now
        self.center = center
    }

    var isHolding: Bool { startedAt != nil }

    /// A key-down. Key repeat sends many; only the first starts the clock.
    func began() {
        guard startedAt == nil else { return }
        startedAt = now()
        let timer = Timer(timeInterval: 0.05, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in self?.tick() }
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
        // Still held as focus moves between two of the takeover's own panels:
        // the next key repeat starts it again.
        focusObservers = [
            NSWindow.didResignKeyNotification, NSApplication.didResignActiveNotification,
        ].map { name in
            center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.ended() }
            }
        }
    }

    /// A key-up, focus lost, or the takeover going away: back to nothing.
    func ended() {
        focusObservers.forEach(center.removeObserver)
        focusObservers = []
        timer?.invalidate()
        timer = nil
        startedAt = nil
        progress = 0
    }

    /// What the timer does every 50 ms: measure the hold against the clock.
    /// Internal so a test can call it at the moments it chooses.
    func tick() {
        guard let startedAt else { return }
        progress = min(1, now().timeIntervalSince(startedAt) / holdSeconds)
        if progress >= 1 {
            let complete = onComplete
            ended()
            complete?()
        }
    }
}
