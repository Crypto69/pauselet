package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * One step of a coached programme (a hold or a paced rep, a rest, or the
 * lead-in before an exercise) with its place on the session's clock, in
 * seconds, and the exercise it belongs to.
 */
data class ExercisePhase(
    val kind: Kind,
    /**
     * The exercise this phase belongs to. For a rest between exercises, the
     * one about to start.
     */
    val exerciseId: UUID,
    val exerciseName: String,
    /**
     * 1-based. For a rest between sets, the set just finished. 0 for the
     * lead-in and for a rest between exercises.
     */
    val set: Int,
    /**
     * 1-based. The rep being performed, or, for a rest between reps, the rep
     * just finished. 0 for the lead-in and for rests between sets or
     * exercises.
     */
    val rep: Int,
    /** Offset from the start of the session. */
    val start: Double,
    val duration: Double,
    /** The spoken line for the start of this phase. */
    val cue: String,
) {
    enum class Kind {
        GET_READY,

        /** One held repetition of an exercise with a hold time. */
        HOLD,

        /** One repetition without a hold, paced so the coach can count it. */
        REP,
        REST_BETWEEN_REPS,
        REST_BETWEEN_SETS,

        /**
         * The gap between one exercise finishing and the next one's lead-in.
         * Belongs to the exercise that is coming up.
         */
        REST_BETWEEN_EXERCISES,
    }

    val end: Double get() = start + duration

    /** The headline while this phase runs: "Set 1 · Rep 3", "Set 1 done". */
    val title: String
        get() = when (kind) {
            Kind.GET_READY -> "Get ready"
            Kind.HOLD, Kind.REP, Kind.REST_BETWEEN_REPS -> "Set $set · Rep $rep"
            Kind.REST_BETWEEN_SETS -> "Set $set done"
            Kind.REST_BETWEEN_EXERCISES -> "Up next"
        }

    /** What the countdown is counting: "Hold", "Go", "Rest". */
    val label: String
        get() = when (kind) {
            Kind.GET_READY -> "Get ready"
            Kind.HOLD -> "Hold"
            Kind.REP -> "Go"
            Kind.REST_BETWEEN_REPS -> "Rest"
            Kind.REST_BETWEEN_SETS -> "Rest between sets"
            Kind.REST_BETWEEN_EXERCISES -> "Rest"
        }
}

/** Something the coach says, at an offset on the session's clock. */
data class ExerciseCue(val at: Double, val text: String)

/**
 * The whole coached programme for one exercise or a run of them, computed once
 * when Start is pressed: for each exercise a short lead-in, then for every set
 * and rep a hold (or a paced rep), with the rests the exercise asks for in
 * between; and between exercises the rest the reminder asks for. Zero-length
 * rests are not emitted.
 *
 * Pure data, so every platform's coach runs the same programme and says the
 * same things.
 */
data class ExerciseTimeline(
    /** The exercises in the order they run. */
    val entries: List<Entry>,
    val phases: List<ExercisePhase>,
    /**
     * Sorted by time: one for the start of every phase, the countdown words
     * inside long holds, and the closing line at [totalDuration].
     */
    val cues: List<ExerciseCue>,
) {
    /**
     * One exercise's span on the clock: from its lead-in to the end of its
     * last set. A rest between exercises falls between one entry's [end] and
     * the next one's [start].
     */
    data class Entry(val id: UUID, val name: String, val start: Double, val end: Double)

    val totalDuration: Double get() = phases.lastOrNull()?.end ?: 0.0

    /** The panel's headline at the end, and the closing cue. */
    val completionTitle: String get() = completionTitle(entries.size)

    /**
     * Index of the phase containing [offset], treating each phase as half-open
     * (start until end); `null` at or past the end of the session. A negative
     * offset counts as the start.
     */
    fun phaseIndex(offset: Double): Int? {
        if (offset >= totalDuration) return null
        val clamped = maxOf(0.0, offset)
        return phases.indexOfLast { it.start <= clamped }
    }

    /** The exercises whose last set has run by [offset], in programme order. */
    fun finishedExerciseIds(offset: Double): List<UUID> =
        entries.filter { offset >= it.end }.map { it.id }

    /**
     * Where the exercise after [id] begins (its lead-in, past any rest between
     * the two), or the end of the session when [id] is the last or not in the
     * programme.
     */
    fun startOfExercise(after: UUID): Double {
        val index = entries.indexOfFirst { it.id == after }
        if (index < 0) return totalDuration
        return entries.getOrNull(index + 1)?.start ?: totalDuration
    }

    companion object {
        /**
         * Seconds between pressing Start and the first rep: long enough to get
         * into position, short enough not to feel like waiting.
         */
        const val LEAD_IN_SECONDS = 3

        /** Seconds allowed for one rep of an exercise with no hold time. */
        const val REP_SECONDS = 3

        /**
         * Holds at least this long get a spoken "Three. Two. One." at the end.
         * Shorter holds do not: the opening cue would still be being spoken.
         */
        const val COUNTDOWN_MINIMUM_HOLD = 6

        private fun completionTitle(entryCount: Int) =
            if (entryCount > 1) "All exercises complete" else "Exercise complete"

        /** "1 second" / "5 seconds". */
        fun seconds(count: Int): String = if (count == 1) "1 second" else "$count seconds"

        /** The programme for one exercise; `null` when it has no sets or reps. */
        fun of(exercise: Exercise): ExerciseTimeline? = of(listOf(exercise))

        /**
         * The programme for [exercises] in order, with
         * [restBetweenExercisesSeconds] between one finishing and the next
         * one's lead-in. Exercises with no sets or reps are left out; `null`
         * when nothing is left.
         */
        fun of(exercises: List<Exercise>, restBetweenExercisesSeconds: Int = 0): ExerciseTimeline? {
            val runnable = exercises.filter { it.sets >= 1 && it.reps >= 1 }
            if (runnable.isEmpty()) return null

            val phases = mutableListOf<ExercisePhase>()
            val entries = mutableListOf<Entry>()
            var cursor = 0.0

            runnable.forEachIndexed { index, exercise ->
                fun append(kind: ExercisePhase.Kind, set: Int, rep: Int, seconds: Int, cue: String) {
                    phases += ExercisePhase(
                        kind, exercise.id, exercise.name, set, rep, cursor, seconds.toDouble(), cue,
                    )
                    cursor += seconds
                }

                // The exercise before is signed off at the start of whatever
                // comes next, so its last rep is not talked over.
                var preamble = if (index > 0) "${runnable[index - 1].name} complete. " else ""
                if (index > 0 && restBetweenExercisesSeconds > 0) {
                    append(
                        ExercisePhase.Kind.REST_BETWEEN_EXERCISES, 0, 0, restBetweenExercisesSeconds,
                        "${preamble}Rest for ${seconds(restBetweenExercisesSeconds)}. " +
                            "Next, ${exercise.name}.",
                    )
                    preamble = ""
                }

                val entryStart = cursor
                append(
                    ExercisePhase.Kind.GET_READY, 0, 0, LEAD_IN_SECONDS,
                    "$preamble${exercise.name}. Get ready.",
                )
                for (set in 1..exercise.sets) {
                    for (rep in 1..exercise.reps) {
                        if (exercise.hasHold) {
                            append(
                                ExercisePhase.Kind.HOLD, set, rep, exercise.holdSeconds,
                                if (rep == 1) {
                                    "Set $set, rep 1. Hold for ${seconds(exercise.holdSeconds)}."
                                } else {
                                    "Rep $rep. Hold."
                                },
                            )
                        } else {
                            append(
                                ExercisePhase.Kind.REP, set, rep, REP_SECONDS,
                                if (rep == 1) "Set $set, rep 1." else "Rep $rep.",
                            )
                        }
                        if (rep < exercise.reps && exercise.restBetweenRepsSeconds > 0) {
                            append(
                                ExercisePhase.Kind.REST_BETWEEN_REPS, set, rep,
                                exercise.restBetweenRepsSeconds, "Rest.",
                            )
                        }
                    }
                    if (set < exercise.sets && exercise.restBetweenSetsSeconds > 0) {
                        append(
                            ExercisePhase.Kind.REST_BETWEEN_SETS, set, 0,
                            exercise.restBetweenSetsSeconds,
                            "Set $set done. Rest for ${seconds(exercise.restBetweenSetsSeconds)}.",
                        )
                    }
                }
                entries += Entry(exercise.id, exercise.name, entryStart, cursor)
            }

            return ExerciseTimeline(entries, phases, cues(phases, completionTitle(entries.size)))
        }

        private fun cues(phases: List<ExercisePhase>, closing: String): List<ExerciseCue> =
            buildList {
                for (phase in phases) {
                    add(ExerciseCue(phase.start, phase.cue))
                    if (phase.kind == ExercisePhase.Kind.HOLD &&
                        phase.duration >= COUNTDOWN_MINIMUM_HOLD
                    ) {
                        add(ExerciseCue(phase.end - 3, "Three."))
                        add(ExerciseCue(phase.end - 2, "Two."))
                        add(ExerciseCue(phase.end - 1, "One."))
                    }
                }
                add(ExerciseCue(phases.last().end, "$closing."))
            }
    }
}

/**
 * A cursor over a timeline, driven entirely by the `now` passed in, never by
 * counting ticks, so a stalled timer cannot make the coach drift from wall
 * time. An immutable value: every operation returns the session it leads to.
 *
 * A talking coach needs one more thing: the hold must not start counting while
 * "Hold for 5 seconds" is still being said. [beginAnnouncement] freezes the
 * clock at the start of the current phase and [finishAnnouncement] lets it
 * run, so the seconds on screen are the seconds the person gets.
 */
@ConsistentCopyVisibility
data class ExerciseSession private constructor(
    val timeline: ExerciseTimeline,
    val state: State,
    /** Session time accumulated by run segments that have ended. */
    private val banked: Double,
    /** When the current run segment began; `null` unless running. */
    private val runningSince: Instant?,
) {
    enum class State {
        RUNNING,

        /** Frozen at the start of a phase while its cue is being spoken. */
        ANNOUNCING,
        PAUSED,
        COMPLETED,
        STOPPED,
    }

    sealed interface Position {
        data class InPhase(val index: Int, val remaining: Double, val progress: Double) : Position
        data object Complete : Position
    }

    constructor(timeline: ExerciseTimeline, startedAt: Instant) :
        this(timeline, State.RUNNING, 0.0, startedAt)

    /**
     * Session time at [now], clamped to the timeline's length. A clock set
     * backwards never makes it shrink below what was banked.
     */
    fun elapsed(now: Instant): Double {
        val running = runningSince?.let {
            maxOf(0.0, Duration.between(it, now).toNanos() / 1e9)
        } ?: 0.0
        return minOf(banked + running, timeline.totalDuration)
    }

    fun position(now: Instant): Position {
        val offset = elapsed(now)
        val index = timeline.phaseIndex(offset) ?: return Position.Complete
        val phase = timeline.phases[index]
        val progress = if (phase.duration > 0) (offset - phase.start) / phase.duration else 1.0
        return Position.InPhase(index, phase.end - offset, progress)
    }

    fun phase(now: Instant): ExercisePhase? =
        timeline.phaseIndex(elapsed(now))?.let { timeline.phases[it] }

    /**
     * How many cues have fallen due by [now]. A driver remembers the last
     * count it acted on and speaks only the newest cue past it, so a clock
     * that jumps yields one utterance, not a burst.
     */
    fun cueCount(now: Instant): Int {
        val offset = elapsed(now)
        return timeline.cues.indexOfFirst { it.at > offset }.takeIf { it >= 0 } ?: timeline.cues.size
    }

    fun isFinished(now: Instant): Boolean = elapsed(now) >= timeline.totalDuration

    /**
     * True when nothing of the current phase has run yet, so a resume from a
     * pause that cut an announcement short can say it again.
     */
    fun isAtPhaseStart(now: Instant): Boolean = phase(now)?.let { elapsed(now) == it.start } ?: false

    /**
     * Rewinds to the start of the current phase and freezes there until
     * [finishAnnouncement]. Rewinding rather than freezing in place means the
     * driver's polling interval never eats into the hold.
     */
    fun beginAnnouncement(now: Instant): ExerciseSession {
        val phase = phase(now)
        if (state != State.RUNNING || phase == null) return this
        return copy(state = State.ANNOUNCING, banked = phase.start, runningSince = null)
    }

    fun finishAnnouncement(now: Instant): ExerciseSession =
        if (state == State.ANNOUNCING) copy(state = State.RUNNING, runningSince = now) else this

    fun pause(now: Instant): ExerciseSession {
        if (state != State.RUNNING && state != State.ANNOUNCING) return this
        return copy(state = State.PAUSED, banked = elapsed(now), runningSince = null)
    }

    fun resume(now: Instant): ExerciseSession =
        if (state == State.PAUSED) copy(state = State.RUNNING, runningSince = now) else this

    fun togglePause(now: Instant): ExerciseSession = when (state) {
        State.RUNNING, State.ANNOUNCING -> pause(now)
        State.PAUSED -> resume(now)
        State.COMPLETED, State.STOPPED -> this
    }

    /**
     * Jumps to the start of the next phase, or to the end from the last one.
     * Keeps whichever of running, announcing and paused the session was in.
     */
    fun skip(now: Instant): ExerciseSession =
        jump(phase(now)?.end ?: timeline.totalDuration, now)

    /** Moves the cursor to [offset] on the session's clock. */
    fun jump(offset: Double, now: Instant): ExerciseSession {
        if (!isLive) return this
        return copy(
            banked = offset.coerceIn(0.0, timeline.totalDuration),
            runningSince = if (state == State.RUNNING) now else runningSince,
        )
    }

    /** Ends the session where it is. Terminal. */
    fun stop(now: Instant): ExerciseSession {
        if (!isLive) return this
        return copy(state = State.STOPPED, banked = elapsed(now), runningSince = null)
    }

    /** Running, announcing or paused: not yet over. */
    val isLive: Boolean
        get() = state == State.RUNNING || state == State.ANNOUNCING || state == State.PAUSED

    /**
     * The completed session the first time it has run its course; `null`
     * otherwise, so a driver's completion side effects happen once.
     */
    fun completedIfFinished(now: Instant): ExerciseSession? {
        if (!isLive || !isFinished(now)) return null
        return copy(state = State.COMPLETED, banked = timeline.totalDuration, runningSince = null)
    }
}
