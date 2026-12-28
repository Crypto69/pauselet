import AppKit
import SwiftUI
import ReminderCore

/// A borderless window that floats above everything, including full-screen apps.
///
/// Used for both the critical full-screen takeover and the subtle corner hint.
/// `NSPanel` with `.nonactivatingPanel` means a *subtle* reminder never steals
/// keyboard focus from what the user is typing into. The critical takeover
/// opts into keyboard focus instead: its whole point is to interrupt, and its
/// Return/S shortcuts cannot work from a window that can never become key.
final class OverlayPanel: NSPanel {
    private let takesKeyboardFocus: Bool

    init(contentRect: NSRect, isInteractive: Bool, takesKeyboardFocus: Bool = false) {
        self.takesKeyboardFocus = takesKeyboardFocus
        super.init(
            contentRect: contentRect,
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        isFloatingPanel = true
        // Above the screen saver so a critical pressure-relief prompt is never
        // hidden behind another window.
        level = .screenSaver
        backgroundColor = .clear
        isOpaque = false
        hasShadow = false
        collectionBehavior = [
            .canJoinAllSpaces, .fullScreenAuxiliary, .ignoresCycle,
        ]
        hidesOnDeactivate = false
        // A subtle hint must not swallow clicks meant for the app underneath.
        ignoresMouseEvents = !isInteractive
        animationBehavior = .utilityWindow
    }

    override var canBecomeKey: Bool { takesKeyboardFocus }
    override var canBecomeMain: Bool { false }
}

/// Owns every on-screen reminder surface and routes each priority tier to the
/// right presentation.
///
/// Reminders that fire while their surface is occupied are queued, not
/// dropped: after sleep or the end of quiet hours several reminders routinely
/// become due on the same tick, and the second must not silently replace the
/// first — for a pressure-relief prompt that would be a missed reminder.
///
/// The queue is only honoured while it is fresh, though. Entries that sat for
/// hours behind an unacknowledged overlay are pruned when the user finally
/// responds, so pressing Finish after falling asleep does not hand them the
/// next takeover, and the next. See `advanceCritical`.
@MainActor
final class OverlayPresenter: NSObject, ReminderPresenting {
    /// Critical overlays, one per display so the prompt cannot be missed.
    /// Empty while the Mac has no display, even with a takeover up; whether
    /// one is up is `criticalDisplay`.
    private(set) var criticalPanels: [OverlayPanel] = []
    /// One clock and one chime for the takeover's activity timer, shared by
    /// every display's panel.
    private var criticalCountdown: ActivityCountdown?
    /// The held-Escape exit of a locked takeover, and the key monitor that
    /// feeds it. Both exist only while a locked takeover is up.
    private var escapeHold: EscapeHold?
    private var escapeMonitor: Any?
    /// The takeover that is up, if any: what the panels show, so a display
    /// change can re-cover the new set of screens around the same coach and
    /// countdown.
    private var criticalDisplay:
        (reminder: Reminder, settings: ReminderCore.Settings, isPreview: Bool)?
    private var screenObserver: NSObjectProtocol?
    /// The displays a test pretends there are. With these, panels are made
    /// but never put on the real screen, and focus is not taken.
    private let testScreens: (() -> [NSRect])?
    private var screens: [NSRect] {
        testScreens?() ?? NSScreen.screens.map(\.frame)
    }
    private var criticalQueue:
        [(reminder: Reminder, settings: ReminderCore.Settings, queuedAt: Date)] = []
    /// Whether this app was active before the takeover activated it, so focus
    /// is only handed back when the takeover was the thing that took it.
    private var wasActiveBeforeCritical = false

    /// The Important tier's sticky card. Its own slot, so an unanswered
    /// Important reminder never blocks the Subtle cards that keep coming.
    /// The same corner also carries a Critical reminder's advance warning:
    /// a card with `warningFor` set, which says when the takeover comes.
    private var importantPanel: OverlayPanel?
    private var importantShowing: (reminder: Reminder, warningFor: Date?)?
    private(set) var importantQueue: [(
        reminder: Reminder, settings: ReminderCore.Settings, warningFor: Date?
    )] = []

    private var subtlePanel: OverlayPanel?
    private(set) var subtleQueue: [(
        reminder: Reminder, settings: ReminderCore.Settings, minimumSeconds: Int,
        startsMusic: Bool
    )] = []
    private var subtleDismissTask: Task<Void, Never>?

    /// Set by the app so overlay buttons can talk back to the engine.
    weak var engine: ReminderEngine?
    /// Asks for a store rating after a takeover ends in Done. Nil outside the
    /// App Store build.
    var rating: RatingRequest? {
        didSet {
            rating?.isInterrupting = { [weak self] in
                guard let self else { return false }
                return self.criticalDisplay != nil || self.importantPanel != nil
                    || self.subtlePanel != nil
            }
        }
    }
    private let notifier: NotificationPresenter
    private let music: MusicPlayer
    private let speech: SpeechCoach
    /// The guided-exercise driver for the takeover on screen: one for all of
    /// its panels, so cues are spoken once and ticks are shared.
    private var criticalCoach: ExerciseCoach?

    init(
        notifier: NotificationPresenter, music: MusicPlayer, speech: SpeechCoach,
        testScreens: (() -> [NSRect])? = nil
    ) {
        self.notifier = notifier
        self.music = music
        self.speech = speech
        self.testScreens = testScreens
        super.init()
        // When the system will not deliver a notification, show the reminder in
        // the app's own window instead so it is never silently dropped. Only
        // the Normal tier reaches the notifier now; Important has its own
        // sticky card and never depends on the system.
        notifier.fallbackPresenter = { [weak self] reminder, settings in
            // Its music started when the notification was posted.
            self?.showSubtle(reminder, settings: settings, startsMusic: false)
        }
        // Displays come and go mid-takeover: a lid closes, a monitor is
        // unplugged. Without this an orphaned panel is relocated by AppKit
        // onto the wrong screen at the wrong size, or a new display is left
        // uncovered.
        screenObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification,
            object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in self?.displaysChanged() }
        }
    }

    /// Covers the displays there are now, and shows the cards that came while
    /// there were none. Internal so a test can call it.
    func displaysChanged() {
        relayoutCritical()
        if importantPanel == nil { showNextImportant() }
        if subtlePanel == nil { showNextSubtle() }
    }

    func present(_ reminder: Reminder, settings: ReminderCore.Settings) {
        // Music is independent of the tier: a subtle nudge can start a playlist
        // just as a critical takeover can. It runs on a background queue, so
        // the launch wait never delays the surface appearing below. It starts
        // when the reminder actually reaches the screen: one that queues
        // behind a takeover already up must not restart the playlist now and
        // then appear in silence later.
        switch reminder.priority {
        case .subtle:
            showSubtle(reminder, settings: settings)
        case .normal:
            music.play(for: reminder, settings: settings)
            notifier.post(reminder, settings: settings)
        case .important:
            // The app's own card, not a notification: it stays until answered
            // regardless of Alert Style or an active Focus. See
            // ImportantCardView for why.
            music.play(for: reminder, settings: settings)
            showImportant(reminder, settings: settings)
        case .critical:
            showCritical(reminder, settings: settings)
        }
    }

    func presentWarning(
        _ reminder: Reminder, takeoverAt: Date, settings: ReminderCore.Settings
    ) {
        showImportant(reminder, settings: settings, warningFor: takeoverAt)
    }

    /// A warning has nothing left to say once its takeover arrives: take it
    /// off screen, and out of the queue, before the takeover covers it.
    private func dropWarnings(for id: UUID) {
        importantQueue.removeAll { $0.reminder.id == id && $0.warningFor != nil }
        if let showing = importantShowing, showing.reminder.id == id,
           showing.warningFor != nil {
            dismissImportantAndAdvance()
        }
    }

    func dismissAll() {
        criticalQueue.removeAll()
        subtleQueue.removeAll()
        importantQueue.removeAll()
        closeCriticalPanels()
        closeSubtlePanel()
        closeImportantPanel()
        // Pausing the engine takes the overlay's buttons — the only music
        // controls — off screen with it, so reminder-started music must stop
        // here or it plays on with no way to silence it.
        music.stopReminderMusic()
    }

    /// Shows `reminder` exactly as it would appear when it fires, without
    /// touching its schedule or history.
    ///
    /// Buttons on a previewed overlay only close it — a preview must never
    /// complete or snooze the real reminder, or looking at one would silently
    /// reset its timer. A preview replaces whatever is showing rather than
    /// queueing behind it: the user asked to see it now.
    func preview(_ reminder: Reminder, settings: ReminderCore.Settings) {
        // Music plays for a preview too — hearing what a reminder will sound
        // like is most of the point of previewing one that starts a playlist.
        music.play(for: reminder, settings: settings)

        switch reminder.priority {
        case .subtle:
            showSubtle(reminder, settings: settings, isPreview: true)
        case .normal:
            // Posting a real notification for a preview would leave it sitting
            // in Notification Center, so show the in-app card instead. It
            // carries the same title, message and icon.
            showSubtle(reminder, settings: settings, isPreview: true)
        case .important:
            showImportant(reminder, settings: settings, isPreview: true)
        case .critical:
            showCritical(reminder, settings: settings, isPreview: true)
        }
    }

    // MARK: - Critical takeover

    private func showCritical(
        _ reminder: Reminder,
        settings: ReminderCore.Settings,
        isPreview: Bool = false
    ) {
        if !isPreview { dropWarnings(for: reminder.id) }
        if criticalDisplay != nil {
            if isPreview {
                closeCriticalPanels()
            } else {
                // Another critical reminder is already demanding attention.
                // Queue this one; it appears the moment the current one is
                // acknowledged — provided that moment comes soon enough for it
                // to still be worth showing.
                criticalQueue.append((reminder, settings, Date()))
                return
            }
        } else {
            // A fresh takeover session begins: remember whose focus this was.
            // Queued continuations keep the original answer, or the activation
            // the first takeover performed would count as "already active" and
            // focus would never be handed back.
            wasActiveBeforeCritical = NSApp.isActive
        }
        displayCritical(reminder, settings: settings, isPreview: isPreview)
    }

    private func displayCritical(
        _ reminder: Reminder,
        settings: ReminderCore.Settings,
        isPreview: Bool
    ) {
        if settings.playsSound(for: reminder) {
            Sounds.play(named: reminder.soundName ?? "Submarine")
        }
        // A preview's music was started by `preview` itself.
        if !isPreview { music.play(for: reminder, settings: settings) }

        speech.voiceIdentifier = settings.voiceCoachVoiceIdentifier
        speech.rate = settings.voiceCoachRate
        let coach = ExerciseCoach(
            exercises: reminder.exercises ?? [],
            restBetweenExercisesSeconds: reminder.restBetweenExercisesSeconds ?? 0,
            settings: settings,
            speech: settings.voiceCoachEnabled ? speech : nil
        )
        criticalCoach = coach
        let countdown = ActivityCountdown(
            seconds: reminder.activityDurationSeconds ?? 0,
            // A reminder set to None is silent at the end too.
            playsChime: settings.playsSound(for: reminder)
        )
        criticalCountdown = countdown
        criticalDisplay = (reminder, settings, isPreview)

        let hold = EscapeHold()
        escapeHold = hold
        if !isPreview, Scheduler.dismissal(for: reminder) == .locked {
            // The one way out of a locked takeover before its timer ends:
            // Escape held for the full hold, recorded as dismissed. The
            // monitor swallows Escape so it cannot beep or reach anything
            // else; every other key passes through.
            hold.onComplete = { [weak self] in
                guard let self else { return }
                // A hold that began with seconds left and outlived the
                // timer is a finish, not an override: the activity elapsed.
                if let countdown = self.criticalCountdown, countdown.remaining > 0 {
                    self.dismissCritical(reminder, isPreview: isPreview)
                } else {
                    self.completeCritical(reminder, isPreview: isPreview, byPerson: false)
                }
            }
            escapeMonitor = NSEvent.addLocalMonitorForEvents(matching: [.keyDown, .keyUp]) {
                [weak self, weak hold] event in
                guard let self, let hold, event.keyCode == Self.escapeKeyCode else { return event }
                // Once the timer ends the buttons work and Escape is just a
                // key again, for whatever else is on screen.
                guard let countdown = self.criticalCountdown, countdown.remaining > 0 else {
                    hold.ended()
                    return event
                }
                if event.type == .keyDown { hold.began() } else { hold.ended() }
                return nil
            }
        }

        if Scheduler.finishesAutomatically(reminder) {
            // The activity's end is the point: hand the screen back as if
            // Done had been pressed — unless the coach is mid-hold, in which
            // case the user finishes when the set does. A preview finishes
            // too, which shows the setting without touching the schedule.
            countdown.onFinish = { [weak self, weak coach, weak countdown] in
                guard let self, coach?.session?.isLive != true else { return }
                Task { @MainActor [weak self, weak countdown] in
                    try? await Task.sleep(
                        nanoseconds: UInt64(Scheduler.autoFinishDelay * 1_000_000_000)
                    )
                    // Done may have been pressed during the pause, or a
                    // preview replaced this takeover: only the countdown
                    // still on screen may finish it.
                    guard let self, let countdown, self.criticalCountdown === countdown
                    else { return }
                    self.completeCritical(reminder, isPreview: isPreview, byPerson: false)
                }
            }
        }

        showCriticalPanels(
            reminder, settings: settings, coach: coach, countdown: countdown, isPreview: isPreview
        )

        // Activate and take key so the advertised Return / S shortcuts really
        // work — a keyboard or switch user must be able to acknowledge this
        // without a pointer. Stealing focus is acceptable here and only here:
        // the takeover's entire purpose is to interrupt.
        guard testScreens == nil else { return }
        NSApp.activate(ignoringOtherApps: true)
        let keyPanel = criticalPanels.first { $0.screen == NSScreen.main }
            ?? criticalPanels.first
        keyPanel?.makeKeyAndOrderFront(nil)
    }

    /// One panel per screen: on a multi-display desk the user may not be
    /// looking at the main display. Every panel shows the same coach and
    /// countdown.
    private func showCriticalPanels(
        _ reminder: Reminder,
        settings: ReminderCore.Settings,
        coach: ExerciseCoach,
        countdown: ActivityCountdown,
        isPreview: Bool
    ) {
        for frame in screens {
            let panel = OverlayPanel(
                contentRect: frame, isInteractive: true, takesKeyboardFocus: true
            )
            let view = CriticalOverlayView(
                reminder: reminder,
                coach: coach,
                countdown: countdown,
                escapeHold: escapeHold,
                isPreview: isPreview,
                onComplete: { [weak self] in
                    self?.completeCritical(reminder, isPreview: isPreview, byPerson: true)
                },
                onSnooze: { [weak self] in
                    self?.snoozeCritical(reminder, isPreview: isPreview)
                }
            )
            panel.contentView = NSHostingView(rootView: view)
            panel.setFrame(frame, display: true)
            if testScreens == nil { panel.orderFrontRegardless() }
            criticalPanels.append(panel)
        }
    }

    /// Done, from the button, Return, or the countdown finishing by itself:
    /// one path, so the three cannot drift. `byPerson` is false for the
    /// countdown's own finish and for an Escape hold that outlived the timer.
    private func completeCritical(_ reminder: Reminder, isPreview: Bool, byPerson: Bool) {
        if !isPreview { engine?.complete(id: reminder.id, answersFire: true) }
        // Stops the music only if a reminder actually started it (or is still
        // starting it); the user's own listening is never touched.
        music.stopReminderMusic()
        advanceCritical(afterAcknowledging: reminder.id)
        // The person pressed Done on a break or an exercise session, and
        // nothing queued took its place: the one moment a rating may be
        // asked for. A takeover that finished by itself may have done so on
        // an empty desk.
        if byPerson, !isPreview, criticalDisplay == nil, let engine {
            rating?.takeoverFinished(events: engine.events)
        }
    }

    private func snoozeCritical(_ reminder: Reminder, isPreview: Bool) {
        if !isPreview { engine?.snooze(id: reminder.id) }
        music.stopReminderMusic()
        advanceCritical(afterAcknowledging: reminder.id)
    }

    /// The emergency exit from a locked takeover: recorded as dismissed, so
    /// History shows the lock was overridden rather than the activity done.
    private func dismissCritical(_ reminder: Reminder, isPreview: Bool) {
        if !isPreview { engine?.dismiss(id: reminder.id) }
        music.stopReminderMusic()
        advanceCritical(afterAcknowledging: reminder.id)
    }

    /// `NSEvent.keyCode` for Escape, which has no character to match on.
    private static let escapeKeyCode: UInt16 = 53

    /// The display set changed while a takeover is up: cover the current
    /// screens again around the same coach and countdown. There may have been
    /// none for a moment, and so no panels to replace. Focus is left alone —
    /// the takeover already has it, or never did.
    private func relayoutCritical() {
        guard let current = criticalDisplay,
              let coach = criticalCoach, let countdown = criticalCountdown
        else { return }
        for panel in criticalPanels {
            panel.orderOut(nil)
        }
        criticalPanels.removeAll()
        showCriticalPanels(
            current.reminder, settings: current.settings,
            coach: coach, countdown: countdown, isPreview: current.isPreview
        )
        guard testScreens == nil else { return }
        let keyPanel = criticalPanels.first { $0.screen == NSScreen.main }
            ?? criticalPanels.first
        keyPanel?.makeKeyAndOrderFront(nil)
    }

    /// Closes the current takeover and shows the next queued one that is still
    /// current, if any.
    ///
    /// Anything that queued behind an overlay nobody was looking at — the user
    /// fell asleep, or left the desk for the afternoon — is dropped rather
    /// than delivered in a burst, and recorded as missed so history shows what
    /// became of it. `ReminderEngine.shouldPresentQueued` holds the policy.
    private func advanceCritical(afterAcknowledging acknowledgedID: UUID) {
        let now = Date()
        var dropped: [Reminder] = []
        criticalQueue.removeAll { entry in
            let keep = ReminderEngine.shouldPresentQueued(
                reminderID: entry.reminder.id,
                queuedAt: entry.queuedAt,
                acknowledgedID: acknowledgedID,
                now: now
            )
            if !keep { dropped.append(entry.reminder) }
            return !keep
        }
        engine?.recordMissedPresentations(dropped)

        // Pruning happens before the panels close, so the focus hand-back
        // decision inside `closeCriticalPanels` sees the queue it will
        // actually drain — a queue of nothing but stale entries must hand
        // focus back, not hold it for takeovers that will never appear.
        closeCriticalPanels()
        if let next = criticalQueue.first {
            criticalQueue.removeFirst()
            displayCritical(next.reminder, settings: next.settings, isPreview: false)
        }
    }

    private func closeCriticalPanels() {
        guard criticalDisplay != nil else { return }
        // Silence the coach before the panels go: a half-spoken cue outliving
        // the takeover would be the app talking to an empty screen.
        criticalCoach?.shutDown()
        criticalCoach = nil
        criticalCountdown?.stop()
        criticalCountdown = nil
        criticalDisplay = nil
        if let escapeMonitor {
            NSEvent.removeMonitor(escapeMonitor)
            self.escapeMonitor = nil
        }
        escapeHold?.ended()
        escapeHold = nil
        for panel in criticalPanels {
            panel.orderOut(nil)
        }
        criticalPanels.removeAll()
        // Hand focus back to whatever the user was doing, but only when the
        // takeover was what took it — closing a preview must not deactivate
        // the settings window the user is working in.
        if criticalQueue.isEmpty && !wasActiveBeforeCritical {
            NSApp.deactivate()
        }
    }

    // MARK: - Subtle hint

    /// - Parameter startsMusic: Off for a notification-tier reminder that fell
    ///   back to the card, whose music started when it was posted.
    fileprivate func showSubtle(
        _ reminder: Reminder,
        settings: ReminderCore.Settings,
        isPreview: Bool = false,
        minimumSeconds: Int = 0,
        startsMusic: Bool = true
    ) {
        if subtlePanel != nil {
            if isPreview {
                closeSubtlePanel()
            } else {
                // A card is already up. Queue this one so it shows when the
                // current card is acknowledged or times out — after a wake
                // from sleep several subtle reminders land on the same tick,
                // and replacing would silently lose all but the last.
                subtleQueue.append((reminder, settings, minimumSeconds, startsMusic))
                return
            }
        } else if !isPreview, screens.isEmpty {
            // No display to show it on just now. It waits for one, once: a
            // card for every interval that passed would be a burst.
            if !subtleQueue.contains(where: { $0.reminder.id == reminder.id }) {
                subtleQueue.append((reminder, settings, minimumSeconds, startsMusic))
            }
            return
        }
        displaySubtle(
            reminder, settings: settings,
            isPreview: isPreview, minimumSeconds: minimumSeconds, startsMusic: startsMusic
        )
    }

    private func displaySubtle(
        _ reminder: Reminder,
        settings: ReminderCore.Settings,
        isPreview: Bool,
        minimumSeconds: Int,
        startsMusic: Bool
    ) {
        guard let screen = NSScreen.main ?? NSScreen.screens.first else { return }
        // A preview's music was started by `preview` itself.
        if !isPreview, startsMusic { music.play(for: reminder, settings: settings) }

        let view = SubtleHintView(reminder: reminder) { [weak self] in
            guard let self else { return }
            if !isPreview { self.engine?.complete(id: reminder.id, answersFire: true) }
            // Acknowledging stops reminder-started music, consistent with the
            // critical overlay. A card that merely times out leaves the music
            // playing — "listen to calming music" should outlive an 8-second
            // card, and the user never asked for silence.
            self.music.stopReminderMusic()
            self.dismissSubtleAndAdvance()
        }

        // The panel is generous enough for a few lines of message, and the card
        // inside it hugs its content. Measuring the SwiftUI view first was
        // tried and produced a badly oversized panel, so the height is fixed
        // and the message is allowed up to four lines.
        let size = NSSize(width: 330, height: 132)
        let margin: CGFloat = 16
        // Top-right, tucked under the menu bar near where the app lives. If an
        // Important card is already holding that corner, sit beneath it.
        let origin = NSPoint(
            x: screen.visibleFrame.maxX - size.width - margin,
            y: subtleSlotTop(on: screen) - size.height
        )
        let panel = OverlayPanel(
            contentRect: NSRect(origin: origin, size: size), isInteractive: true
        )
        panel.contentView = NSHostingView(rootView: view)
        panel.alphaValue = 0
        panel.orderFrontRegardless()

        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.25
            panel.animator().alphaValue = 1
        }
        subtlePanel = panel

        // Self-dismiss: a subtle nudge the user ignores should not linger.
        // A per-reminder duration wins over the global default, so a wordy
        // reminder can be given longer to read.
        let seconds = max(
            max(2, reminder.displaySeconds ?? settings.subtleDisplaySeconds),
            minimumSeconds
        )
        subtleDismissTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds) * 1_000_000_000)
            guard !Task.isCancelled else { return }
            self?.dismissSubtleAndAdvance()
        }
    }

    /// Where the top of the Subtle card goes: the corner, or just under the
    /// Important card when one is up.
    private func subtleSlotTop(on screen: NSScreen) -> CGFloat {
        let margin: CGFloat = 16
        if let important = importantPanel {
            return important.frame.minY - 8
        }
        return screen.visibleFrame.maxY - margin
    }

    // MARK: - Important card

    private static let importantSize = NSSize(width: 360, height: 132)

    fileprivate func showImportant(
        _ reminder: Reminder,
        settings: ReminderCore.Settings,
        isPreview: Bool = false,
        warningFor takeoverAt: Date? = nil
    ) {
        if importantPanel != nil || screens.isEmpty {
            if isPreview {
                closeImportantPanel()
            } else {
                // One is already waiting to be answered, or there is no
                // display to show this one on just now. The same reminder
                // firing again (a repeating one left unanswered) adds nothing;
                // a different one queues and appears once this is dealt with.
                // A warning and its reminder are different cards.
                let isWarning = takeoverAt != nil
                let alreadyPending =
                    (importantShowing.map {
                        $0.reminder.id == reminder.id && ($0.warningFor != nil) == isWarning
                    } ?? false)
                    || importantQueue.contains {
                        $0.reminder.id == reminder.id && ($0.warningFor != nil) == isWarning
                    }
                if !alreadyPending { importantQueue.append((reminder, settings, takeoverAt)) }
                return
            }
        }
        displayImportant(
            reminder, settings: settings, isPreview: isPreview, warningFor: takeoverAt
        )
    }

    private func displayImportant(
        _ reminder: Reminder,
        settings: ReminderCore.Settings,
        isPreview: Bool,
        warningFor takeoverAt: Date? = nil
    ) {
        guard let screen = NSScreen.main ?? NSScreen.screens.first else { return }

        // The sound a notification would have carried. Played here because
        // the card is ours; a preview plays it too, since hearing the reminder
        // is part of previewing it. A warning plays its own sound — the
        // reminder's belongs to the takeover — unless the reminder asks for a
        // quiet warning.
        if takeoverAt != nil {
            if Scheduler.warningPlaysSound(for: reminder, settings: settings) {
                Sounds.play(named: Scheduler.warningSound(for: reminder))
            }
        } else if settings.playsSound(for: reminder) {
            Sounds.play(named: reminder.soundName ?? "Glass")
        }

        let view: ImportantCardView
        if let takeoverAt {
            // The tick only takes the warning down: the takeover is the
            // reminder, and it still comes at its time.
            view = ImportantCardView(
                reminder: reminder,
                warning: .init(
                    title: Scheduler.warningTitle(for: reminder),
                    message: Scheduler.warningMessage(takeoverAt: takeoverAt)
                ),
                onComplete: { [weak self] in self?.dismissImportantAndAdvance() }
            )
        } else {
            view = ImportantCardView(
                reminder: reminder,
                onComplete: { [weak self] in
                    guard let self else { return }
                    if !isPreview { self.engine?.complete(id: reminder.id, answersFire: true) }
                    self.music.stopReminderMusic()
                    self.dismissImportantAndAdvance()
                },
                onSnooze: { [weak self] in
                    guard let self else { return }
                    if !isPreview { self.engine?.snooze(id: reminder.id) }
                    self.music.stopReminderMusic()
                    self.dismissImportantAndAdvance()
                }
            )
        }

        let size = Self.importantSize
        let margin: CGFloat = 16
        let origin = NSPoint(
            x: screen.visibleFrame.maxX - size.width - margin,
            y: screen.visibleFrame.maxY - size.height - margin
        )
        let panel = OverlayPanel(
            contentRect: NSRect(origin: origin, size: size), isInteractive: true
        )
        panel.contentView = NSHostingView(rootView: view)
        panel.alphaValue = 0
        panel.orderFrontRegardless()
        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.25
            panel.animator().alphaValue = 1
        }
        importantPanel = panel
        importantShowing = (reminder, takeoverAt)

        // A Subtle card already in the corner moves down to make room.
        if let subtle = subtlePanel {
            let target = NSPoint(
                x: subtle.frame.origin.x,
                y: origin.y - 8 - subtle.frame.height
            )
            NSAnimationContext.runAnimationGroup { context in
                context.duration = 0.25
                subtle.animator().setFrameOrigin(target)
            }
        }
        // No self-dismiss: that is the whole point of this tier.
    }

    private func closeImportantPanel() {
        guard let panel = importantPanel else { return }
        importantPanel = nil
        importantShowing = nil
        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.2
            panel.animator().alphaValue = 0
        } completionHandler: {
            panel.orderOut(nil)
        }
        // Give the corner back to a Subtle card that was pushed down.
        if let subtle = subtlePanel, let screen = NSScreen.main {
            let target = NSPoint(
                x: subtle.frame.origin.x,
                y: screen.visibleFrame.maxY - 16 - subtle.frame.height
            )
            NSAnimationContext.runAnimationGroup { context in
                context.duration = 0.25
                subtle.animator().setFrameOrigin(target)
            }
        }
    }

    private func dismissImportantAndAdvance() {
        closeImportantPanel()
        showNextImportant()
    }

    private func showNextImportant() {
        if !screens.isEmpty, let next = importantQueue.first {
            importantQueue.removeFirst()
            displayImportant(
                next.reminder, settings: next.settings, isPreview: false,
                warningFor: next.warningFor
            )
        }
    }

    /// Takes the current card down and shows the next queued one, if any.
    private func dismissSubtleAndAdvance() {
        closeSubtlePanel()
        showNextSubtle()
    }

    private func showNextSubtle() {
        if !screens.isEmpty, let next = subtleQueue.first {
            subtleQueue.removeFirst()
            displaySubtle(
                next.reminder, settings: next.settings,
                isPreview: false, minimumSeconds: next.minimumSeconds,
                startsMusic: next.startsMusic
            )
        }
    }

    private func closeSubtlePanel() {
        subtleDismissTask?.cancel()
        subtleDismissTask = nil
        guard let panel = subtlePanel else { return }
        subtlePanel = nil
        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.2
            panel.animator().alphaValue = 0
        } completionHandler: {
            panel.orderOut(nil)
        }
    }
}

enum Sounds {
    /// Plays a named system sound, ignoring names macOS does not know.
    static func play(named name: String) {
        NSSound(named: name)?.play()
    }

    /// System sounds offered in the reminder editor.
    static let available: [String] = [
        "Basso", "Blow", "Bottle", "Frog", "Funk", "Glass", "Hero",
        "Morse", "Ping", "Pop", "Purr", "Sosumi", "Submarine", "Tink",
    ]
}
