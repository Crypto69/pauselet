package com.pauselet.pauselet

import com.pauselet.core.AIImportController
import com.pauselet.core.AIImportModel
import com.pauselet.core.Priority
import com.pauselet.core.RatingPrompter
import com.pauselet.core.Reminder
import com.pauselet.core.ReminderEngine
import com.pauselet.core.ReminderPresenting
import com.pauselet.core.Settings
import com.pauselet.core.Takeover
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.coach.SpeechCoaching
import com.pauselet.pauselet.delivery.BootSnapshot
import com.pauselet.pauselet.delivery.Note
import com.pauselet.pauselet.delivery.Platform
import com.pauselet.pauselet.delivery.SoundRoute
import com.pauselet.pauselet.delivery.Sounds
import com.pauselet.pauselet.delivery.WakePlan
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the user did with a notification. */
enum class NoteResponse { COMPLETE, SNOOZE, DISMISS }

/** The subtle card overlaid on the app. */
data class SubtleCard(
    val reminder: Reminder,
    val isPreview: Boolean,
    val id: UUID = UUID.randomUUID(),
)

/**
 * Owns the engine and every way a reminder reaches the user.
 *
 * Simpler than its iOS twin, because an Android alarm runs Pauselet's own
 * code: every fire, seen or not, goes through [ReminderEngine.tick], so there
 * is nothing to reconcile afterwards. One question decides how a fire is
 * shown: is the app on screen? If so it appears in the app; if not it becomes
 * a notification, and a Critical one rings and takes over the lock screen.
 *
 * Everything here runs on the main thread. Android itself is behind
 * [Platform], so the rules are tested without a phone.
 */
class AppModel(
    val engine: ReminderEngine,
    private val platform: Platform,
    /** The one voice in the app, shared with the Settings test button. */
    private val speech: (Settings) -> SpeechCoaching?,
    /**
     * With no key stored, the importer uses the local parser and the app makes
     * no network requests at all.
     */
    val ai: AIImportController,
    private val rating: RatingPrompter,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ReminderPresenting {

    /** The app's own screens, for deciding where a fire is shown. */
    enum class Screen { MAIN, TAKEOVER }

    data class Surfaces(
        /** The critical takeover, if one is up. */
        val takeover: TakeoverSession? = null,
        val subtleCard: SubtleCard? = null,
        /** The reminders whose alarm is sounding right now. */
        val ringing: Set<UUID> = emptySet(),
    )

    private val _surfaces = MutableStateFlow(Surfaces())
    val surfaces: StateFlow<Surfaces> = _surfaces.asStateFlow()

    private val visibleScreens = mutableSetOf<Screen>()
    val isVisible: Boolean get() = visibleScreens.isNotEmpty()

    /** Android may keep a screen open for a while after the display went dark. */
    private fun canBeSeen(screen: Screen? = null): Boolean =
        platform.isDisplayOn && if (screen == null) isVisible else screen in visibleScreens

    private val takeover: TakeoverSession? get() = _surfaces.value.takeover
    private val ringing: Set<UUID> get() = _surfaces.value.ringing

    private data class Queued(val reminder: Reminder, val queuedAt: Instant)

    /**
     * Takeovers that fired while another takeover was up. Only honoured while
     * fresh; see [ReminderEngine.shouldPresentQueued].
     */
    private var takeoverQueue = listOf<Queued>()

    /**
     * Requests the store's rating sheet, and answers whether the request
     * reached the store. Set by the main screen while it is showing.
     */
    var requestRating: (suspend () -> Boolean)? = null

    private var subtleQueue = listOf<Reminder>()
    private var subtleTimer: Job? = null
    private var ticker: Job? = null

    /**
     * Whether this process has caught up with the clock yet. Only a cold
     * launch by the user, or a restart of the phone, writes off what was
     * missed; a process started by an alarm is there to deliver it.
     */
    private var hasCaughtUp = false
    private var hasRestarted = false

    init {
        ai.model = AIImportModel.resolve(engine.settings.aiImportModel)
        engine.setPresenter(this)
        engine.shownWarnings = platform.shownWarnings
        // The process may have ended while an alarm rang on without it.
        val stillRinging = platform.shown().filter { it.kind == Note.Kind.RINGING }
            .mapNotNullTo(mutableSetOf()) { it.reminderId }
        _surfaces.update { it.copy(ringing = stillRinging) }
        foldInBootDeliveries()
    }

    // MARK: Waking

    /** An alarm, the hourly backstop or an app update woke the process. */
    fun wake() {
        hasCaughtUp = true
        tick()
        rearm()
    }

    /**
     * The phone's clock or time zone moved, or it was off. Whatever fell due
     * in between was owed to a moment that has passed.
     */
    fun wakeAfterDowntime() {
        engine.absorbBacklogFromDowntime()
        wake()
    }

    /**
     * The phone has started up and been unlocked. A restart clears the shade,
     * and an alarm nobody has answered is owed its place there. Android may say
     * so twice; what was cleared after the first time stays cleared.
     */
    fun wakeAfterRestart() {
        if (hasRestarted) return wake()
        hasRestarted = true
        wakeAfterDowntime()
        if (engine.settings.isPaused) return
        val shown = platform.shown().mapTo(mutableSetOf()) { it.tag }
        for (reminder in engine.unansweredCriticals()) {
            if (Note.reminderTag(reminder.id) in shown || takeover?.reminder?.id == reminder.id) {
                continue
            }
            platform.post(Note.waiting(reminder))
        }
    }

    /** The clock was moved [by] so much, or by nothing worth speaking of. */
    fun clockMoved(by: Duration) {
        if (by.isZero) return wake()
        if (by.isNegative) engine.clockMovedBack(by.negated())
        wakeAfterDowntime()
    }

    private fun tick() {
        engine.tick()
        if (platform.shownWarnings != engine.shownWarnings) {
            platform.shownWarnings = engine.shownWarnings
        }
    }

    /**
     * Runs a change against the engine, then brings the armed alarms and the
     * notifications in line with the result. Every change goes through here.
     */
    fun <T> change(block: ReminderEngine.() -> T): T = engine.block().also { rearm() }

    /** Done from the list, at any time: nothing is left asking for it. */
    fun markDone(id: UUID) {
        settle(id)
        engine.complete(id)
        rearm()
    }

    private fun rearm() {
        val now = clock()
        val reminders = engine.reminders
        val settings = engine.settings
        platform.arm(WakePlan.build(reminders, settings, now, zone()))
        platform.saveBootSnapshot(BootSnapshot.build(reminders, settings, now, zone()))

        // A reminder that was deleted or switched off takes its notifications
        // with it, and its place in the queue.
        val active = reminders.filter { it.isEnabled }.mapTo(mutableSetOf()) { it.id }
        takeoverQueue = takeoverQueue.filter { it.reminder.id in active }
        for (note in platform.shown()) {
            val id = note.reminderId ?: continue
            if (id in active) continue
            if (id in ringing) stopRinging(id)
            platform.cancel(note.tag)
        }
    }

    /**
     * What rang before the first unlock is history now. The last ring of each
     * reminder is still waiting for an answer, so it comes back with its name
     * on it.
     */
    private fun foldInBootDeliveries() {
        val fires = platform.takeBootDeliveries()
        platform.cancel(Note.BOOT_TAG)
        if (fires.isEmpty()) return
        engine.recordExternalFires(fires)
        for (id in fires.map { it.reminderId }.distinct()) {
            engine.reminder(id)?.takeIf { it.isEnabled }?.let { platform.post(Note.waiting(it)) }
        }
    }

    // MARK: Screens coming and going

    fun screenAppeared(screen: Screen) {
        val wasVisible = isVisible
        visibleScreens += screen
        if (!hasCaughtUp) {
            hasCaughtUp = true
            engine.absorbBacklogFromDowntime()
        }
        if (!wasVisible) startTicking()
        // Opening the app while an alarm rings answers "what is that?".
        if (screen == Screen.MAIN) {
            for (id in ringing) engine.reminder(id)?.let { showRinging(it) }
        }
        if (takeover != null) {
            // The takeover is here again, so its copy in the shade goes.
            takeover?.takeIf { it.reminder.id !in ringing }?.let { withdrawCopy(it) }
            if (Screen.TAKEOVER !in visibleScreens) platform.openTakeover()
        }
    }

    fun screenDisappeared(screen: Screen) {
        visibleScreens -= screen
        if (screen == Screen.MAIN) handOverSubtle()
        if (!isVisible) {
            ticker?.cancel()
            ticker = null
            rearm()
        }
    }

    /** Alarms wake the app to the second; this keeps "next up" fresh between them. */
    private fun startTicking() {
        ticker?.cancel()
        tick()
        rearm()
        ticker = scope.launch {
            while (isActive) {
                delay(TICK_MILLIS)
                val before = engine.reminders
                tick()
                if (engine.reminders != before) rearm()
            }
        }
    }

    // MARK: ReminderPresenting

    override fun present(reminder: Reminder, settings: Settings) {
        when (reminder.priority) {
            Priority.SUBTLE ->
                // The card lives on the main screen. With only a takeover up,
                // it would come and go unseen underneath.
                if (canBeSeen(Screen.MAIN) && takeover == null) {
                    showSubtle(reminder, isPreview = false)
                } else {
                    platform.post(Note.reminder(reminder, settings))
                }
            // A real notification even with the app open, so it lands in the
            // shade exactly as it would have otherwise.
            Priority.NORMAL, Priority.IMPORTANT ->
                platform.post(Note.reminder(reminder, settings))
            Priority.CRITICAL -> {
                platform.cancel(Note.warningTag(reminder.id))
                if (canBeSeen() && !isRingingUnattended) {
                    // It replaces the notification of an earlier, unanswered fire.
                    stopRinging(reminder.id)
                    platform.cancel(Note.reminderTag(reminder.id))
                    playCritical(reminder, settings)
                    showTakeover(reminder)
                    if (Screen.TAKEOVER !in visibleScreens) platform.openTakeover()
                } else {
                    ring(reminder, settings)
                }
            }
        }
    }

    override fun presentWarning(reminder: Reminder, takeoverAt: Instant, settings: Settings) {
        platform.post(Note.warning(reminder, takeoverAt, settings, zone()))
    }

    /** A pause: nothing Pauselet put up should be left asking for attention. */
    override fun dismissAll() {
        for (id in ringing) stopRinging(id)
        for (note in platform.shown()) if (note.reminderId != null) platform.cancel(note.tag)
        takeover?.coach?.shutDown()
        takeoverQueue = emptyList()
        subtleQueue = emptyList()
        subtleTimer?.cancel()
        _surfaces.update { it.copy(takeover = null, subtleCard = null) }
    }

    /**
     * Shows [reminder] exactly as it would appear when it fires, without
     * touching schedule or history. Buttons on previews only close them.
     */
    fun preview(reminder: Reminder) {
        when (reminder.priority) {
            Priority.SUBTLE -> showSubtle(reminder, isPreview = true)
            Priority.NORMAL, Priority.IMPORTANT ->
                platform.post(Note.preview(reminder, engine.settings))
            Priority.CRITICAL -> {
                playCritical(reminder, engine.settings)
                raise(newSession(reminder, isPreview = true))
                platform.openTakeover()
            }
        }
    }

    /** Lets the editor play a sound as it is chosen. */
    fun previewSound(name: String, route: SoundRoute) = platform.play(name, route)

    private fun playCritical(reminder: Reminder, settings: Settings) {
        if (!settings.playsSound(reminder)) return
        Sounds.critical(reminder)?.let { platform.play(it, SoundRoute.PIERCING) }
    }

    // MARK: Ringing

    /**
     * The takeover came up by itself, on the lock screen say, and is still
     * ringing. It is on screen, but nobody is known to be looking.
     */
    private val isRingingUnattended: Boolean
        get() = visibleScreens == setOf(Screen.TAKEOVER) && takeover?.reminder?.id in ringing

    private fun ring(reminder: Reminder, settings: Settings) {
        // Left unanswered last time round. This is a new break, so it gets its
        // whole countdown again when it opens. Its silent copy goes first:
        // Android only opens the takeover for a notification that is new.
        if (takeover?.reminder?.id == reminder.id && !isVisible) raise(null)
        platform.cancel(Note.reminderTag(reminder.id))
        _surfaces.update { it.copy(ringing = it.ringing + reminder.id) }
        platform.post(Note.ringing(reminder, settings))
        platform.armRingLimit(
            reminder.id, clock().plus(Duration.ofMinutes(Note.RING_LIMIT_MINUTES)),
        )
    }

    /** Ends the sound. The caller decides what becomes of the notification. */
    private fun stopRinging(id: UUID) {
        if (id !in ringing) return
        _surfaces.update { it.copy(ringing = it.ringing - id) }
        platform.armRingLimit(id, null)
    }

    /**
     * Someone is at the takeover, so nothing needs to ring any more. A touch, a
     * key or any of the takeover's buttons ends up here. Whatever else was
     * ringing waits its turn, with a silent copy in the shade.
     */
    fun silenceTakeover() {
        val front = takeover?.reminder?.id ?: return
        for (id in ringing) {
            stopRinging(id)
            platform.cancel(Note.reminderTag(id))
            if (id == front) continue
            val reminder = engine.reminder(id) ?: continue
            showTakeover(reminder)
            platform.post(Note.waiting(reminder))
        }
    }

    /**
     * It has rung for ten minutes and nobody came. The sound stops; the
     * reminder stays.
     */
    fun ringLimitReached(id: UUID) {
        // Asked of the shade as well: the process may have been started by
        // this very alarm.
        if (id !in ringing) return
        stopRinging(id)
        val reminder = engine.reminder(id)
        platform.cancel(Note.reminderTag(id))
        val isOnScreen = Screen.TAKEOVER in visibleScreens && takeover?.reminder?.id == id
        if (reminder != null && !isOnScreen) platform.post(Note.waiting(reminder))
    }

    // MARK: Critical takeover

    private fun newSession(reminder: Reminder, isPreview: Boolean) = TakeoverSession(
        reminder = reminder,
        isPreview = isPreview,
        settings = engine.settings,
        speech = speech(engine.settings),
        play = platform::play,
        clock = clock,
        onFinishedByItself = { answerTakeover(it, TakeoverAction.COMPLETE, byPerson = false) },
    )

    private fun raise(session: TakeoverSession?) {
        takeover?.coach?.shutDown()
        _surfaces.update { it.copy(takeover = session) }
    }

    /** Puts a fired reminder on the takeover, behind the one already there. */
    private fun showTakeover(reminder: Reminder) {
        val current = takeover
        when {
            // A real reminder outranks a preview.
            current == null || current.isPreview -> raise(newSession(reminder, isPreview = false))
            current.reminder.id == reminder.id -> Unit
            takeoverQueue.any { it.reminder.id == reminder.id } -> Unit
            else -> takeoverQueue = takeoverQueue + Queued(reminder, clock())
        }
    }

    /**
     * A ringing reminder outranks a takeover the person has already walked away
     * from: that one is theirs to come back to from its notification.
     */
    private fun showRinging(reminder: Reminder) {
        val current = takeover
        if (current == null || current.isPreview || current.reminder.id == reminder.id ||
            current.reminder.id in ringing
        ) {
            return showTakeover(reminder)
        }
        platform.post(Note.waiting(current.reminder))
        leaveQueue(reminder.id)
        raise(newSession(reminder, isPreview = false))
    }

    /**
     * The takeover screen was opened for [id]: by the phone itself because an
     * alarm is ringing on the lock screen, or by the user tapping the
     * notification.
     *
     * @return whether there is a takeover to show.
     */
    fun takeoverOpened(id: UUID, byPerson: Boolean): Boolean {
        val reminder = engine.reminder(id) ?: return takeover != null
        // Answered from the notification while the phone was bringing this up.
        if (!byPerson && id !in ringing) return takeover != null
        val current = takeover
        if (!byPerson) {
            showRinging(reminder)
        } else if (current == null || current.reminder.id == id) {
            showTakeover(reminder)
        } else {
            // They asked to see this one, so it goes in front; the one it
            // displaces waits its turn.
            if (!current.isPreview) {
                takeoverQueue = listOf(Queued(current.reminder, clock())) + takeoverQueue
                if (current.reminder.id !in ringing) platform.post(Note.waiting(current.reminder))
            }
            leaveQueue(id)
            raise(newSession(reminder, isPreview = false))
        }
        if (byPerson) {
            silenceTakeover()
            takeover?.let { withdrawCopy(it) }
        }
        return true
    }

    /**
     * The takeover left the screen unanswered: hand it, and those queued behind
     * it, to notifications. Otherwise they would exist only inside a process the
     * phone may end at any time.
     *
     * @param byPerson the user left (Home, another app, the power button), so
     *   they know about it and all the ringing stops. Otherwise the phone is only
     *   shuffling screens, and an alarm that is still ringing keeps ringing.
     */
    fun takeoverLeft(byPerson: Boolean) {
        val session = takeover ?: return
        session.coach.sceneDidLeave()
        if (session.isPreview) return
        if (byPerson) silenceTakeover()
        for (reminder in listOf(session.reminder) + takeoverQueue.map { it.reminder }) {
            // One that still rings has its notification already.
            if (reminder.id !in ringing) platform.post(Note.waiting(reminder))
        }
    }

    private fun withdrawCopy(session: TakeoverSession) {
        if (!session.isPreview) platform.cancel(Note.reminderTag(session.reminder.id))
    }

    /**
     * @param byPerson false when the countdown finished the takeover by
     *   itself, which may have happened with nobody there.
     */
    fun answerTakeover(session: TakeoverSession, action: TakeoverAction, byPerson: Boolean = true) {
        // Two taps in one frame, or a tap as the countdown closes it.
        if (takeover !== session || !session.permits(action)) return
        session.coach.shutDown()
        if (!session.isPreview) record(action, session.reminder.id)
        advanceTakeoverQueue(session.reminder.id)
        rearm()
        // The person pressed Done on a break or an exercise session here in
        // the app, and nothing queued took its place: the one moment a rating
        // may be asked for.
        if (byPerson && !session.isPreview && action == TakeoverAction.COMPLETE &&
            takeover == null
        ) {
            rating.takeoverFinished(
                events = engine.events,
                isInterrupted = {
                    Screen.MAIN !in visibleScreens || takeover != null ||
                        _surfaces.value.subtleCard != null
                },
                ask = { requestRating?.invoke() ?: false },
            )
        }
    }

    /** An answer to a fire: from its takeover, card or notification. */
    private fun record(action: TakeoverAction, id: UUID) {
        settle(id)
        when (action) {
            TakeoverAction.COMPLETE -> engine.complete(id, answersFire = true)
            TakeoverAction.SNOOZE -> engine.snooze(id)
        }
    }

    /** Takes down whatever still asks for the reminder. */
    private fun settle(id: UUID) {
        leaveQueue(id)
        stopRinging(id)
        platform.cancel(Note.reminderTag(id))
        platform.cancel(Note.warningTag(id))
    }

    /** Answered elsewhere, so it must not come up when its turn does. */
    private fun leaveQueue(id: UUID) {
        takeoverQueue = takeoverQueue.filter { it.reminder.id != id }
    }

    /**
     * Closes the takeover and shows the next queued one that is still fresh, or
     * still ringing.
     * Stale entries are dropped and recorded as missed: acknowledging one
     * takeover after falling asleep must not hand the user the next, and the
     * next.
     */
    private fun advanceTakeoverQueue(acknowledgedId: UUID) {
        val now = clock()
        val (kept, dropped) = takeoverQueue.partition {
            it.reminder.id in ringing ||
                ReminderEngine.shouldPresentQueued(it.reminder.id, it.queuedAt, acknowledgedId, now)
        }
        // One with a notification up can still be answered there.
        val waiting = platform.shown().mapTo(mutableSetOf()) { it.tag }
        engine.recordMissedPresentations(
            dropped.map { it.reminder }.filter { Note.reminderTag(it.id) !in waiting },
        )
        if (Screen.TAKEOVER !in visibleScreens) {
            // Answered in the shade. The others are there as well, and each
            // countdown must wait until someone opens it.
            takeoverQueue = emptyList()
            return raise(null)
        }
        takeoverQueue = kept.drop(1)
        val next = kept.firstOrNull()?.let { newSession(it.reminder, isPreview = false) }
        raise(next)
        // If it still rings, its notification is what makes the sound.
        next?.takeIf { it.reminder.id !in ringing }?.let { withdrawCopy(it) }
    }

    // MARK: Subtle card

    private fun showSubtle(reminder: Reminder, isPreview: Boolean) {
        if (_surfaces.value.subtleCard != null && !isPreview) {
            subtleQueue = subtleQueue + reminder
            return
        }
        val seconds = maxOf(2, reminder.displaySeconds ?: engine.settings.subtleDisplaySeconds)
        _surfaces.update { it.copy(subtleCard = SubtleCard(reminder, isPreview)) }
        subtleTimer?.cancel()
        subtleTimer = scope.launch {
            delay(seconds * 1000L)
            advanceSubtleQueue()
        }
    }

    /** The user ticked the card ([completed]) or swiped it away. */
    fun answerSubtle(card: SubtleCard, completed: Boolean) {
        if (_surfaces.value.subtleCard?.id != card.id) return
        if (completed && !card.isPreview) {
            record(TakeoverAction.COMPLETE, card.reminder.id)
            rearm()
        }
        subtleTimer?.cancel()
        advanceSubtleQueue()
    }

    /**
     * The cards live on the main screen. When it goes, those on it or waiting
     * would come and go unseen, so they become notifications.
     */
    private fun handOverSubtle() {
        val card = _surfaces.value.subtleCard
        val unseen = listOfNotNull(card?.takeIf { !it.isPreview }?.reminder) + subtleQueue
        subtleTimer?.cancel()
        subtleQueue = emptyList()
        if (card != null) _surfaces.update { it.copy(subtleCard = null) }
        for (reminder in unseen) platform.post(Note.reminder(reminder, engine.settings))
    }

    private fun advanceSubtleQueue() {
        _surfaces.update { it.copy(subtleCard = null) }
        val next = subtleQueue.firstOrNull() ?: return
        subtleQueue = subtleQueue.drop(1)
        showSubtle(next, isPreview = false)
    }

    // MARK: Notification responses

    /**
     * A button on a reminder's notification, a tap on it, or a swipe that
     * cleared it.
     */
    fun respond(id: UUID, response: NoteResponse) {
        hasCaughtUp = true
        val reminder = engine.reminder(id)
        if (reminder == null) {
            platform.cancel(Note.reminderTag(id))
            return
        }
        val session = takeover?.takeIf { !it.isPreview && it.reminder.id == id }
        when (response) {
            NoteResponse.COMPLETE -> answer(reminder, session, TakeoverAction.COMPLETE)
            NoteResponse.SNOOZE -> answer(reminder, session, TakeoverAction.SNOOZE)
            NoteResponse.DISMISS -> dismissed(reminder, session)
        }
        tick()
        rearm()
    }

    private fun answer(reminder: Reminder, session: TakeoverSession?, action: TakeoverAction) {
        if (reminder.priority == Priority.CRITICAL) {
            // The notification offers only the exits the takeover does, but a
            // tap can race the timer or an edit; hold it to the same lock.
            val isPermitted = session?.permits(action) ?: when (action) {
                TakeoverAction.COMPLETE -> Takeover.canFinish(
                    Takeover.dismissal(reminder), reminder.activityDurationSeconds ?: 0,
                )
                TakeoverAction.SNOOZE -> Takeover.canSnooze(
                    Takeover.dismissal(reminder), reminder.activityDurationSeconds ?: 0,
                )
            }
            if (!isPermitted) return
        }
        record(action, reminder.id)
        if (session != null) {
            session.coach.shutDown()
            advanceTakeoverQueue(reminder.id)
        }
    }

    private fun dismissed(reminder: Reminder, session: TakeoverSession?) {
        stopRinging(reminder.id)
        val isHeld = reminder.priority == Priority.CRITICAL && if (session != null) {
            !session.permits(TakeoverAction.COMPLETE)
        } else {
            Takeover.dismissal(reminder) != TakeoverDismissal.ANYTIME
        }
        when {
            // A swipe is not a way round the lock: a silent copy returns.
            isHeld -> platform.post(Note.waiting(reminder))
            // Clearing the notification of a takeover that is on screen is
            // tidying, not answering it: its own Done must still count.
            session != null && Screen.TAKEOVER in visibleScreens -> Unit
            else -> {
                leaveQueue(reminder.id)
                engine.dismiss(reminder.id)
                if (session != null) advanceTakeoverQueue(reminder.id)
            }
        }
    }

    private companion object {
        const val TICK_MILLIS = 5_000L
    }
}
