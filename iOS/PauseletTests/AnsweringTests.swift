import XCTest
import ReminderCore
@testable import Pauselet

/// What an answer given outside the app does to the reminder. The one thing
/// it must never do is cost the user the next occurrence, so most of these
/// check that the engine's anchor (`lastFiredAt`) has not moved past the fire
/// being answered.
///
/// The model is the real one; only the calls that reach the system are
/// replaced, so nothing is posted and no alarm is set.
@MainActor
final class AnsweringTests: XCTestCase {

    private final class StubNotifications: NotificationScheduler {
        private(set) var posted: [String] = []
        private(set) var removed: [String] = []
        private(set) var refills: [[Reminder]] = []

        var delivered: [ReminderEngine.ExternalFire] = []

        override func configure() {}
        override func deliveredExternalFires() async -> [ReminderEngine.ExternalFire] { delivered }
        override func refill(
            reminders: [Reminder], settings: ReminderCore.Settings, now: Date,
            alarmsCarrying: Set<UUID>
        ) async {
            refills.append(reminders)
        }
        override func postImmediate(
            _ reminder: Reminder, settings: ReminderCore.Settings, dismissal: TakeoverDismissal
        ) -> String {
            posted.append("copy-\(posted.count + 1)")
            return posted.last!
        }
        override func removeDelivered(identifiers: [String]) { removed += identifiers }
    }

    private final class StubAlarms: CriticalAlarmController {
        var fire: ExpectedFire?
        private(set) var syncs: [[Reminder]] = []

        override func startObserving() {}
        override func expectedFire(for reminderID: UUID, at now: Date) -> ExpectedFire? { fire }
        override func reconcile(now: Date) async {}
        override func reloadRegistry() {}
        override func stopIfAlerting(_ reminderID: UUID) {}
        override func sync(
            reminders: [Reminder], settings: ReminderCore.Settings, now: Date
        ) async -> Set<UUID> {
            syncs.append(reminders)
            return Set(reminders.map(\.id))
        }
    }

    private var directory: URL!
    private var notifications: StubNotifications!
    private var alarms: StubAlarms!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try FileManager.default.removeItem(at: directory)
    }

    private var fileURL: URL { directory.appendingPathComponent("data.json") }

    /// A launch: a new model over the same file, as after iOS ended the app.
    private func launch() -> AppModel {
        notifications = StubNotifications()
        alarms = StubAlarms()
        return AppModel(
            store: FileDataStore(fileURL: fileURL), notifications: notifications, alarms: alarms
        )
    }

    private func launch(with reminder: Reminder, events: [ReminderEvent] = []) throws -> AppModel {
        try FileDataStore(fileURL: fileURL).save(AppData(reminders: [reminder], events: events))
        return launch()
    }

    private let now = Date()

    /// Whole seconds, like everything the engine keeps.
    private func ago(_ seconds: TimeInterval) -> Date {
        Date(timeIntervalSince1970: (now.timeIntervalSince1970 - seconds).rounded())
    }

    /// Every day at the minute that was `seconds` ago.
    private func daily(
        firedAgo seconds: TimeInterval, priority: Priority = .important,
        countdown: Int? = nil, dismissal: TakeoverDismissal? = nil
    ) -> Reminder {
        let slot = Calendar.current.dateComponents([.hour, .minute], from: ago(seconds))
        let start = Calendar.current.date(
            bySettingHour: slot.hour!, minute: slot.minute!, second: 0, of: ago(seconds)
        )!
        return Reminder(
            title: "Tablets",
            schedule: .dailyAt(hour: slot.hour!, minute: slot.minute!, dayInterval: 1),
            priority: priority, activityDurationSeconds: countdown, dismissal: dismissal,
            lastFiredAt: start, createdAt: ago(10 * 86_400)
        )
    }

    private func respond(
        _ model: AppModel, _ action: NotificationScheduler.ResponseAction,
        to id: UUID, _ request: String = "other", firedAt: Date? = nil, deliveredAgo: TimeInterval
    ) async {
        await model.handleNotificationResponse(
            reminderID: id, action: action, requestIdentifier: request,
            firedAt: firedAt, deliveredAt: ago(deliveredAgo)
        )
    }

    private func outcomes(_ model: AppModel) -> [ReminderEvent.Outcome] {
        model.engine.events.map(\.outcome)
    }

    // MARK: - Two notifications of one reminder

    func testDoneOnTwoOldNotificationsKeepsTheNextOccurrence() async throws {
        let reminder = daily(firedAgo: 600)
        for newestFirst in [true, false] {
            let model = try launch(with: reminder)
            let deliveries: [TimeInterval] = newestFirst ? [600, 87_000] : [87_000, 600]
            for delivered in deliveries {
                await respond(model, .complete, to: reminder.id, deliveredAgo: delivered)
            }
            let after = try XCTUnwrap(model.engine.reminder(withID: reminder.id))
            XCTAssertEqual(after.lastFiredAt, reminder.lastFiredAt, "tomorrow's slot was used up")
            XCTAssertNotNil(after.lastAcknowledgedAt)
            XCTAssertEqual(outcomes(model), [.completed])
        }
    }

    /// The next one, a real fire, is still answered as usual.
    func testDoneStillCountsForAFireAfterTheLastAnswer() async throws {
        var reminder = daily(firedAgo: 600)
        let fired = reminder.lastFiredAt!
        reminder.lastFiredAt = fired.addingTimeInterval(-86_400)
        reminder.lastAcknowledgedAt = fired.addingTimeInterval(-86_000)
        let model = try launch(with: reminder)
        await respond(model, .complete, to: reminder.id, firedAt: fired, deliveredAgo: 600)
        XCTAssertEqual(model.engine.reminder(withID: reminder.id)?.lastFiredAt, fired)
        XCTAssertEqual(outcomes(model), [.fired, .completed])
    }

    /// An hour's peace is counted from the Done that mattered, not from
    /// tidying up an older notification afterwards.
    func testAnOldNotificationDoesNotPutOffAnIntervalReminder() async throws {
        var reminder = Reminder(
            title: "Shift", schedule: .interval(minutes: 60), createdAt: ago(86_400)
        )
        reminder.lastFiredAt = ago(1_800)
        reminder.lastAcknowledgedAt = ago(1_800)
        let model = try launch(with: reminder)
        await respond(model, .open, to: reminder.id, deliveredAgo: 5_400)
        XCTAssertEqual(
            model.engine.reminder(withID: reminder.id)?.lastFiredAt, reminder.lastFiredAt
        )
    }

    func testAnOldNotificationDoesNotCancelASnooze() async throws {
        var reminder = daily(firedAgo: 600)
        reminder.snoozedUntil = ago(-300)
        let model = try launch(with: reminder)
        await respond(model, .complete, to: reminder.id, deliveredAgo: 87_000)
        XCTAssertEqual(
            model.engine.reminder(withID: reminder.id)?.snoozedUntil, reminder.snoozedUntil
        )
    }

    /// Yesterday's is swiped away, then today's is marked done.
    func testClearingAnOldNotificationLeavesTheNewerOneToAnswer() async throws {
        var reminder = daily(firedAgo: 600)
        let fired = reminder.lastFiredAt!
        reminder.lastFiredAt = fired.addingTimeInterval(-86_400)
        let model = try launch(with: reminder)
        model.engine.recordExternalFire(id: reminder.id, at: fired)

        await respond(model, .dismiss, to: reminder.id, deliveredAgo: 87_000)
        XCTAssertNil(model.engine.reminder(withID: reminder.id)?.lastAcknowledgedAt)
        await respond(model, .complete, to: reminder.id, deliveredAgo: 600)
        XCTAssertEqual(outcomes(model), [.fired, .completed])
        XCTAssertEqual(model.engine.reminder(withID: reminder.id)?.lastFiredAt, fired)
    }

    /// Snoozed from an old notification although already done: it comes back,
    /// and its Done answers that, not tomorrow's.
    func testDoneAfterALateSnoozeKeepsTheNextOccurrence() async throws {
        var reminder = daily(firedAgo: 600)
        reminder.lastAcknowledgedAt = ago(500)
        let model = try launch(with: reminder)
        await respond(model, .snooze, to: reminder.id, deliveredAgo: 87_000)
        var snoozed = try XCTUnwrap(model.engine.reminder(withID: reminder.id))
        XCTAssertNotNil(snoozed.snoozedUntil)

        // The snooze ends and is delivered.
        snoozed.snoozedUntil = ago(30)
        model.engine.update(snoozed)
        await respond(model, .complete, to: reminder.id, deliveredAgo: 30)
        let after = try XCTUnwrap(model.engine.reminder(withID: reminder.id))
        XCTAssertEqual(after.lastFiredAt, reminder.lastFiredAt)
        XCTAssertNil(after.snoozedUntil)
    }

    // MARK: - After an early Done

    /// Tomorrow's slot, done `seconds` ago: the engine stamps both the fire
    /// and the answer with the slot, which is still to come.
    private func doneEarly(
        _ seconds: TimeInterval, priority: Priority = .important
    ) -> (reminder: Reminder, events: [ReminderEvent]) {
        var reminder = daily(firedAgo: 3_600, priority: priority)
        let slot = Calendar.current.date(byAdding: .day, value: 1, to: reminder.lastFiredAt!)!
        reminder.lastFiredAt = slot
        reminder.lastAcknowledgedAt = slot
        return (reminder, [ReminderEvent(
            reminderID: reminder.id, reminderTitle: reminder.title,
            date: ago(seconds), outcome: .completed
        )])
    }

    func testAnOldNotificationAfterAnEarlyDoneChangesNothing() async throws {
        let early = doneEarly(600)
        let model = try launch(with: early.reminder, events: early.events)
        for action in [NotificationScheduler.ResponseAction.complete, .open, .dismiss] {
            await respond(model, action, to: early.reminder.id, deliveredAgo: 3_600)
        }
        XCTAssertEqual(model.engine.reminder(withID: early.reminder.id), early.reminder)
        XCTAssertEqual(outcomes(model), [.completed])
    }

    /// The answer is stamped later than the notification without being newer:
    /// Done has to end the snooze, or it would come back again and again.
    func testDoneOnASnoozeAfterAnEarlyDoneEndsTheSnooze() async throws {
        var early = doneEarly(600, priority: .critical)
        early.reminder.snoozedUntil = ago(30)
        for viaAlarm in [false, true] {
            let model = try launch(with: early.reminder, events: early.events)
            if viaAlarm {
                alarms.fire = .init(fireDate: ago(30), stampDate: early.reminder.lastFiredAt!)
                await model.handleAlarmStopped(reminderID: early.reminder.id)
            } else {
                await respond(model, .complete, to: early.reminder.id, deliveredAgo: 30)
            }
            let after = try XCTUnwrap(model.engine.reminder(withID: early.reminder.id))
            XCTAssertNil(after.snoozedUntil)
            XCTAssertEqual(after.lastFiredAt, early.reminder.lastFiredAt)
            // Only an alarm leaves word that the snooze came back.
            XCTAssertEqual(
                outcomes(model),
                viaAlarm ? [.completed, .fired, .completed] : [.completed, .completed]
            )
        }
    }

    /// The slot was done early, but its alarm rang all the same. Whether or
    /// not the alarm is on record, Stop must leave the next slot alone.
    func testStoppingTheAlarmOfASlotDoneEarlyKeepsTheNextOne() async throws {
        var reminder = daily(firedAgo: 60, priority: .critical)
        reminder.lastAcknowledgedAt = reminder.lastFiredAt
        let slot = reminder.lastFiredAt!
        for isOnRecord in [true, false] {
            let model = try launch(with: reminder)
            alarms.fire = isOnRecord ? .init(fireDate: slot, stampDate: slot) : nil
            await model.handleAlarmStopped(reminderID: reminder.id)
            XCTAssertEqual(model.engine.reminder(withID: reminder.id)?.lastFiredAt, slot)
        }
    }

    /// The takeover and the card put up something that fired as well.
    func testDoneOnATakeoverOrCardNeverUsesUpTheNextSlot() throws {
        var reminder = daily(firedAgo: 60, priority: .critical)
        reminder.lastAcknowledgedAt = ago(-1)
        let model = try launch(with: reminder)
        model.presentAlarmTakeover(reminderID: reminder.id)
        model.acknowledgeTakeover(try XCTUnwrap(model.takeover), action: .complete)
        XCTAssertEqual(
            model.engine.reminder(withID: reminder.id)?.lastFiredAt, reminder.lastFiredAt
        )
        model.subtleCard = .init(reminder: reminder, dismissAfterSeconds: 5, isPreview: false)
        model.acknowledgeSubtle(completed: true)
        XCTAssertEqual(
            model.engine.reminder(withID: reminder.id)?.lastFiredAt, reminder.lastFiredAt
        )
    }

    /// The list's own Done is the one that does the coming slot early.
    func testDoneInTheListStillConsumesTheComingSlot() throws {
        var reminder = daily(firedAgo: 600)
        reminder.lastAcknowledgedAt = ago(500)
        let model = try launch(with: reminder)
        model.engine.complete(id: reminder.id)
        XCTAssertEqual(
            model.engine.reminder(withID: reminder.id)?.lastFiredAt,
            Calendar.current.date(byAdding: .day, value: 1, to: reminder.lastFiredAt!)
        )
    }

    // MARK: - The Lock Screen copy of a takeover

    private func leaveApp(_ model: AppModel) { model.scenePhaseChanged(.background) }

    func testAnsweringTheTakeoverTakesItsCopyDown() async throws {
        let reminder = daily(firedAgo: 60, priority: .critical)
        for action in [AppModel.TakeoverAction.complete, .snooze] {
            let model = try launch(with: reminder)
            model.presentAlarmTakeover(reminderID: reminder.id)
            leaveApp(model)
            XCTAssertEqual(notifications.posted, ["copy-1"])
            XCTAssertEqual(notifications.removed, [])

            model.acknowledgeTakeover(try XCTUnwrap(model.takeover), action: action)
            XCTAssertNil(model.takeover)
            XCTAssertEqual(notifications.removed, ["copy-1"])
        }
    }

    func testDoneOnACopyAlreadyAnsweredKeepsTheNextOccurrence() async throws {
        let reminder = daily(firedAgo: 60, priority: .critical)
        let model = try launch(with: reminder)
        model.presentAlarmTakeover(reminderID: reminder.id)
        leaveApp(model)
        model.acknowledgeTakeover(try XCTUnwrap(model.takeover), action: .complete)
        await respond(model, .complete, to: reminder.id, "copy-1", deliveredAgo: 0)
        XCTAssertEqual(
            model.engine.reminder(withID: reminder.id)?.lastFiredAt, reminder.lastFiredAt
        )
        XCTAssertEqual(outcomes(model), [.completed])
    }

    /// Opening another alarm must not drop the takeover it replaces, and
    /// answering that one must leave the first one's copy up.
    func testATakeoverReplacedUnansweredGoesToTheLockScreen() async throws {
        let first = daily(firedAgo: 60, priority: .critical)
        let second = daily(firedAgo: 30, priority: .critical)
        let model = try launch(with: first)
        model.engine.add(second)
        model.presentAlarmTakeover(reminderID: first.id)
        model.presentAlarmTakeover(reminderID: second.id)
        XCTAssertEqual(notifications.posted, ["copy-1"])
        model.acknowledgeTakeover(try XCTUnwrap(model.takeover), action: .complete)
        XCTAssertEqual(notifications.removed, [])
        XCTAssertNil(model.engine.reminder(withID: first.id)?.lastAcknowledgedAt)
    }

    func testStoppingTheAlarmClosesAnOlderTakeoverOfTheReminder() async throws {
        let reminder = daily(firedAgo: 60, priority: .critical)
        let model = try launch(with: reminder)
        model.presentAlarmTakeover(reminderID: reminder.id)
        leaveApp(model)
        await model.handleAlarmStopped(reminderID: reminder.id)
        XCTAssertNil(model.takeover)
        XCTAssertEqual(notifications.removed, ["copy-1"])
        XCTAssertEqual(outcomes(model), [.completed])
    }

    /// Marked done in the list while the alarm still sounds, then stopped.
    func testStoppingAnAlarmAlreadyAnsweredKeepsTheNextOccurrence() async throws {
        let reminder = daily(firedAgo: 60, priority: .critical)
        let model = try launch(with: reminder)
        alarms.fire = .init(fireDate: reminder.lastFiredAt!, stampDate: reminder.lastFiredAt!)
        model.engine.complete(id: reminder.id)
        await model.handleAlarmStopped(reminderID: reminder.id)
        XCTAssertEqual(
            model.engine.reminder(withID: reminder.id)?.lastFiredAt, reminder.lastFiredAt
        )
        XCTAssertEqual(outcomes(model), [.completed])
    }

    // MARK: - A takeover held by its timer

    func testACopyOfALockedTakeoverBringsItBackAfterTheAppWasEnded() async throws {
        for level in [TakeoverDismissal.locked, .snoozeOnly] {
            let reminder = daily(
                firedAgo: 60, priority: .critical, countdown: 300, dismissal: level
            )
            let first = try launch(with: reminder)
            first.presentAlarmTakeover(reminderID: reminder.id)
            leaveApp(first)

            let model = launch()
            await respond(model, .open, to: reminder.id, "copy-1", deliveredAgo: 30)
            let takeover = try XCTUnwrap(model.takeover)
            XCTAssertEqual(takeover.reminder.id, reminder.id)
            XCTAssertFalse(takeover.permits(.complete))
            XCTAssertNil(model.engine.reminder(withID: reminder.id)?.lastAcknowledgedAt)
            XCTAssertFalse(outcomes(model).contains(.completed))
            XCTAssertEqual(notifications.posted, [], "the tap already opens the app")
        }
    }

    /// Done on the notification that stands in for an alarm: the app stays in
    /// the background, so the reminder has to be put back on the Lock Screen.
    func testDoneOnALockedReminderInTheBackgroundLeavesACopy() async throws {
        let reminder = daily(
            firedAgo: 60, priority: .critical, countdown: 300, dismissal: .locked
        )
        let model = try launch(with: reminder)
        await respond(model, .complete, to: reminder.id, deliveredAgo: 60)
        XCTAssertNotNil(model.takeover)
        XCTAssertEqual(notifications.posted, ["copy-1"])
        XCTAssertEqual(outcomes(model), [])
    }

    /// The tap uses the copy up, so leaving again has to post another.
    func testALockedTakeoverGoesBackToTheLockScreenEachTime() async throws {
        let reminder = daily(
            firedAgo: 60, priority: .critical, countdown: 300, dismissal: .locked
        )
        let model = try launch(with: reminder)
        model.presentAlarmTakeover(reminderID: reminder.id)
        leaveApp(model)
        leaveApp(model)
        XCTAssertEqual(notifications.posted, ["copy-1"], "still there: no second one")
        await respond(model, .open, to: reminder.id, "copy-1", deliveredAgo: 0)
        XCTAssertNotNil(model.takeover)
        leaveApp(model)
        XCTAssertEqual(notifications.posted, ["copy-1", "copy-2"])
    }

    func testACopyWithoutALockIsDoneInOneTapAfterTheAppWasEnded() async throws {
        let reminder = daily(firedAgo: 60, priority: .critical, countdown: 300)
        let model = try launch(with: reminder)
        await respond(model, .open, to: reminder.id, "copy-1", deliveredAgo: 30)
        XCTAssertNil(model.takeover)
        XCTAssertEqual(outcomes(model), [.completed])
    }

    // MARK: - Launching before the first unlock

    private func setReadable(_ readable: Bool) throws {
        try FileManager.default.setAttributes(
            [.posixPermissions: readable ? 0o600 : 0o000], ofItemAtPath: fileURL.path
        )
    }

    func testAnUnreadableFileIsNeitherReplacedNorScheduledFrom() async throws {
        let reminder = daily(firedAgo: 60, priority: .critical)
        try FileDataStore(fileURL: fileURL).save(AppData(reminders: [reminder]))
        let saved = try Data(contentsOf: fileURL)
        try setReadable(false)

        let model = launch()
        XCTAssertTrue(model.isWaitingForUnlock)
        await model.handleAlarmStopped(reminderID: reminder.id)
        await model.reconcile()
        model.engine.persist()
        XCTAssertTrue(model.engine.reminders.isEmpty, "the starter set is not the user's")
        XCTAssertTrue(alarms.syncs.isEmpty, "every real alarm would have been cancelled")
        XCTAssertTrue(notifications.refills.isEmpty)

        try setReadable(true)
        XCTAssertEqual(try Data(contentsOf: fileURL), saved)

        await model.reconcile()
        XCTAssertFalse(model.isWaitingForUnlock)
        XCTAssertEqual(model.engine.reminders.map(\.id), [reminder.id])
        XCTAssertEqual(alarms.syncs.last?.map(\.id), [reminder.id])
        XCTAssertNil(
            model.engine.reminder(withID: reminder.id)?.lastAcknowledgedAt,
            "a Stop that could not be recorded is not a Done"
        )
    }

    /// What the system delivered before the unlock did reach the user: it is
    /// recorded as fired, and the next one counts from it, not from the unlock.
    func testFiresDeliveredBeforeTheUnlockAreNotWrittenOffAsMissed() async throws {
        let reminder = Reminder(
            title: "Shift", schedule: .interval(minutes: 60), priority: .critical,
            lastFiredAt: ago(5_400), createdAt: ago(86_400)
        )
        try FileDataStore(fileURL: fileURL).save(AppData(reminders: [reminder]))
        try setReadable(false)
        let model = launch()
        notifications.delivered = [.init(reminderID: reminder.id, stampDate: ago(1_800))]
        await model.reconcile()
        try setReadable(true)
        await model.reconcile()
        XCTAssertEqual(outcomes(model), [.fired])
        XCTAssertEqual(model.engine.reminder(withID: reminder.id)?.lastFiredAt, ago(1_800))
    }

    func testAnAlarmOpenedBeforeTheUnlockShowsItsTakeoverAfterIt() async throws {
        let reminder = daily(firedAgo: 60, priority: .critical)
        try FileDataStore(fileURL: fileURL).save(AppData(reminders: [reminder]))
        try setReadable(false)
        let model = launch()
        model.handleAlarmOpened(reminderID: reminder.id)
        XCTAssertNil(model.takeover)
        try setReadable(true)
        XCTAssertTrue(model.loadIfReadable())
        XCTAssertEqual(model.takeover?.reminder.id, reminder.id)
    }

    /// A first launch has no file, which is not the same as one it can't read.
    func testAFirstLaunchDoesNotWait() {
        let model = launch()
        XCTAssertFalse(model.isWaitingForUnlock)
        XCTAssertFalse(model.engine.reminders.isEmpty)
    }
}
