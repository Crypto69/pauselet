import SwiftUI
import Combine
import BackgroundTasks
import UserNotifications
import ReminderCore
import ReminderAI

/// Owns the engine and every iOS delivery surface, and keeps the two worlds —
/// the live in-app engine and the system's pre-scheduled notifications and
/// alarms — telling the same story.
///
/// The macOS app is a resident tick loop; iOS inverts that (§3.3 of the plan):
/// while the app is frontmost a timer ticks the engine and reminders present
/// in-app, and the moment it leaves the foreground everything upcoming is
/// handed to the system as scheduled notifications (subtle/normal/important)
/// and AlarmKit alarms (critical). Every return to the foreground reconciles
/// what the system did in the meantime — *before* the first tick, as the
/// engine's contract requires — then re-schedules.
@MainActor
final class AppModel: NSObject, ObservableObject, ReminderPresenting {

    static let shared = AppModel(
        store: try? FileDataStore(),
        notifications: NotificationScheduler(),
        alarms: CriticalAlarmController()
    )

    /// Replaced once, if the app was launched before the phone's first unlock
    /// (see `loadIfReadable`).
    @Published private(set) var engine: ReminderEngine
    /// The user's data, or `nil` if the container is somehow unwritable.
    private let store: FileDataStore?
    /// Launched before the first unlock after a restart (an alarm's Stop
    /// button can do that), when iOS keeps the user's data unreadable.
    /// `engine` is then an empty stand-in that saves nowhere, and nothing is
    /// scheduled from it: that would cancel every real alarm.
    private(set) var isWaitingForUnlock: Bool
    /// The reminder an alarm's Open button named while waiting.
    private var openWhenUnlocked: UUID?
    let notifications: NotificationScheduler
    let alarms: CriticalAlarmController
    /// The one speech synthesizer in the app, so the coach and the Settings
    /// Test button share a voice path — and so a cue is never spoken twice.
    let speech: SpeechCoach
    /// The API key and any interpretation in flight. Optional at runtime: with
    /// no key stored the importer uses the local parser and the app makes no
    /// network requests at all.
    let ai: AIImportController
    /// Decides when a finished takeover may be followed by the App Store's
    /// rating sheet (see `RatingPrompt` in the core).
    let rating: RatingPrompter

    // MARK: - In-app surfaces

    struct TakeoverItem: Identifiable, Equatable {
        let id = UUID()
        let reminder: Reminder
        let isPreview: Bool
        /// When the takeover went up: its countdown is this plus the
        /// activity's length, judged here by the clock so the Lock Screen's
        /// answers can be held to the same lock as the view's buttons.
        let startedAt = Date()

        /// Seconds left on the countdown, 0 without one.
        var remainingSeconds: Int {
            let total = reminder.activityDurationSeconds ?? 0
            return max(0, total - Int(Date().timeIntervalSince(startedAt)))
        }

        /// Whether the lock lets `action` answer this takeover right now.
        func permits(_ action: TakeoverAction) -> Bool {
            let level = isPreview ? .anytime : Scheduler.dismissal(for: reminder)
            switch action {
            case .complete: return Scheduler.canFinish(level, remaining: remainingSeconds)
            case .snooze: return Scheduler.canSnooze(level, remaining: remainingSeconds)
            }
        }
    }

    struct SubtleCardItem: Identifiable, Equatable {
        let id = UUID()
        let reminder: Reminder
        let dismissAfterSeconds: Int
        let isPreview: Bool
    }

    /// The critical takeover currently covering the app, if any.
    @Published var takeover: TakeoverItem?
    /// The subtle card currently overlaid on the app, if any.
    @Published var subtleCard: SubtleCardItem?
    /// Whether the scene is frontmost; the notification delegate consults this
    /// to decide between a system banner and the in-app surface.
    @Published private(set) var isActive = false
    /// Counts up each time the rating sheet should be requested. `RootView`
    /// watches it, because the request is made through the view's
    /// environment.
    @Published private(set) var ratingRequests = 0

    /// Takeovers that fired while another takeover was up. Only honoured while
    /// fresh — see `ReminderEngine.shouldPresentQueued`.
    private var takeoverQueue: [(reminder: Reminder, queuedAt: Date)] = []
    private var subtleQueue: [Reminder] = []
    private var subtleDismissTask: Task<Void, Never>?
    private var tickTimer: Timer?
    private var activationTask: Task<Void, Never>?
    /// The takeover a lock-screen notification has already been posted for,
    /// so backgrounding twice does not post it twice.
    private var handedOffTakeoverID: UUID?
    /// The request that carries it, so it can be taken down again once the
    /// takeover is answered in the app.
    private var handedOffRequestID: String?
    private var timeChangeObserver: NSObjectProtocol?
    private var unlockObserver: NSObjectProtocol?

    static let backgroundRefreshIdentifier = "com.pauselet.pauselet.refresh"

    init(
        store: FileDataStore?,
        notifications: NotificationScheduler,
        alarms: CriticalAlarmController
    ) {
        self.store = store
        // Falling back to memory keeps the app usable for the session even if
        // the container is somehow unwritable.
        let loaded = ReminderEngine(store: store ?? InMemoryDataStore(
            data: AppData(reminders: DefaultReminders.starterSet())
        ))
        // Asked after loading, so that a yes means the load can be relied on,
        // or can be made good by the engine's `reloadIfUnread()`.
        let isUnreadable = store.map { !Self.isReadable($0.fileURL) } ?? false
        isWaitingForUnlock = isUnreadable
        engine = isUnreadable ? ReminderEngine(store: InMemoryDataStore()) : loaded
        self.notifications = notifications
        self.alarms = alarms
        self.speech = SpeechCoach()
        self.ai = AIImportController()
        // Every iOS build comes from the App Store (or TestFlight, where the
        // system never shows the sheet).
        self.rating = RatingPrompter(
            mode: RatingPrompter.mode(isStoreBuild: true),
            version: Bundle.main.object(
                forInfoDictionaryKey: "CFBundleShortVersionString"
            ) as? String ?? ""
        )
        super.init()
        ai.model = AIImportModel.resolve(engine.settings.aiImportModel)
        engine.setPresenter(self)
        notifications.model = self
        alarms.model = self
        notifications.configure()
        alarms.startObserving()
        // A time-zone or clock change moves every absolute trigger relative
        // to the wall clock the user sees; rebuild the schedule from scratch.
        timeChangeObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.significantTimeChangeNotification,
            object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                await self.foldInExternalState()
                await self.rescheduleEverything()
            }
        }
        unlockObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.protectedDataDidBecomeAvailableNotification,
            object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.isWaitingForUnlock, self.loadIfReadable() else { return }
                await self.foldInExternalState()
                await self.rescheduleEverything()
            }
        }
    }

    // MARK: - Launching before the first unlock

    private static func isReadable(_ url: URL) -> Bool {
        guard FileManager.default.fileExists(atPath: url.path) else { return true }
        return (try? Data(contentsOf: url)) != nil
    }

    /// Loads the user's data if the launch came too early for it. While it
    /// returns false, nothing the user or the system did can be recorded.
    /// Called before anything is reconciled or scheduled, which follows.
    ///
    /// A new engine rather than the old one's `reloadIfUnread()`: that writes
    /// off overdue reminders as missed there and then, and here the fires the
    /// system delivered in the meantime have to be recorded first.
    @discardableResult
    func loadIfReadable() -> Bool {
        guard isWaitingForUnlock, let store else {
            // A read that failed for some other reason, and works now.
            if engine.reloadIfUnread() { setNeedsReschedule() }
            return true
        }
        guard Self.isReadable(store.fileURL) else { return false }
        isWaitingForUnlock = false
        engine = ReminderEngine(store: store)
        engine.setPresenter(self)
        ai.model = AIImportModel.resolve(engine.settings.aiImportModel)
        alarms.reloadRegistry()
        if let openWhenUnlocked {
            self.openWhenUnlocked = nil
            handleAlarmOpened(reminderID: openWhenUnlocked)
        }
        return true
    }

    // MARK: - Scene lifecycle

    /// Every path back to the foreground — cold launch, return from the
    /// background, return from the app switcher or Control Center — runs the
    /// same activation: reconcile what the system delivered, absorb what is
    /// stale, and only then start ticking. Ticking first would replay every
    /// delivered fire as a duplicate and stamp over the real ones.
    ///
    /// `.inactive` stops the tick loop as well as `.background` does. While
    /// inactive the app is not frontmost, so a scheduled notification for the
    /// same moment shows as a banner; a tick presenting it too is a
    /// duplicate, and a tick silencing an alarm in that window strands it.
    func scenePhaseChanged(_ phase: ScenePhase) {
        switch phase {
        case .active:
            isActive = true
            loadIfReadable()
            activationTask?.cancel()
            activationTask = Task { await self.activate() }
        case .inactive:
            isActive = false
            activationTask?.cancel()
            stopTicking()
        case .background:
            isActive = false
            activationTask?.cancel()
            stopTicking()
            scheduleBackgroundRefresh()
            handOffUnacknowledgedTakeover()
            Task { await self.rescheduleEverything() }
        @unknown default:
            break
        }
    }

    private func activate() async {
        _ = await notifications.requestAuthorizationIfNeeded()
        await alarms.requestAuthorizationIfNeeded()
        guard !Task.isCancelled else { return }
        await reconcile()
        // The scene may have left the foreground while that ran (a permission
        // dialog alone does it); the next activation will tick.
        guard !Task.isCancelled, isActive else { return }
        startTicking()
    }

    /// Reads what the system delivered while the app was away, folds it into
    /// engine state, absorbs anything stale, fires anything genuinely current,
    /// and re-schedules the future.
    func reconcile() async {
        await foldInExternalState()
        engine.tick()
        await rescheduleEverything()
    }

    /// The half of `reconcile()` that must run before the engine is mutated
    /// or the schedule rebuilt from a background launch — a notification
    /// action or an alarm intent — where no scene activation will do it.
    /// Rescheduling from un-reconciled state would project every reminder
    /// whose notification already fired as overdue and deliver it again.
    private func foldInExternalState() async {
        guard loadIfReadable() else { return }
        let now = Date()
        let fires = await notifications.deliveredExternalFires()
        engine.recordExternalFires(fires)
        await alarms.reconcile(now: now)
        // Anything still overdue past the grace window fell due while nothing
        // could deliver it (a cleared notification, a slot beyond the budget
        // horizon). Its moment has passed: absorb, don't replay.
        engine.absorbBacklogFromDowntime()
    }

    // MARK: - Rescheduling

    private var rescheduleGeneration = 0
    private var rescheduleChain: Task<Void, Never>?

    /// Brings every scheduled notification and alarm in line with current
    /// engine state, and returns once that is done.
    ///
    /// Passes are serialised and coalesced: a pass never overlaps another (an
    /// older pass could otherwise re-add requests a newer one had just
    /// cleared), and any pass superseded before it starts is skipped, since
    /// the newer one rebuilds from the latest state anyway. Each pass runs
    /// under a background-task assertion, so a pass started on the way to
    /// the background — or from a notification action or alarm intent that
    /// launched the app in the background — is not cut off by suspension,
    /// leaving the app with nothing scheduled for days.
    func rescheduleEverything() async {
        rescheduleGeneration += 1
        let generation = rescheduleGeneration
        let previous = rescheduleChain
        let task = Task { @MainActor in
            await previous?.value
            guard generation == self.rescheduleGeneration else { return }
            let assertion = BackgroundAssertion(name: "Pauselet reschedule")
            defer { assertion.end() }
            await self.runReschedulePass()
        }
        rescheduleChain = task

        // Wait until the chain is quiet, so a caller that must not return
        // before the schedule is armed (an intent, a notification response)
        // really does wait, even if its own pass was superseded.
        var awaited = task
        while true {
            await awaited.value
            guard let latest = rescheduleChain, latest != awaited else { break }
            awaited = latest
        }
    }

    private func runReschedulePass() async {
        // The alarms and notifications already set are the user's; without
        // their reminders to compare against, every one would be cancelled.
        guard !isWaitingForUnlock else { return }
        engine.reloadIfUnread()
        let reminders = engine.reminders
        let settings = engine.settings
        let now = Date()
        let carried = await alarms.sync(reminders: reminders, settings: settings, now: now)
        await notifications.refill(
            reminders: reminders, settings: settings, now: now, alarmsCarrying: carried
        )
    }

    /// Fire-and-forget wrapper for call sites inside synchronous UI actions.
    /// Coalesced with every other pending reschedule.
    func setNeedsReschedule() {
        Task { await self.rescheduleEverything() }
    }

    // MARK: - Ticking (foreground only)

    private static let tickInterval: TimeInterval = 5

    private func startTicking() {
        guard tickTimer == nil else { return }
        let timer = Timer.scheduledTimer(
            withTimeInterval: Self.tickInterval, repeats: true
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if self.isWaitingForUnlock {
                    await self.reconcile()
                } else {
                    self.loadIfReadable()
                    self.engine.tick()
                }
            }
        }
        RunLoop.main.add(timer, forMode: .common)
        tickTimer = timer
        engine.tick()
    }

    private func stopTicking() {
        tickTimer?.invalidate()
        tickTimer = nil
    }

    // MARK: - ReminderPresenting

    func present(_ reminder: Reminder, settings: ReminderCore.Settings) {
        route(reminder, settings: settings, isPreview: false)
    }

    /// Nothing to do here: every warning is a pre-scheduled notification
    /// (see `NotificationPlan`), shown even while the app is open, so a live
    /// post from the tick would only duplicate it.
    func presentWarning(
        _ reminder: Reminder, takeoverAt: Date, settings: ReminderCore.Settings
    ) {}

    /// Shows `reminder` exactly as it would appear when it fires, without
    /// touching schedule or history. Buttons on previewed surfaces only close
    /// them.
    func preview(_ reminder: Reminder) {
        route(reminder, settings: engine.settings, isPreview: true)
    }

    private func route(_ reminder: Reminder, settings: ReminderCore.Settings, isPreview: Bool) {
        switch reminder.priority {
        case .subtle:
            showSubtle(reminder, settings: settings, isPreview: isPreview)
        case .normal, .important:
            // A real notification even in the foreground, so it lands in
            // Notification Center exactly as it would have in the background.
            if isPreview {
                notifications.postPreview(reminder, settings: settings)
            } else {
                notifications.postImmediate(reminder, settings: settings)
            }
        case .critical:
            // The AlarmKit alarm for this same moment may be sounding the
            // system alert; the in-app takeover replaces it — and so must be
            // as audible as the alarm was: the piercing route ignores the
            // Ring/Silent switch, as the editor promises for this tier.
            if !isPreview {
                alarms.stopIfAlerting(reminder.id)
            }
            if settings.playsSound(for: reminder) {
                Sounds.play(named: Sounds.criticalSound(for: reminder), route: .piercing)
            }
            showTakeover(reminder, isPreview: isPreview)
        }
    }

    func dismissAll() {
        takeoverQueue.removeAll()
        subtleQueue.removeAll()
        subtleDismissTask?.cancel()
        subtleDismissTask = nil
        takeover = nil
        subtleCard = nil
    }

    // MARK: - Critical takeover

    private func showTakeover(_ reminder: Reminder, isPreview: Bool) {
        if let current = takeover {
            if isPreview {
                takeover = nil
            } else if current.reminder.id == reminder.id {
                // Already on screen for this reminder (an alarm and a tick can
                // race to present the same fire); nothing to add.
                return
            } else {
                takeoverQueue.append((reminder, Date()))
                return
            }
        }
        takeover = TakeoverItem(reminder: reminder, isPreview: isPreview)
    }

    /// Presents the takeover because the user tapped an alarm's "Open" button.
    /// They explicitly asked to see it, so it replaces whatever is up.
    func presentAlarmTakeover(reminderID: UUID) {
        guard let reminder = engine.reminder(withID: reminderID) else { return }
        alarms.stopIfAlerting(reminderID)
        if let current = takeover, !current.isPreview {
            if current.reminder.id == reminderID {
                withdrawHandedOffCopy(of: current)
            } else {
                // Not answered yet, so it must not vanish with the screen.
                handOffUnacknowledgedTakeover()
            }
        }
        takeover = TakeoverItem(reminder: reminder, isPreview: false)
    }

    /// A takeover left unacknowledged when the app leaves the foreground
    /// would otherwise exist only inside a suspended process — and not at all
    /// if iOS ends that process. Hand the occurrence to the lock screen as a
    /// time-sensitive notification, whose buttons feed the same engine.
    private func handOffUnacknowledgedTakeover() {
        guard let takeover, !takeover.isPreview, handedOffTakeoverID != takeover.id else { return }
        handedOffTakeoverID = takeover.id
        // The copy offers only what the takeover does: a held takeover's
        // notification has no Done button to hand the user on the way out.
        handedOffRequestID = notifications.postImmediate(
            takeover.reminder,
            settings: engine.settings,
            dismissal: Scheduler.dismissal(for: takeover.reminder)
        )
    }

    /// Takes the lock-screen copy down once its takeover has been answered
    /// here, so its buttons cannot act on the reminder a second time.
    private func withdrawHandedOffCopy(of item: TakeoverItem) {
        // The copy may be another reminder's, still waiting for its answer.
        guard handedOffTakeoverID == item.id else { return }
        if let handedOffRequestID {
            notifications.removeDelivered(identifiers: [handedOffRequestID])
        }
        handedOffRequestID = nil
        handedOffTakeoverID = nil
    }

    enum TakeoverAction {
        case complete
        case snooze
    }

    /// - Parameter byPerson: False when the countdown finished the takeover
    ///   by itself, which may have happened with nobody there.
    func acknowledgeTakeover(_ item: TakeoverItem, action: TakeoverAction, byPerson: Bool = true) {
        if !item.isPreview {
            switch action {
            case .complete: engine.complete(id: item.reminder.id, answersFire: true)
            case .snooze: engine.snooze(id: item.reminder.id)
            }
            alarms.stopIfAlerting(item.reminder.id)
        }
        advanceTakeoverQueue(afterAcknowledging: item.reminder.id)
        setNeedsReschedule()
        // The person tapped Done on a break or an exercise session here in
        // the app, and nothing queued took its place: the one moment a
        // rating may be asked for. Answers given on the Lock Screen never
        // reach this, and neither does a takeover that finished by itself.
        if byPerson, !item.isPreview, action == .complete, takeover == nil {
            rating.takeoverFinished(
                events: engine.events,
                unless: { [weak self] in
                    guard let self else { return true }
                    return !self.isActive || self.takeover != nil || self.subtleCard != nil
                },
                ask: { [weak self] in
                    guard let self else { return false }
                    self.ratingRequests += 1
                    return true
                }
            )
        }
    }

    /// Whether `reminder` has been answered since something of it was
    /// delivered at `deliveredAt`: done or dismissed since then, or snoozed
    /// and not back yet. Compared in the whole seconds the engine keeps.
    private func isAnswered(_ reminder: Reminder, since deliveredAt: Date) -> Bool {
        let now = Date()
        // A snooze that has run out is what was delivered, or came after it.
        if let snoozedUntil = reminder.snoozedUntil { return snoozedUntil > now }
        guard var answeredAt = reminder.lastAcknowledgedAt else { return false }
        if answeredAt > now {
            // Done early: stamped with the slot it was for, still to come.
            // History has when it was really given.
            guard let given = engine.events.last(where: {
                $0.reminderID == reminder.id && $0.outcome == .completed
            }) else { return false }
            answeredAt = given.date
        }
        return answeredAt.timeIntervalSince1970 >= deliveredAt.timeIntervalSince1970.rounded(.down)
    }

    /// Closes the takeover of `id`, if it is up: it was answered on the Lock
    /// Screen, and its own Done must not count a second time.
    private func closeTakeover(answered id: UUID) {
        guard let takeover, !takeover.isPreview, takeover.reminder.id == id else { return }
        alarms.stopIfAlerting(id)
        advanceTakeoverQueue(afterAcknowledging: id)
    }

    /// Closes the takeover and shows the next queued one that is still fresh.
    /// Stale entries are dropped and recorded as missed — acknowledging one
    /// overlay after falling asleep must not hand the user the next, and the
    /// next. Policy lives in `ReminderEngine.shouldPresentQueued`.
    private func advanceTakeoverQueue(afterAcknowledging acknowledgedID: UUID) {
        let now = Date()
        var dropped: [Reminder] = []
        takeoverQueue.removeAll { entry in
            let keep = ReminderEngine.shouldPresentQueued(
                reminderID: entry.reminder.id,
                queuedAt: entry.queuedAt,
                acknowledgedID: acknowledgedID,
                now: now
            )
            if !keep { dropped.append(entry.reminder) }
            return !keep
        }
        engine.recordMissedPresentations(dropped)

        if let takeover { withdrawHandedOffCopy(of: takeover) }
        takeover = nil
        if !takeoverQueue.isEmpty {
            let next = takeoverQueue.removeFirst()
            takeover = TakeoverItem(reminder: next.reminder, isPreview: false)
        }
    }

    // MARK: - Subtle card

    private func showSubtle(
        _ reminder: Reminder, settings: ReminderCore.Settings, isPreview: Bool
    ) {
        if subtleCard != nil {
            if isPreview {
                closeSubtleCard()
            } else {
                subtleQueue.append(reminder)
                return
            }
        }
        displaySubtle(reminder, settings: settings, isPreview: isPreview)
    }

    private func displaySubtle(
        _ reminder: Reminder, settings: ReminderCore.Settings, isPreview: Bool
    ) {
        let seconds = max(2, reminder.displaySeconds ?? settings.subtleDisplaySeconds)
        withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
            subtleCard = SubtleCardItem(
                reminder: reminder, dismissAfterSeconds: seconds, isPreview: isPreview
            )
        }
        subtleDismissTask?.cancel()
        subtleDismissTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds) * 1_000_000_000)
            guard !Task.isCancelled else { return }
            self?.dismissSubtleAndAdvance()
        }
    }

    /// The user tapped the card's checkmark (`completed`) or it timed out.
    func acknowledgeSubtle(completed: Bool) {
        if let card = subtleCard, completed, !card.isPreview {
            engine.complete(id: card.reminder.id, answersFire: true)
            setNeedsReschedule()
        }
        dismissSubtleAndAdvance()
    }

    private func dismissSubtleAndAdvance() {
        closeSubtleCard()
        if !subtleQueue.isEmpty {
            let next = subtleQueue.removeFirst()
            displaySubtle(next, settings: engine.settings, isPreview: false)
        }
    }

    private func closeSubtleCard() {
        subtleDismissTask?.cancel()
        subtleDismissTask = nil
        withAnimation(.easeOut(duration: 0.2)) {
            subtleCard = nil
        }
    }

    // MARK: - Notification responses

    /// Routes a tapped notification action back to the engine, mirroring the
    /// macOS `NotificationPresenter` mapping, and returns once the follow-up
    /// schedule is armed (the response may have launched the app in the
    /// background, where nothing runs after the handler returns).
    ///
    /// - Parameter firedAt: The stamp of a pre-scheduled notification, `nil`
    ///   for one posted by the running app, whose fire is already recorded.
    func handleNotificationResponse(
        reminderID: UUID, action: NotificationScheduler.ResponseAction,
        requestIdentifier: String, firedAt: Date? = nil, deliveredAt: Date
    ) async {
        loadIfReadable()
        if let firedAt {
            engine.recordExternalFire(id: reminderID, at: firedAt, deliveredAt: deliveredAt)
        }
        // A background launch: fold in what the system delivered first, or the
        // reschedule below re-delivers every other pending reminder.
        await foldInExternalState()
        answerNotification(
            reminderID: reminderID, action: action,
            requestIdentifier: requestIdentifier, deliveredAt: deliveredAt
        )
        await rescheduleEverything()
    }

    private func answerNotification(
        reminderID: UUID, action: NotificationScheduler.ResponseAction,
        requestIdentifier: String, deliveredAt: Date
    ) {
        guard let reminder = engine.reminder(withID: reminderID) else { return }
        let onScreen = takeover.flatMap {
            !$0.isPreview && $0.reminder.id == reminderID ? $0 : nil
        }
        let isHandedOffCopy = requestIdentifier == handedOffRequestID

        switch action {
        case .complete, .open:
            // Several notifications of one reminder can be waiting, and the
            // answer to one settles them all.
            guard !isAnswered(reminder, since: deliveredAt) else { return }
            if let onScreen, !onScreen.permits(.complete) {
                // Still held by its timer: a tap just brings the app, and the
                // locked takeover, back. The tap used up the copy, so leaving
                // again posts another.
                if isHandedOffCopy {
                    handedOffRequestID = nil
                    handedOffTakeoverID = nil
                }
                return
            }
            if onScreen == nil, reminder.priority == .critical,
               Scheduler.dismissal(for: reminder) != .anytime {
                // iOS ended the app, and the takeover's clock went with it.
                // Nobody can say the timer was seen through, so it comes up
                // again, as it does after the system alarm's Stop. The Done
                // button leaves the app in the background, so there it goes
                // back to the Lock Screen too.
                presentAlarmTakeover(reminderID: reminderID)
                if action == .complete { handOffUnacknowledgedTakeover() }
                return
            }
            engine.complete(id: reminderID, answersFire: true)
            closeTakeover(answered: reminderID)

        case .snooze:
            if let onScreen, !onScreen.permits(.snooze) { return }
            engine.snooze(id: reminderID)
            closeTakeover(answered: reminderID)

        case .dismiss:
            if onScreen != nil {
                // Clearing a notification of a takeover still on screen is
                // tidying, not answering it: the takeover's own Done must
                // still count as the acknowledgement.
                if isHandedOffCopy { handedOffRequestID = nil }
                return
            }
            // Likewise clearing an old notification when the reminder has
            // fired again since: the newer one's Done may be about to follow.
            // A second's margin, because the engine keeps whole seconds.
            let hasFiredSince = engine.events.contains {
                $0.reminderID == reminderID && $0.outcome == .fired
                    && $0.date > deliveredAt.addingTimeInterval(1)
            }
            guard !hasFiredSince, !isAnswered(reminder, since: deliveredAt) else { return }
            engine.dismiss(id: reminderID)
        }
    }

    // MARK: - Alarm callbacks (from App Intents and alarmUpdates)

    /// The system alarm's Stop button: the user said "done" without opening
    /// the app. The fire is recorded first so history and adherence see it.
    /// Returns once the next occurrence is armed — the intent runs in a
    /// background launch that can be suspended the moment it returns.
    func handleAlarmStopped(reminderID: UUID) async {
        guard loadIfReadable() else {
            // Before the first unlock there is no reminder to mark done. The
            // fire is recorded, and the next one armed, once there is: when
            // the phone is unlocked, or failing that at a refresh.
            scheduleBackgroundRefresh()
            return
        }
        let fire = alarms.expectedFire(for: reminderID)
        if let fire {
            engine.recordExternalFire(
                id: reminderID, at: fire.stampDate, deliveredAt: fire.fireDate
            )
        }
        // A background launch: see `handleNotificationResponse`.
        await foldInExternalState()
        // Answered in the app while the alarm was still sounding.
        if let fire, let reminder = engine.reminder(withID: reminderID),
           isAnswered(reminder, since: fire.fireDate) {
            await rescheduleEverything()
            return
        }
        // A reminder held by its timer cannot be finished from the system
        // alert, whose Stop is not Pauselet's to gate: stopping it brings
        // the takeover up instead — locked, its clock running from now —
        // and hands it to the Lock Screen, as the editor promises.
        if let reminder = engine.reminder(withID: reminderID),
           Scheduler.dismissal(for: reminder) != .anytime {
            presentAlarmTakeover(reminderID: reminderID)
            handOffUnacknowledgedTakeover()
        } else {
            engine.complete(id: reminderID, answersFire: true)
            closeTakeover(answered: reminderID)
        }
        await rescheduleEverything()
    }

    /// The system alarm's "Open" button.
    func handleAlarmOpened(reminderID: UUID) {
        guard loadIfReadable() else {
            openWhenUnlocked = reminderID
            return
        }
        if let fire = alarms.expectedFire(for: reminderID) {
            engine.recordExternalFire(
                id: reminderID, at: fire.stampDate, deliveredAt: fire.fireDate
            )
        }
        presentAlarmTakeover(reminderID: reminderID)
    }

    /// An alarm started alerting while the app is frontmost: silence the
    /// system alert and show the real takeover instead.
    func handleAlarmAlerting(reminderID: UUID) {
        // Only once the tick loop is running: before that the activation's
        // reconcile has not run, and a tick here would replay delivered fires.
        guard tickTimer != nil else { return }
        guard let reminder = engine.reminder(withID: reminderID) else { return }
        alarms.stopIfAlerting(reminderID)
        // The tick will stamp and present it within seconds; presenting here
        // just avoids a blank gap. Dedupe happens in showTakeover.
        engine.tick()
        if takeover?.reminder.id != reminder.id {
            showTakeover(reminder, isPreview: false)
        }
    }

    // MARK: - Background refresh

    static func registerBackgroundRefresh() {
        BGTaskScheduler.shared.register(
            forTaskWithIdentifier: backgroundRefreshIdentifier, using: nil
        ) { task in
            let completion = OnceFlag()
            // The next request is submitted before any work, so an overrun
            // can neither throttle future refreshes nor break the chain.
            let work = Task { @MainActor in
                let model = AppModel.shared
                model.scheduleBackgroundRefresh()
                await model.reconcile()
                if completion.claim() { task.setTaskCompleted(success: true) }
            }
            task.expirationHandler = {
                work.cancel()
                if completion.claim() { task.setTaskCompleted(success: false) }
            }
        }
    }

    private func scheduleBackgroundRefresh() {
        let request = BGAppRefreshTaskRequest(identifier: Self.backgroundRefreshIdentifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 60 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }
}

/// Keeps the app alive long enough to finish a scheduling pass once it has
/// left the foreground. iOS grants a short window on request; without asking,
/// the process can be suspended mid-pass with half the schedule missing.
@MainActor
private final class BackgroundAssertion {
    private var identifier: UIBackgroundTaskIdentifier = .invalid

    init(name: String) {
        identifier = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            // Out of time: release the assertion rather than be killed. The
            // pass that was running will be redone at the next foreground.
            Task { @MainActor [weak self] in self?.end() }
        }
    }

    func end() {
        guard identifier != .invalid else { return }
        UIApplication.shared.endBackgroundTask(identifier)
        identifier = .invalid
    }
}

/// A claim that exactly one of several racing parties wins.
private final class OnceFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var claimed = false

    func claim() -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard !claimed else { return false }
        claimed = true
        return true
    }
}
