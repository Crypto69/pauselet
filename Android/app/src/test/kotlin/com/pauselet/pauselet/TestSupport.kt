package com.pauselet.pauselet

import com.pauselet.core.AIImportController
import com.pauselet.core.AppData
import com.pauselet.core.DateProviding
import com.pauselet.core.InMemoryDataStore
import com.pauselet.core.InMemorySecretStore
import com.pauselet.core.Priority
import com.pauselet.core.RatingPrompt
import com.pauselet.core.RatingPrompter
import com.pauselet.core.RatingRecordStoring
import com.pauselet.core.Reminder
import com.pauselet.core.ReminderEngine
import com.pauselet.core.ReminderEvent
import com.pauselet.core.Schedule
import com.pauselet.core.Settings
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.delivery.BootSnapshot
import com.pauselet.pauselet.delivery.Note
import com.pauselet.pauselet.delivery.Platform
import com.pauselet.pauselet.delivery.ShownNote
import com.pauselet.pauselet.delivery.SoundRoute
import com.pauselet.pauselet.delivery.WakePlan
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

val UTC: ZoneId = ZoneId.of("UTC")

/** A wall-clock moment in March 2026, whose 9th is a Monday. */
fun march(day: Int, hour: Int, minute: Int = 0): Instant =
    LocalDateTime.of(2026, 3, day, hour, minute).atZone(UTC).toInstant()

/** When every [TestApp] starts, and when the reminders below were created. */
val START: Instant = march(9, 9)

val WEEKDAYS = setOf(2, 3, 4, 5, 6)

fun minutes(count: Long): Duration = Duration.ofMinutes(count)
fun hours(count: Long): Duration = Duration.ofHours(count)
fun seconds(count: Long): Duration = Duration.ofSeconds(count)

fun reminder(
    priority: Priority, title: String = "Drink water", schedule: Schedule = Schedule.Interval(60),
) = Reminder(title = title, schedule = schedule, priority = priority, createdAt = START)

/** A Critical reminder; the five-minute countdown gives [dismissal] something to hold for. */
fun critical(
    title: String = "Tilt back",
    dismissal: TakeoverDismissal? = null,
    countdown: Int? = 300,
    schedule: Schedule = Schedule.Interval(60),
) = reminder(Priority.CRITICAL, title, schedule)
    .copy(activityDurationSeconds = countdown, dismissal = dismissal)

/** Stands in for Android: a notification shade, armed alarms and a loudspeaker. */
class RecordingPlatform : Platform {
    /** What is in the shade now, by tag. */
    val shade = linkedMapOf<String, Note>()
    val cancelled = mutableListOf<String>()
    val warningsPosted = mutableListOf<Note>()
    var plan = WakePlan()
        private set
    var snapshot = BootSnapshot(emptyList())
        private set
    val ringLimits = mutableMapOf<UUID, Instant>()
    var takeoverOpenings = 0
        private set
    val played = mutableListOf<Pair<String, SoundRoute>>()
    var bootDeliveries = listOf<ReminderEngine.ExternalFire>()

    override var shownWarnings: Map<UUID, Instant> = emptyMap()
    override var isDisplayOn = true

    override fun post(note: Note) {
        shade[note.tag] = note
        if (note.kind == Note.Kind.WARNING) warningsPosted += note
    }

    override fun cancel(tag: String) {
        cancelled += tag
        shade -= tag
    }

    override fun shown() = shade.values.map { ShownNote(it.tag, it.kind, it.reminderId) }

    override fun arm(plan: WakePlan) {
        this.plan = plan
    }

    override fun armRingLimit(reminderId: UUID, at: Instant?) {
        if (at == null) ringLimits -= reminderId else ringLimits[reminderId] = at
    }

    override fun openTakeover() {
        takeoverOpenings += 1
    }

    override fun play(sound: String, route: SoundRoute) {
        played += sound to route
    }

    override fun saveBootSnapshot(snapshot: BootSnapshot) {
        this.snapshot = snapshot
    }

    override fun takeBootDeliveries() = bootDeliveries.also { bootDeliveries = emptyList() }
}

/**
 * The whole app on a [RecordingPlatform]. Its clock follows the test's virtual
 * time, so [advance] moves both together and the app's own timers keep up.
 *
 * The helpers call the model in the order the two activities do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestApp(private val scope: TestScope, reminders: List<Reminder>, settings: Settings) {
    val platform = RecordingPlatform()
    private val store = InMemoryDataStore(AppData(reminders = reminders, settings = settings))
    private var origin = START

    val now: Instant get() = origin.plusMillis(scope.testScheduler.currentTime)

    private val ratingStore = object : RatingRecordStoring {
        override var record = RatingPrompt.Record()
    }
    val lastRatingRequest get() = ratingStore.record.lastAskedAt

    var model = launch()
        private set

    val engine get() = model.engine
    val takeover get() = model.surfaces.value.takeover
    val card get() = model.surfaces.value.subtleCard
    val ringing get() = model.surfaces.value.ringing

    /** Whether the store can be reached, and how often it has been asked. */
    var isStoreReachable = true
    var ratingRequests = 0
        private set

    private fun launch() = AppModel(
        engine = ReminderEngine(store, DateProviding { now }) { UTC },
        platform = platform,
        speech = { null },
        ai = AIImportController(InMemorySecretStore(), scope.backgroundScope),
        rating = RatingPrompter(
            mode = RatingPrompter.Mode.ALWAYS,
            version = "1.5.0",
            store = ratingStore,
            scope = scope.backgroundScope,
            now = { now },
            zone = { UTC },
        ),
        scope = scope.backgroundScope,
        clock = { now },
        zone = { UTC },
    )

    // MARK: Time

    /** Time passes with the process alive. Nothing fires unless something ticks. */
    fun advance(by: Duration) {
        scope.testScheduler.advanceTimeBy(by.toMillis())
        scope.testScheduler.runCurrent()
    }

    /** Time passes with nothing running: the phone is off, or its clock was moved. */
    fun skip(by: Duration) {
        origin = origin.plus(by)
    }

    /** Android ended the process and started it again. Only for when no screen is up. */
    fun relaunch() {
        model = launch()
    }

    /** [after] passes and the alarm armed for that moment goes off. */
    fun alarm(after: Duration = hours(1)) {
        advance(after)
        model.wake()
    }

    // MARK: Screens

    fun openApp() {
        model.requestRating = {
            ratingRequests += 1
            isStoreReachable
        }
        model.screenAppeared(AppModel.Screen.MAIN)
    }

    fun leaveApp() = model.screenDisappeared(AppModel.Screen.MAIN)

    /** The app is open when its reminder falls due, and the takeover covers it. */
    fun takeoverInApp(after: Duration = hours(1)): TakeoverSession {
        openApp()
        advance(after)
        model.screenAppeared(AppModel.Screen.TAKEOVER)
        leaveApp()
        return takeover!!
    }

    /** The phone, or the person tapping the notification, brings the takeover up. */
    fun openTakeover(reminder: Reminder, byPerson: Boolean): Boolean {
        val hasTakeover = model.takeoverOpened(reminder.id, byPerson)
        if (hasTakeover) model.screenAppeared(AppModel.Screen.TAKEOVER)
        return hasTakeover
    }

    fun leaveTakeover(byPerson: Boolean) {
        model.takeoverLeft(byPerson)
        model.screenDisappeared(AppModel.Screen.TAKEOVER)
    }

    /** The answered takeover closes, and the app is there underneath. */
    fun backToApp() {
        openApp()
        leaveTakeover(byPerson = false)
    }

    // MARK: Notifications

    fun note(reminder: Reminder): Note? = platform.shade[Note.reminderTag(reminder.id)]

    fun warning(reminder: Reminder): Note? = platform.shade[Note.warningTag(reminder.id)]

    /** Android has already cleared a swiped notification by the time it says so. */
    fun swipe(reminder: Reminder) {
        platform.shade -= Note.reminderTag(reminder.id)
        model.respond(reminder.id, NoteResponse.DISMISS)
    }

    // MARK: History

    fun outcomes(reminder: Reminder): List<ReminderEvent.Outcome> =
        engine.events.filter { it.reminderId == reminder.id }.map { it.outcome }
}

fun appTest(
    vararg reminders: Reminder, settings: Settings = Settings(), body: TestApp.() -> Unit,
) = runTest { TestApp(this, reminders.toList(), settings).body() }
