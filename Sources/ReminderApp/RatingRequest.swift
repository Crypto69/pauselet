import AppKit
import os
import ReminderCore
import StoreKit

/// Asks for a rating on the Mac App Store, a moment after a takeover ends in
/// Done.
///
/// The sheet is the store's own ("Enjoying Pauselet? Click a star to rate it
/// on the App Store"), drawn by a system process in a window of its own, so a
/// menu bar app with nothing open can still ask. The app never learns whether
/// it appeared or what was answered; `RatingPrompt` in the core decides when
/// asking is worth one of the three chances a year Apple allows.
///
/// It only exists in the App Store build. The direct-download build has no
/// store to rate it in, and no `PauseletAsksForRating` key in its Info.plist
/// (only `build_appstore.sh` writes one), so `makeIfEnabled` returns nil there.
@MainActor
final class RatingRequest {
    let prompter: RatingPrompter
    private let request: @MainActor () async -> Bool
    private let log = Logger(subsystem: "com.pauselet.pauselet", category: "rating")

    /// Whether a reminder is on screen wanting an answer. Set by the overlay
    /// presenter; a request never lands on top of one.
    var isInterrupting: () -> Bool = { false }

    init(
        prompter: RatingPrompter,
        request: @escaping @MainActor () async -> Bool = RatingRequest.askTheStore
    ) {
        self.prompter = prompter
        self.request = request
    }

    /// The requester for this build, or nil when it is not a store build.
    /// See `RatingPrompter.mode` for the environment variable that tests it.
    static func makeIfEnabled(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment,
        defaults: UserDefaults = .standard
    ) -> RatingRequest? {
        let isStoreBuild = bundle.object(forInfoDictionaryKey: "PauseletAsksForRating") as? Bool == true
        let mode = RatingPrompter.mode(isStoreBuild: isStoreBuild, environment: environment)
        guard mode != .off else { return nil }
        let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String
        return RatingRequest(
            prompter: RatingPrompter(mode: mode, version: version ?? "", defaults: defaults)
        )
    }

    /// A takeover was just finished with Done and nothing is queued behind
    /// it. If the rating has been earned, ask once the screen has been handed
    /// back.
    func takeoverFinished(
        events: [ReminderEvent], after delay: TimeInterval = RatingPrompt.delayAfterTakeover
    ) {
        prompter.takeoverFinished(
            events: events, after: delay,
            unless: { [weak self] in self?.isInterrupting() ?? true },
            ask: { [weak self] in
                guard let self else { return false }
                let asked = await self.request()
                self.log.notice("rating sheet requested: \(asked, privacy: .public)")
                return asked
            }
        )
    }

    // MARK: - The request

    /// Kept alive while the sheet may be up.
    private static var requester: NSViewController?
    private static var focus: SheetFocus?

    /// Hands the request to StoreKit, and answers whether it got that far.
    /// The store may still show nothing: it shows its sheet at most three
    /// times a year, and never if the person has turned in-app ratings off.
    ///
    /// Two things about the sheet were found by trying it (macOS 26), and
    /// both matter to an app that lives in the menu bar:
    ///
    /// - It is a window of the store's own process, and it opens *behind*
    ///   the frontmost window unless the asking app is active. So Pauselet
    ///   activates first, as it does for a takeover, and gives up rather
    ///   than leave a hidden sheet if macOS will not let it.
    /// - When the sheet closes, nothing gives the keyboard back to the app
    ///   the person was in. `SheetFocus` does.
    static func askTheStore() async -> Bool {
        let previous = NSWorkspace.shared.frontmostApplication
        NSApp.activate(ignoringOtherApps: true)
        for _ in 0..<20 where !NSApp.isActive {
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        guard NSApp.isActive else { return false }

        focus?.stop()
        let focus = SheetFocus(returningTo: previous)
        self.focus = focus
        focus.start()

        if #available(macOS 15.0, *) {
            // A controller with no window is enough: the store only needs to
            // know who is asking.
            let controller = NSViewController()
            controller.view = NSView()
            requester = controller
            AppStore.requestReview(in: controller)
        } else {
            SKStoreReviewController.requestReview()
        }
        return true
    }

    /// `Pauselet --rating-selftest` requests the sheet once, without the menu
    /// bar or the reminder engine, and exits a moment after the sheet has
    /// gone. In a development or `SANDBOX_TEST=1` build the system always
    /// shows it and submits nothing, which is the only way to see it before a
    /// release.
    static func runSelfTestIfRequested() -> Bool {
        guard CommandLine.arguments.contains("--rating-selftest") else { return false }
        Task { @MainActor in
            let before = NSWorkspace.shared.frontmostApplication?.localizedName ?? "none"
            print("selftest: front app was \(before)")
            let asked = await askTheStore()
            print("selftest: asked the store: \(asked)")
            guard asked else { exit(1) }
            // Until the sheet is answered, or the store turns out to have
            // shown none.
            while focus?.isWatching == true {
                try? await Task.sleep(nanoseconds: 200_000_000)
            }
            print("selftest: sheet shown: \(focus?.sawSheet == true)")
            try? await Task.sleep(nanoseconds: 500_000_000)
            let after = NSWorkspace.shared.frontmostApplication?.localizedName ?? "none"
            print("selftest: front app is \(after)")
            exit(0)
        }
        return true
    }
}

/// Gives the keyboard back once the store's rating sheet has gone.
///
/// Asking made Pauselet the active app, and the sheet then made the store's
/// own process the active one. When the sheet closes that process stays
/// "frontmost" with no window, and typing goes nowhere until something is
/// clicked. A takeover hands focus back when it ends; this does the same for
/// the sheet that follows it.
///
/// The sheet's process is recognised by what it does (it becomes active
/// straight after the request) rather than by name, and watched through the
/// window list until it has nothing left on screen.
@MainActor
final class SheetFocus {
    /// The app to give focus to: the one in front before the request, or
    /// whichever the person has switched to since.
    private var returnTo: NSRunningApplication?
    private var sheetOwner: pid_t?
    private var observer: NSObjectProtocol?
    private var timer: Timer?
    private let started = Date()
    /// Our own windows before the request, so a sheet shown in-process (as
    /// older systems may) is not mistaken for no sheet at all.
    private let windowsBefore: Set<ObjectIdentifier>

    private(set) var isWatching = false
    private(set) var sawSheet = false

    /// How long the store's process has to come forward before the request
    /// is taken to have shown nothing.
    static let sheetGrace: TimeInterval = 1.5

    init(returningTo previous: NSRunningApplication?) {
        let own = ProcessInfo.processInfo.processIdentifier
        returnTo = previous?.processIdentifier == own ? nil : previous
        windowsBefore = Set(NSApp.windows.filter(\.isVisible).map(ObjectIdentifier.init))
    }

    func start() {
        isWatching = true
        observer = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didActivateApplicationNotification, object: nil, queue: .main
        ) { [weak self] note in
            let app = note.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication
            Task { @MainActor [weak self] in self?.activated(app) }
        }
        let timer = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in self?.check() }
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    func stop() {
        isWatching = false
        timer?.invalidate()
        timer = nil
        if let observer {
            NSWorkspace.shared.notificationCenter.removeObserver(observer)
        }
        observer = nil
    }

    private func activated(_ app: NSRunningApplication?) {
        guard isWatching, let app,
              app.processIdentifier != ProcessInfo.processInfo.processIdentifier else { return }
        if sheetOwner == nil, Date().timeIntervalSince(started) < Self.sheetGrace {
            // The first app to come forward after the request is the one
            // showing the sheet.
            sheetOwner = app.processIdentifier
            sawSheet = true
        } else if app.processIdentifier != sheetOwner {
            // The person went somewhere themselves: that is where focus
            // belongs when the sheet goes.
            returnTo = app
        }
    }

    private func check() {
        guard isWatching else { return }
        guard let sheetOwner else {
            guard Date().timeIntervalSince(started) >= Self.sheetGrace else { return }
            // No sheet from another process. Either the store showed
            // nothing, and the activation should be undone; or it is a
            // window of our own, and everything is already as it should be.
            let showsOwnSheet = NSApp.windows.contains {
                $0.isVisible && !windowsBefore.contains(ObjectIdentifier($0))
            }
            sawSheet = showsOwnSheet
            if !showsOwnSheet, NSApp.isActive { handBack() }
            stop()
            return
        }
        guard !Self.hasWindowOnScreen(sheetOwner) else { return }
        // The sheet has gone. If its process is still nominally in front,
        // the keyboard is nowhere: give it back.
        if NSWorkspace.shared.frontmostApplication?.processIdentifier == sheetOwner {
            handBack()
        }
        stop()
    }

    private func handBack() {
        if let returnTo, !returnTo.isTerminated {
            returnTo.activate()
        } else {
            NSApp.deactivate()
        }
    }

    private static func hasWindowOnScreen(_ pid: pid_t) -> Bool {
        let windows = CGWindowListCopyWindowInfo(
            [.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID
        ) as? [[String: Any]] ?? []
        return windows.contains { ($0[kCGWindowOwnerPID as String] as? pid_t) == pid }
    }
}
