package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * When Pauselet may ask for a rating in the store it was installed from.
 *
 * The question itself is the store's own sheet, which the app can request but
 * never see: not whether it appeared, not what was answered. So the only thing
 * decided here is *when to request it*, and the answer is "rarely, and only to
 * someone the app is evidently working for".
 *
 * The moment is chosen by the caller: straight after the person presses Done
 * on a takeover in the app. Not when a takeover finishes by itself, never
 * while a reminder is demanding attention, and never from a notification.
 */
object RatingPrompt {
    /** Completed reminders in History before the first request. */
    const val MINIMUM_COMPLETIONS = 20

    /**
     * Different days those completions must fall on. Twenty ticks in one
     * afternoon is someone trying the app; five days is someone using it.
     */
    const val MINIMUM_ACTIVE_DAYS = 5

    /** Days between two requests, whatever the version. */
    const val MINIMUM_DAYS_BETWEEN_ASKS = 120

    /**
     * How long after the takeover closes before the request is made, so the
     * screen is handed back first and the sheet arrives on its own.
     */
    val delayAfterTakeover: Duration = Duration.ofMillis(1500)

    /**
     * What has been asked so far. Kept outside `data.json`: it is not the
     * user's data, and it belongs to this install rather than to a backup.
     */
    data class Record(val lastAskedVersion: String? = null, val lastAskedAt: Instant? = null)

    /**
     * Whether to request a rating now. All of: enough completed reminders,
     * spread over enough days; this version has not asked yet; and the last
     * request, by any version, was long enough ago.
     */
    fun shouldAsk(
        record: Record, version: String, events: List<ReminderEvent>, now: Instant, zone: ZoneId,
    ): Boolean {
        if (record.lastAskedVersion == version) return false
        // A stamp in the future (the clock was moved) counts as "just asked":
        // waiting is the safe side to err on.
        val gap = Duration.ofDays(MINIMUM_DAYS_BETWEEN_ASKS.toLong())
        if (record.lastAskedAt != null && Duration.between(record.lastAskedAt, now) < gap) {
            return false
        }
        val completions = events.filter {
            it.outcome == ReminderEvent.Outcome.COMPLETED && it.date <= now
        }
        val days = completions.mapTo(mutableSetOf()) { CalendarMath.dayOf(it.date, zone) }
        return completions.size >= MINIMUM_COMPLETIONS && days.size >= MINIMUM_ACTIVE_DAYS
    }
}

/** Where the [RatingPrompt.Record] is kept between launches. */
interface RatingRecordStoring {
    var record: RatingPrompt.Record
}

/**
 * Holds the rule and its record for one running app. The shell calls
 * [takeoverFinished] when a takeover ends in Done, and is called back a moment
 * later if the store should be asked.
 *
 * The request is recorded when it is made, not when it is decided: it may be
 * called off in between, and only a request that was really made should use up
 * this version's turn.
 */
class RatingPrompter(
    val mode: Mode,
    private val version: String,
    private val store: RatingRecordStoring,
    private val scope: CoroutineScope,
    private val now: () -> Instant = { Instant.now() },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    enum class Mode {
        /** This build never asks: it did not come from a store. */
        OFF,

        /** Asks when [RatingPrompt.shouldAsk] says so. */
        WHEN_EARNED,

        /** Asks after every finished takeover, for testing the sheet. */
        ALWAYS,
    }

    private var pending: Job? = null

    /** Whether a request is waiting out its delay or being made. */
    val isWaiting: Boolean get() = pending != null

    /** Whether a takeover that just ended in Done should be followed by a request. */
    fun shouldAsk(events: List<ReminderEvent>): Boolean = when (mode) {
        Mode.OFF -> false
        Mode.ALWAYS -> true
        Mode.WHEN_EARNED -> RatingPrompt.shouldAsk(store.record, version, events, now(), zone())
    }

    /** The request is being made now: this version has had its turn. */
    fun recordAsked() {
        store.record = RatingPrompt.Record(version, now())
    }

    /**
     * A takeover was just finished with Done and nothing is queued behind it.
     * If the rating has been earned, [ask] is called once the screen has had
     * [after] to be handed back, unless [isInterrupted] says a reminder is on
     * screen again or the app is no longer in front.
     *
     * [ask] answers whether the request really reached the store. Only then is
     * it recorded; otherwise the turn is left for the next finished takeover.
     */
    fun takeoverFinished(
        events: List<ReminderEvent>,
        after: Duration = RatingPrompt.delayAfterTakeover,
        isInterrupted: () -> Boolean = { false },
        ask: suspend () -> Boolean,
    ) {
        if (pending != null || !shouldAsk(events)) return
        val job = scope.launch {
            try {
                delay(after.toMillis())
                if (!isInterrupted() && ask()) recordAsked()
            } finally {
                pending = null
            }
        }
        // Set only if still running: an immediate dispatcher may already have
        // finished it.
        if (job.isActive) pending = job
    }

    companion object {
        /**
         * The mode for this launch. [override] is `off` to silence a store
         * build, or `always` to make any build request the sheet after every
         * finished takeover, which is how it is tested.
         */
        fun mode(isStoreBuild: Boolean, override: String?): Mode =
            when (override?.trim()?.lowercase()) {
                "off" -> Mode.OFF
                "always" -> Mode.ALWAYS
                else -> if (isStoreBuild) Mode.WHEN_EARNED else Mode.OFF
            }
    }
}
