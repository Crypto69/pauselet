package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Something that can present a reminder to the user.
 *
 * The engine never touches Android; it hands fired reminders to a presenter.
 * Tests substitute a recording presenter to assert exactly what would have
 * been shown.
 */
interface ReminderPresenting {
    fun present(reminder: Reminder, settings: Settings)

    /**
     * Shows a Critical reminder's advance warning: it takes over the screen at
     * [takeoverAt]. Clearing the warning changes nothing in the engine; it is
     * a heads-up, not the reminder.
     */
    fun presentWarning(reminder: Reminder, takeoverAt: Instant, settings: Settings)

    /** Called when everything on screen should come down because of a pause. */
    fun dismissAll()
}

/** Supplies "now". Injected so tests can drive time by hand. */
fun interface DateProviding {
    fun now(): Instant
}

/** A clock the tests control directly. */
class MutableDateProvider(@Volatile private var current: Instant) : DateProviding {
    override fun now(): Instant = current

    fun set(date: Instant) {
        current = date
    }

    fun advance(by: Duration) {
        current = current.plus(by)
    }

    fun advanceSeconds(seconds: Long) = advance(Duration.ofSeconds(seconds))
}

/**
 * Owns the reminder list, decides what fires, and records history.
 *
 * The engine is deliberately UI-agnostic: [tick] is the single entry point
 * that advances the world, and it is safe to call as often as you like.
 *
 * Confined to one thread (Android's main thread), as the Swift original is to
 * the main actor.
 *
 * @param zone asked each time rather than read once, so a phone that lands in
 *   another time zone is right without restarting the app.
 */
class ReminderEngine(
    private val store: DataStoring,
    private val dates: DateProviding = DateProviding { Instant.now() },
    private var presenter: ReminderPresenting? = null,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    /** Everything the screens draw from, replaced whole on every change. */
    data class State(
        val reminders: List<Reminder> = emptyList(),
        val settings: Settings = Settings(),
        val events: List<ReminderEvent> = emptyList(),
        /** What fires next, and when it will actually reach the user. */
        val nextUp: Scheduler.Upcoming? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val reminders: List<Reminder> get() = _state.value.reminders
    val events: List<ReminderEvent> get() = _state.value.events
    val nextUp: Scheduler.Upcoming? get() = _state.value.nextUp
    var settings: Settings
        get() = _state.value.settings
        set(value) {
            _state.value = _state.value.copy(settings = value)
        }

    /**
     * The takeover each reminder was last warned about, so a warning is shown
     * once rather than on every tick of its window.
     */
    private val warnedTakeovers = mutableMapOf<UUID, Instant>()

    init {
        loadFromStore()
    }

    fun setPresenter(presenter: ReminderPresenting?) {
        this.presenter = presenter
    }

    // MARK: Persistence

    private fun loadFromStore() {
        try {
            val data = store.load()
            _state.value = State(data.reminders, data.settings, data.events)
            // A first launch loads the starter set from a file that does not
            // exist yet. Write it out straight away, so the reminders' timing
            // anchors survive a restart instead of being reseeded to "now".
            if (!store.hasPersistedData) persist()
        } catch (_: Exception) {
            // A corrupt or unreadable file must not prevent the app from
            // starting; fall back to defaults rather than crashing on launch.
            _state.value = State(reminders = DefaultReminders.starterSet(dates.now()))
        }
        refreshNextUp()
    }

    fun persist() {
        val current = _state.value
        // Adopt the stored precision in memory: dates are written at
        // whole-second precision, so without this the in-memory values would
        // differ from disk by a fraction of a second.
        val data = AppData(
            reminders = current.reminders,
            settings = current.settings,
            events = current.events.takeLast(MAX_STORED_EVENTS),
        ).withNormalizedDates()
        // An unwritable disk must not take the reminders down with it.
        val _ = runCatching { store.save(data) }
        _state.value = current.copy(
            reminders = data.reminders, settings = data.settings, events = data.events,
        )
    }

    private fun setReminders(reminders: List<Reminder>) {
        _state.value = _state.value.copy(reminders = reminders)
    }

    /** Applies [change] to the reminder with [id]; false when there is none. */
    private fun change(id: UUID, change: (Reminder) -> Reminder): Boolean {
        if (reminders.none { it.id == id }) return false
        setReminders(reminders.map { if (it.id == id) change(it) else it })
        return true
    }

    private fun persistAndRefresh() {
        persist()
        refreshNextUp()
    }

    // MARK: CRUD

    fun add(reminder: Reminder) {
        // Anchor a new interval reminder to now so its first fire is a full
        // interval away rather than immediate.
        val new = if (reminder.lastFiredAt == null) {
            reminder.copy(createdAt = dates.now())
        } else {
            reminder
        }
        setReminders(reminders + new)
        persistAndRefresh()
    }

    fun update(reminder: Reminder) {
        if (change(reminder.id) { reminder }) persistAndRefresh()
    }

    /**
     * What an editor's Save calls: the user-editable fields of [edited]
     * applied to the stored reminder, whose runtime state is kept.
     */
    fun applyEdits(edited: Reminder) {
        if (change(edited.id) { it.applyingEdits(edited) }) persistAndRefresh()
    }

    fun delete(id: UUID) {
        setReminders(reminders.filter { it.id != id })
        persistAndRefresh()
    }

    fun setEnabled(enabled: Boolean, id: UUID) {
        val now = dates.now()
        val found = change(id) {
            // Re-anchor so re-enabling does not fire instantly from a stale
            // timestamp. That is not a fire, so nothing is waiting for an answer.
            if (enabled) {
                it.copy(
                    isEnabled = true, lastFiredAt = now, lastAcknowledgedAt = now,
                    snoozedUntil = null,
                )
            } else {
                it.copy(isEnabled = false)
            }
        }
        if (found) persistAndRefresh()
    }

    fun reminder(id: UUID): Reminder? = reminders.firstOrNull { it.id == id }

    // MARK: Ticking

    /**
     * Consumes everything that fell due while nothing could deliver it,
     * without presenting any of it. Call once after a reboot or a cold launch,
     * before the first [tick]; never from an alarm that is delivering.
     *
     * A reminder is a request to be interrupted *at a moment*, not a debt that
     * accrues while nobody is listening. Without this, switching the phone on
     * after a day away would replay the backlog in one burst.
     *
     * Anything that came due within [downtimeGrace] is left alone, so a quick
     * relaunch still delivers a reminder that is genuinely current.
     *
     * @return the reminders whose backlog was consumed.
     */
    fun absorbBacklogFromDowntime(): List<Reminder> {
        val now = dates.now()
        val zone = zone()
        expireTimedPauseIfNeeded(now)
        // While paused nothing was owed: the anchors are frozen where the
        // pause found them, and `resume()` will shift them by exactly the
        // pause. Moving them here would double-count it.
        if (Scheduler.isPaused(settings, now)) {
            refreshNextUp()
            return emptyList()
        }
        val cutoff = now.minus(downtimeGrace)

        // "Stale" means the running engine would have acted on it before the
        // cutoff. Judged through `deliveryMoment`, so a fire that merely fell
        // due inside quiet hours, which the live engine holds until the window
        // ends, is left alone rather than being written off as missed.
        fun isStale(due: Instant, priority: Priority): Boolean =
            (Scheduler.deliveryMoment(due, priority, settings, zone) ?: due) <= cutoff

        // Stagger slots for the interval reminders that went fully overdue, so
        // they come back spread out and in their original order.
        val staggered = Scheduler.reanchorAllForDowntime(reminders, cutoff, now) { reminder ->
            reminder.isEnabled && reminder.snoozedUntil == null &&
                reminder.schedule is Schedule.Interval &&
                Scheduler.pendingFireDate(reminder, zone)
                    ?.let { isStale(it, reminder.priority) } == true
        }

        val absorbed = mutableListOf<Reminder>()
        setReminders(
            reminders.map { original ->
                if (!original.isEnabled) return@map original
                var reminder = original
                val snoozedUntil = reminder.snoozedUntil
                // A snooze belongs to the session that set it: "remind me in
                // five minutes" said two days ago is not still owed.
                if (snoozedUntil != null && isStale(snoozedUntil, reminder.priority)) {
                    reminder = reminder.copy(snoozedUntil = null)
                }
                if (reminder.snoozedUntil == null) {
                    reminder = if (reminder.schedule is Schedule.Interval) {
                        // An interval measures time spent working, and nothing
                        // was measuring it. Restart the clock.
                        val pending = Scheduler.pendingFireDate(reminder, zone)
                        if (pending != null && isStale(pending, reminder.priority)) {
                            reminder.copy(lastFiredAt = staggered[reminder.id] ?: now)
                        } else {
                            reminder
                        }
                    } else {
                        // Stamping the elapsed slot consumes the whole backlog
                        // at once while keeping an "every N days" grid in
                        // phase. A slot inside the grace window is left for
                        // `tick()`.
                        val slot = Scheduler.latestElapsedSlot(reminder, now, zone)
                        if (slot != null && isStale(slot, reminder.priority)) {
                            reminder.copy(lastFiredAt = slot)
                        } else {
                            reminder
                        }
                    }
                }
                if (reminder != original) absorbed += reminder
                reminder
            },
        )
        for (reminder in absorbed) record(ReminderEvent.Outcome.MISSED, reminder, now)
        if (absorbed.isNotEmpty()) persist()
        refreshNextUp()
        return absorbed
    }

    /**
     * A reminder fire delivered outside the running engine: while the phone
     * was locked after a reboot, the engine's data cannot be read, and the
     * alarm rings from a minimal snapshot instead.
     */
    data class ExternalFire(
        val reminderId: UUID,
        /** The `stampDate` the fire was scheduled with. */
        val stampDate: Instant,
        /** When it reached the user; never before the stamp. */
        val deliveredAt: Instant = stampDate,
    )

    /** Records that [id] fired outside the engine. See [recordExternalFires]. */
    fun recordExternalFire(id: UUID, stamp: Instant, deliveredAt: Instant = stamp) =
        recordExternalFires(listOf(ExternalFire(id, stamp, deliveredAt)))

    /**
     * Folds fires delivered on the engine's behalf into its state, so it
     * matches what a live [tick] would have produced: the anchor moves to the
     * fire's stamp, a snooze the fire honoured is consumed, and history
     * records the fire at the moment it reached the user.
     *
     * Idempotent: a fire that is already accounted for is left alone, and so
     * is a stamp at or before the reminder's anchor, which is a fire the
     * engine could never have produced.
     */
    fun recordExternalFires(fires: List<ExternalFire>) {
        var changed = false
        for (fire in fires.sortedBy { maxOf(it.stampDate, it.deliveredAt) }) {
            val reminder = reminder(fire.reminderId) ?: continue
            val stamp = fire.stampDate.roundedToSecond()
            val delivered = maxOf(fire.stampDate, fire.deliveredAt).roundedToSecond()
            // A snoozed wall-clock slot comes back under its own stamp, which
            // is the anchor already; the snooze it honoured tells it apart.
            val honoursSnooze =
                reminder.snoozedUntil?.let { it.roundedToSecond() <= delivered } == true
            if (stamp < reminder.anchor || (stamp == reminder.anchor && !honoursSnooze)) continue
            // Defence in depth against a rewound anchor: the delivery moment
            // is fixed for a given fire, so an event already dated there means
            // this fire is on record.
            val isOnRecord = events.any {
                it.reminderId == fire.reminderId && it.date == delivered &&
                    it.outcome == ReminderEvent.Outcome.FIRED
            }
            if (isOnRecord) continue
            // The fire that honoured a snooze consumes it. Deliberately
            // stricter than tick()'s unconditional clear: a snooze set *after*
            // this fire was delivered is a promise about the future.
            val snoozed = reminder.snoozedUntil?.takeIf { !honoursSnooze }
            change(reminder.id) { it.copy(lastFiredAt = stamp, snoozedUntil = snoozed) }
            record(ReminderEvent.Outcome.FIRED, reminder, delivered)
            changed = true
        }
        if (changed) persistAndRefresh()
    }

    /**
     * Records queued presentations the presenter dropped unshown (see
     * [shouldPresentQueued]), so history still shows what happened to them.
     */
    fun recordMissedPresentations(dropped: List<Reminder>) {
        if (dropped.isEmpty()) return
        val now = dates.now()
        for (reminder in dropped) record(ReminderEvent.Outcome.MISSED, reminder, now)
        persist()
    }

    /**
     * Advances the engine. Fires everything that is due and returns what
     * fired.
     *
     * Safe to call at any frequency; a reminder cannot fire twice for the same
     * due window because firing stamps `lastFiredAt`.
     */
    fun tick(): List<Reminder> {
        val now = dates.now()
        val zone = zone()
        expireTimedPauseIfNeeded(now)
        if (Scheduler.isPaused(settings, now)) {
            refreshNextUp()
            return emptyList()
        }

        val firedIds = mutableListOf<UUID>()
        val skipped = mutableListOf<Reminder>()
        val lapsed = mutableListOf<Lapsed>()
        val cutoff = now.minus(downtimeGrace)
        val updated = reminders.map { reminder ->
            // The whole firing policy lives in `Scheduler.nextStep`. The tick
            // only asks whether the step's moment has arrived and applies it.
            val step = Scheduler.nextStep(reminder, now, settings, zone)
            if (step == null || step.fireDate > now) return@map reminder

            // Judged before the stamp moves, the way the launch backlog judges
            // staleness: by when the running engine would have delivered it.
            val schedule = reminder.schedule
            if (schedule is Schedule.Interval && reminder.snoozedUntil == null) {
                val moment = Scheduler.pendingFireDate(reminder, zone)
                    ?.let { Scheduler.deliveryMoment(it, reminder.priority, settings, zone) }
                if (moment != null && moment <= cutoff) {
                    lapsed += Lapsed(reminder.id, moment, schedule.duration)
                }
            }

            val stamped = step.applyTo(reminder)
            when (step.outcome) {
                Scheduler.FireStep.Outcome.SKIP -> skipped += stamped
                Scheduler.FireStep.Outcome.DELIVER -> firedIds += stamped.id
            }
            stamped
        }
        if (updated != reminders) setReminders(updated)
        for (reminder in skipped) record(ReminderEvent.Outcome.MISSED, reminder, now)
        spreadLapsedStamps(lapsed, now)

        val fired = firedIds.mapNotNull { reminder(it) }
        // Lowest priority first, so a critical takeover is the last thing
        // presented and therefore the thing in front of the user. Recorded as
        // a set before anything is presented, so a presenter that answers at
        // once finds every fire on record.
        val ordered = fired.sortedBy { it.priority }
        for (reminder in ordered) record(ReminderEvent.Outcome.FIRED, reminder, now)
        if (fired.isNotEmpty() || skipped.isNotEmpty()) persist()
        for (reminder in ordered) presenter?.present(reminder, settings)
        presentDueWarnings(now, zone)

        refreshNextUp()
        return fired
    }

    /**
     * Shows the advance warning of every Critical reminder whose warning
     * moment has arrived and whose takeover is still ahead. A reminder that
     * fired on this tick is judged on its *next* takeover, so it is never
     * warned about the one already on screen.
     */
    private fun presentDueWarnings(now: Instant, zone: ZoneId) {
        for (reminder in reminders) {
            if (reminder.warningMinutes == null) continue
            val warning = Scheduler.projectedWarnings(reminder, now, 1, settings, zone)
                .firstOrNull() ?: continue
            if (warning.warnAt > now || warnedTakeovers[reminder.id] == warning.takeoverAt) continue
            warnedTakeovers[reminder.id] = warning.takeoverAt
            presenter?.presentWarning(reminder, warning.takeoverAt, settings)
        }
    }

    /**
     * Carries [warnedTakeovers] across a process death: on Android the process
     * may be started afresh for every alarm, and a warning shown by the last
     * one must not be repeated by this one.
     */
    var shownWarnings: Map<UUID, Instant>
        get() = warnedTakeovers.toMap()
        set(value) {
            warnedTakeovers.clear()
            warnedTakeovers.putAll(value)
        }

    private data class Lapsed(val id: UUID, val due: Instant, val interval: Duration)

    /**
     * Several interval reminders lapsed unmeasured (the phone was off or deep
     * asleep) and all come due on one tick. Every one of them fires, but
     * stamping them all with this same instant would weld reminders that were
     * minutes apart onto one second for good. So the stamps are spread a
     * little way back from [now], in the order the fires were due.
     *
     * Only fires overdue by more than [downtimeGrace] count. The spacing never
     * exceeds [Scheduler.staggerStep], and never pushes a stamp so far back
     * that the reminder is due again at once.
     */
    private fun spreadLapsedStamps(lapsed: List<Lapsed>, now: Instant) {
        if (lapsed.size < 2) return
        val shortest = lapsed.minOf { it.interval }
        val spacing = minOf(Scheduler.staggerStep, shortest.dividedBy(lapsed.size.toLong()))
        val ordered = lapsed.sortedWith(compareBy({ it.due }, { it.id.toString() }))
        // The one that had waited longest gets the oldest stamp, so it is also
        // the first to come back.
        ordered.forEachIndexed { slot, item ->
            val back = spacing.multipliedBy((ordered.size - 1 - slot).toLong())
            change(item.id) { it.copy(lastFiredAt = now.minus(back)) }
        }
    }

    /**
     * Re-anchors every interval reminder after a stretch of downtime,
     * preserving how far apart they were.
     */
    private fun reanchorIntervals(downtimeStart: Instant, resumeDate: Instant) {
        val anchors = Scheduler.reanchorAllForDowntime(reminders, downtimeStart, resumeDate)
        if (anchors.isEmpty()) return
        setReminders(
            reminders.map { reminder ->
                anchors[reminder.id]?.let { reminder.copy(lastFiredAt = it) } ?: reminder
            },
        )
    }

    /**
     * A timed pause that has run out lifts itself, and re-anchors interval
     * reminders to the moment it ended, so a long pause never dumps an overdue
     * fire on the user the instant it lifts.
     */
    private fun expireTimedPauseIfNeeded(now: Instant) {
        val until = settings.pausedUntil ?: return
        if (now < until) return
        val pausedAt = settings.pausedAt
        settings = settings.copy(pausedUntil = null, isPaused = false, pausedAt = null)
        reanchorIntervals(downtimeStart = pausedAt ?: until, resumeDate = until)
        persist()
    }

    /**
     * The countdown shows when a reminder will actually reach the user: the
     * projection's first delivery, which judges quiet hours at each
     * candidate's fire time and looks past a timed pause.
     */
    private fun refreshNextUp() {
        val now = dates.now()
        val zone = zone()
        val next = Scheduler.soonest(reminders) {
            Scheduler.projectedFires(it, now, 1, settings, zone).firstOrNull()?.fireDate
        }
        _state.value = _state.value.copy(nextUp = next)
    }

    // MARK: User responses

    /**
     * [answersFire] is for a Done on something a fire put up: a notification,
     * a card or a takeover. It answers that fire, however old, and so never
     * takes a slot still to come, as a Done from the list does.
     */
    fun complete(id: UUID, answersFire: Boolean = false) {
        val now = dates.now()
        val zone = zone()
        val found = change(id) { reminder ->
            val firedAt = when {
                // The interval restarts from the completion, so "done" always
                // buys a full interval of peace.
                reminder.schedule is Schedule.Interval -> now
                // Acknowledging a fire that just happened: keep the fire stamp
                // so the next slot stays on schedule.
                answersFire || reminder.isAwaitingAcknowledgement -> reminder.lastFiredAt
                // Done ahead of time already: a second press must not take the
                // slot after it as well.
                reminder.lastFiredAt?.let { it > now } == true -> reminder.lastFiredAt
                // Otherwise the task was done ahead of its slot, so consume
                // the upcoming slot rather than firing it a few hours after
                // they said "done"; or the slot already elapsed without firing
                // (sleep, quiet hours), and completing consumes that one.
                else -> Scheduler.nextScheduleSlot(reminder, zone)?.takeIf { it > now }
                    ?: Scheduler.latestElapsedSlot(reminder, now, zone)
                    ?: now
            }
            reminder.copy(
                lastFiredAt = firedAt,
                // A slot done ahead of time is answered as of that slot, or the
                // stamp would look like a fire still waiting for its answer
                // when the next one is done early too.
                lastAcknowledgedAt = maxOf(now, firedAt ?: now),
                snoozedUntil = null,
            )
        }
        if (!found) return
        record(ReminderEvent.Outcome.COMPLETED, reminder(id)!!, now)
        persistAndRefresh()
    }

    /** Whether the last fire is newer than the last acknowledgement. */
    private val Reminder.isAwaitingAcknowledgement: Boolean
        get() {
            val firedAt = lastFiredAt ?: return false
            val ackedAt = lastAcknowledgedAt ?: return true
            return firedAt > ackedAt
        }

    fun snooze(id: UUID, minutes: Int? = null) {
        val now = dates.now()
        val delay = maxOf(1, minutes ?: settings.snoozeMinutes)
        if (!change(id) { it.copy(snoozedUntil = now.plus(Duration.ofMinutes(delay.toLong()))) }) {
            return
        }
        record(ReminderEvent.Outcome.SNOOZED, reminder(id)!!, now)
        persistAndRefresh()
    }

    fun dismiss(id: UUID) {
        val now = dates.now()
        if (!change(id) { it.copy(lastAcknowledgedAt = maxOf(now, it.lastAcknowledgedAt ?: now)) }) {
            return
        }
        record(ReminderEvent.Outcome.DISMISSED, reminder(id)!!, now)
        persistAndRefresh()
    }

    /** The Critical reminders whose last fire has had no answer of any kind. */
    fun unansweredCriticals(): List<Reminder> = reminders.filter { reminder ->
        reminder.isEnabled && reminder.priority == Priority.CRITICAL &&
            events.lastOrNull {
                it.reminderId == reminder.id && it.outcome != ReminderEvent.Outcome.MISSED
            }?.outcome == ReminderEvent.Outcome.FIRED
    }

    /**
     * The clock was set back [by] so much. Times noted under the old one move
     * with it: left in the future, they would hold a repeating reminder back
     * until the clock had caught up with them.
     */
    fun clockMovedBack(by: Duration) {
        val now = dates.now()
        setReminders(
            reminders.map { reminder ->
                val isInterval = reminder.schedule is Schedule.Interval
                // A daily slot stays the slot it is, unless it has yet to come.
                fun moved(date: Instant): Instant =
                    if (isInterval || date > now) minOf(date.minus(by), now) else date
                reminder.copy(
                    createdAt = moved(reminder.createdAt),
                    lastFiredAt = reminder.lastFiredAt?.let(::moved),
                    lastAcknowledgedAt = reminder.lastAcknowledgedAt?.let(::moved),
                    snoozedUntil = reminder.snoozedUntil?.minus(by),
                )
            },
        )
        settings = settings.copy(
            pausedAt = settings.pausedAt?.minus(by), pausedUntil = settings.pausedUntil?.minus(by),
        )
        warnedTakeovers.clear()
        persistAndRefresh()
    }

    // MARK: Global controls

    /** Pauses until resumed, or (with `false`) switches the pause off. */
    fun setPaused(paused: Boolean) {
        settings = settings.copy(
            isPaused = paused,
            pausedUntil = null,
            // Pausing again while already paused keeps the original start:
            // that is when the countdowns stopped.
            pausedAt = if (paused) settings.pausedAt ?: dates.now() else null,
        )
        if (paused) dismissEverything()
        persistAndRefresh()
    }

    fun pause(minutes: Int) {
        val now = dates.now()
        settings = settings.copy(
            isPaused = true,
            pausedAt = settings.pausedAt ?: now,
            pausedUntil = now.plus(Duration.ofMinutes(minutes.toLong())),
        )
        dismissEverything()
        persistAndRefresh()
    }

    /** The warnings go too, so one is due again if its takeover still is. */
    private fun dismissEverything() {
        warnedTakeovers.clear()
        presenter?.dismissAll()
    }

    fun resume() {
        val now = dates.now()
        val pausedAt = settings.pausedAt
        settings = settings.copy(isPaused = false, pausedUntil = null, pausedAt = null)
        // Re-anchor interval reminders so a long pause does not dump every
        // missed reminder on the user the instant they come back, while
        // preserving how far apart they were.
        reanchorIntervals(downtimeStart = pausedAt ?: now, resumeDate = now)
        persistAndRefresh()
    }

    fun updateSettings(settings: Settings) {
        this.settings = settings
        persistAndRefresh()
    }

    // MARK: History

    private fun record(outcome: ReminderEvent.Outcome, reminder: Reminder, date: Instant) {
        val event = ReminderEvent(
            reminderId = reminder.id, reminderTitle = reminder.title, date = date, outcome = outcome,
        )
        _state.value = _state.value.copy(events = (events + event).takeLast(MAX_STORED_EVENTS))
    }

    fun clearHistory() {
        _state.value = _state.value.copy(events = emptyList())
        persist()
    }

    /** Counts of each outcome for [reminderId] since [date]. */
    fun stats(reminderId: UUID, since: Instant): Map<ReminderEvent.Outcome, Int> = events
        .filter { it.reminderId == reminderId && it.date >= since }
        .groupingBy { it.outcome }
        .eachCount()

    /**
     * Adherence for [reminderId]: completed ÷ fired, over the given window.
     * `null` when nothing fired in the window.
     */
    fun adherence(reminderId: UUID, since: Instant): Double? = adherence(since)[reminderId]

    /** Adherence for every reminder that fired in the window, in one pass. */
    fun adherence(since: Instant): Map<UUID, Double> = adherence(events, since)

    companion object {
        /** History is capped so the file cannot grow without bound. */
        const val MAX_STORED_EVENTS = 2000

        /**
         * How recently a reminder must have fallen due to still be delivered
         * late: by [absorbBacklogFromDowntime] at launch, and by the
         * presenter's queue when an acknowledgment finally arrives.
         */
        val downtimeGrace: Duration = Duration.ofSeconds(120)

        /**
         * Whether a presentation that has been waiting off-screen since
         * [queuedAt] should still be shown once the user acknowledges reminder
         * [acknowledgedId] at [now].
         *
         * While a critical takeover sits unacknowledged the engine keeps
         * ticking, so reminders that fall due queue behind the occupied
         * screen. When the user finally responds hours later, replaying that
         * queue means acknowledging one takeover only to be handed the next.
         * The moment of anything queued more than [downtimeGrace] ago has
         * passed.
         *
         * A queued duplicate of the acknowledged reminder is dropped however
         * fresh: the user has just answered that reminder.
         */
        fun shouldPresentQueued(
            reminderId: UUID, queuedAt: Instant, acknowledgedId: UUID, now: Instant,
        ): Boolean = reminderId != acknowledgedId && queuedAt > now.minus(downtimeGrace)

        /** See the instance function; for a screen that has [events] to hand. */
        fun adherence(events: List<ReminderEvent>, since: Instant): Map<UUID, Double> {
            val fired = mutableMapOf<UUID, Int>()
            val completed = mutableMapOf<UUID, Int>()
            for (event in events) {
                if (event.date < since) continue
                when (event.outcome) {
                    ReminderEvent.Outcome.FIRED -> fired.merge(event.reminderId, 1, Int::plus)
                    ReminderEvent.Outcome.COMPLETED ->
                        completed.merge(event.reminderId, 1, Int::plus)
                    else -> Unit
                }
            }
            return fired.mapValues { (id, count) ->
                minOf(1.0, (completed[id] ?: 0).toDouble() / count)
            }
        }
    }
}
