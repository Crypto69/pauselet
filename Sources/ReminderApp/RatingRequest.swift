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
    private static var watch: SheetWatch?

    /// Hands the request to StoreKit. Answers true once it has: the store
    /// never says whether it showed anything (at most three sheets a year,
    /// none if the person turned in-app ratings off), so a request made is
    /// all there is to record.
    ///
    /// Pauselet does not activate itself to ask. The sheet is a window of a
    /// system process and normally comes forward by itself; when it does
    /// not, `SheetWatch` brings it forward, and gives the keyboard back once
    /// it has gone. Activating first was tried, and took the keyboard away
    /// from the person for a second or more whenever the store showed
    /// nothing, which is most of the time.
    static func askTheStore() async -> Bool {
        watch?.stop()
        let watch = SheetWatch()
        self.watch = watch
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
        watch.start()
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
            _ = await askTheStore()
            // Until the sheet is answered, or the store turns out to have
            // shown none.
            while watch?.isWatching == true {
                try? await Task.sleep(nanoseconds: 200_000_000)
            }
            print("selftest: sheet shown: \(watch?.sawSheet == true)")
            try? await Task.sleep(nanoseconds: 500_000_000)
            let after = NSWorkspace.shared.frontmostApplication?.localizedName ?? "none"
            print("selftest: front app is \(after)")
            exit(0)
        }
        return true
    }
}

/// Follows the store's rating sheet from the moment it is requested until it
/// has gone, so it is never left hidden and never leaves the keyboard
/// nowhere.
///
/// Found by trying it on macOS 26:
///
/// - The sheet is a window of a system process (`storeuid`, an accessory
///   app). It usually comes to the front by itself, but once opened behind
///   the frontmost window. A background app may bring it forward.
/// - When the sheet closes, its process stays "frontmost" with no window,
///   and typing goes nowhere until something is clicked.
///
/// The sheet is recognised by its window: one that was not on screen at the
/// request, owned by an Apple process that is not a regular app, and not by
/// the app that was in front. An app the person switches to is a regular
/// app, so it is never mistaken for the sheet; it becomes where focus goes
/// back to instead.
@MainActor
final class SheetWatch {
    /// How long the sheet has to appear before the request is taken to have
    /// shown nothing. Generous: a store process that has to start first is
    /// slow, and nothing has been taken from the person while waiting.
    static let appearWithin: TimeInterval = 10
    /// The longest the sheet is followed once up. Past this, whatever
    /// happens to it is left alone.
    static let followFor: TimeInterval = 600
    static let pollInterval: TimeInterval = 0.2

    private let started = Date()
    private let own = ProcessInfo.processInfo.processIdentifier
    private let windowsBefore: Set<CGWindowID>
    private let previousPID: pid_t?
    /// Where the keyboard goes when the sheet has gone: the app that was in
    /// front at the request (Pauselet itself included), or whichever regular
    /// app the person has switched to since.
    private var returnTo: NSRunningApplication?
    private var sheet: (pid: pid_t, window: CGWindowID)?
    private var timer: Timer?
    private var observer: NSObjectProtocol?

    private(set) var isWatching = false
    private(set) var sawSheet = false

    init() {
        let previous = NSWorkspace.shared.frontmostApplication
        returnTo = previous
        previousPID = previous?.processIdentifier
        windowsBefore = Set(Self.onScreenWindows().map(\.id))
    }

    func start() {
        isWatching = true
        observer = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didActivateApplicationNotification, object: nil, queue: .main
        ) { [weak self] note in
            let app = note.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication
            Task { @MainActor [weak self] in self?.activated(app) }
        }
        let timer = Timer(timeInterval: Self.pollInterval, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in self?.check() }
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
        check()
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

    /// The person went to a regular app (or back to Pauselet) while the
    /// sheet was pending or up: that is where focus belongs afterwards.
    private func activated(_ app: NSRunningApplication?) {
        guard isWatching, let app else { return }
        if app.processIdentifier == own || app.activationPolicy == .regular {
            returnTo = app
        }
    }

    private func check() {
        guard isWatching else { return }
        let elapsed = Date().timeIntervalSince(started)
        let windows = Self.onScreenWindows()

        guard let sheet else {
            if let found = windows.first(where: isSheet) {
                self.sheet = (found.pid, found.id)
                sawSheet = true
                // Behind another app's window: bring it forward. Ours is the
                // only request on screen, so this is the sheet it asked for.
                if windows.first?.id != found.id {
                    NSRunningApplication(processIdentifier: found.pid)?
                        .activate(options: [.activateIgnoringOtherApps])
                }
            } else if elapsed > Self.appearWithin {
                // Nothing appeared, and nothing was taken: done.
                stop()
            }
            return
        }

        if windows.contains(where: { $0.id == sheet.window }) {
            if elapsed > Self.followFor { stop() }
            return
        }
        // The sheet has gone. If its process is still nominally in front,
        // the keyboard is nowhere: give it back.
        if NSWorkspace.shared.frontmostApplication?.processIdentifier == sheet.pid {
            handBack()
        }
        stop()
    }

    private func isSheet(_ window: OnScreenWindow) -> Bool {
        guard !windowsBefore.contains(window.id),
              window.pid != own, window.pid != previousPID,
              let app = NSRunningApplication(processIdentifier: window.pid)
        else { return false }
        return app.activationPolicy != .regular
            && app.bundleIdentifier?.hasPrefix("com.apple.") == true
    }

    private func handBack() {
        if let returnTo, returnTo.processIdentifier == own {
            NSApp.activate(ignoringOtherApps: true)
        } else if let returnTo, !returnTo.isTerminated {
            returnTo.activate(options: [.activateIgnoringOtherApps])
        }
    }

    struct OnScreenWindow {
        let id: CGWindowID
        let pid: pid_t
    }

    /// Ordinary windows on screen, front to back.
    private static func onScreenWindows() -> [OnScreenWindow] {
        let list = CGWindowListCopyWindowInfo(
            [.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID
        ) as? [[String: Any]] ?? []
        return list.compactMap { info in
            guard (info[kCGWindowLayer as String] as? Int) == 0,
                  let id = info[kCGWindowNumber as String] as? CGWindowID,
                  let pid = info[kCGWindowOwnerPID as String] as? pid_t
            else { return nil }
            return OnScreenWindow(id: id, pid: pid)
        }
    }
}
