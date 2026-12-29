package com.pauselet.pauselet.coach

import com.pauselet.core.Exercise
import com.pauselet.core.ExercisePhase
import com.pauselet.core.ExerciseSession
import com.pauselet.core.ExerciseTimeline
import com.pauselet.core.Priority
import com.pauselet.core.Settings
import com.pauselet.pauselet.delivery.SoundRoute
import com.pauselet.pauselet.delivery.Sounds
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the exercise coach needs from a voice: say this now, or be quiet. An
 * interface so the coach can be driven without a synthesizer in tests.
 */
interface SpeechCoaching {
    /**
     * Interrupts whatever is being said and says [text]. [onFinish] runs when
     * the whole line has been said, or at once if it cannot be said at all. Not
     * when it is cut off by [stop] or by the next [speak], since whoever cut it
     * off has moved on.
     */
    fun speak(text: String, onFinish: (() -> Unit)? = null)
    fun stop()
}

/** How an exercise's row in the takeover presents itself. */
sealed interface ExerciseRowState {
    data object Idle : ExerciseRowState

    /** The obvious next one: its Start is highlighted. */
    data object Suggested : ExerciseRowState
    data class Active(val caption: String) : ExerciseRowState
    data object Completed : ExerciseRowState
    data object Cancelled : ExerciseRowState
}

/**
 * Drives one takeover's exercises: the session cursor, which exercises are
 * done or cancelled, and the one place its audio comes from.
 *
 * The Android twin of `iOS/PauseletiOS/ExerciseCoach.swift`. The session
 * itself is the pure [ExerciseSession] from the core, so every platform runs
 * the same programme and says the same things; this class only feeds it the
 * clock and acts on what it reports.
 *
 * With the voice on, every phase is announced before it is timed: the session
 * is frozen at the phase start while the cue is spoken and released when the
 * synthesizer says it has finished, so "hold for 5 seconds" is followed by
 * five seconds, not by whatever was left after the sentence.
 *
 * It keeps no timer: the takeover screen calls [tick] five times a second
 * while it is showing, and [sceneDidLeave] when it stops.
 *
 * @param speech `null` when the voice coach is off; chimes still play and
 *   phases start on time rather than after an announcement.
 * @param clock injected so tests can drive the coach without waiting.
 */
class ExerciseCoach(
    val exercises: List<Exercise>,
    private val restBetweenExercisesSeconds: Int = 0,
    settings: Settings,
    private val speech: SpeechCoaching?,
    private val play: (sound: String, route: SoundRoute) -> Unit,
    private val clock: () -> Instant = Instant::now,
) {
    data class State(
        /** Finished by the coach. */
        val completed: Set<UUID> = emptySet(),
        /** Exercises the user has said they are not doing this time. */
        val cancelled: Set<UUID> = emptySet(),
        val session: ExerciseSession? = null,
        /** Refreshed on every tick; the screen derives its countdown from it. */
        val now: Instant,
        private val exercises: List<Exercise>,
    ) {
        val phase: ExercisePhase? get() = session?.phase(now)

        /**
         * The exercise the session is on right now; `null` between sessions
         * and once one has completed.
         */
        val activeExerciseId: UUID? get() = phase?.exerciseId

        /** Neither done nor cancelled, in programme order: what Start All runs. */
        val remainingIds: List<UUID>
            get() = exercises.map { it.id }.filter { it !in completed && it !in cancelled }

        /**
         * The exercise whose Start is highlighted, so the obvious next thing
         * is one tap away.
         */
        val suggestedId: UUID? get() = remainingIds.firstOrNull()

        /**
         * Start All earns its place once there are two or more left to run;
         * with one, it is the same as Start.
         */
        val canStartAll: Boolean get() = remainingIds.size > 1

        fun rowState(id: UUID): ExerciseRowState {
            val phase = phase
            if (phase?.exerciseId == id) {
                val caption = "${phase.title} · ${phase.label}"
                val isPaused = session?.state == ExerciseSession.State.PAUSED
                return ExerciseRowState.Active(if (isPaused) "Paused · $caption" else caption)
            }
            return when (id) {
                in completed -> ExerciseRowState.Completed
                in cancelled -> ExerciseRowState.Cancelled
                suggestedId -> ExerciseRowState.Suggested
                else -> ExerciseRowState.Idle
            }
        }
    }

    private val _state = MutableStateFlow(State(now = clock(), exercises = exercises))
    val state: StateFlow<State> = _state.asStateFlow()

    private var current: State
        get() = _state.value
        set(value) {
            _state.value = value
        }

    private val playsSounds = settings.playsSound(Priority.CRITICAL)
    private var spokenCueCount = 0
    private var lastPhaseIndex: Int? = null

    /** The utterance in flight: which phase it announces, and when to give up on it. */
    private data class Announcement(
        val generation: Int, val phase: ExercisePhase, val giveUpAt: Instant,
    )

    private var announcement: Announcement? = null
    private var announcementGeneration = 0

    // MARK: Session control

    /** Coaches [id] from the top, replacing any session in progress. */
    fun start(id: UUID) {
        val exercise = exercises.firstOrNull { it.id == id } ?: return
        val timeline = ExerciseTimeline.of(exercise) ?: return
        current = current.copy(completed = current.completed - id, cancelled = current.cancelled - id)
        run(timeline)
    }

    fun startSuggested() {
        current.suggestedId?.let(::start)
    }

    /**
     * Runs every exercise still to do, in order, with the reminder's rest
     * between one and the next, replacing any session in progress.
     */
    fun startAll() {
        val remaining = current.remainingIds.toSet()
        val queue = exercises.filter { it.id in remaining }
        run(ExerciseTimeline.of(queue, restBetweenExercisesSeconds) ?: return)
    }

    /**
     * @param paused a run handed over while paused (the exercise being coached
     *   was cancelled mid-pause) stays paused; nothing is said until the user
     *   resumes.
     */
    private fun run(timeline: ExerciseTimeline, paused: Boolean = false) {
        speech?.stop()
        announcement = null
        val now = clock()
        val fresh = ExerciseSession(timeline, startedAt = now)
        current = current.copy(session = if (paused) fresh.pause(now) else fresh)
        spokenCueCount = 0
        lastPhaseIndex = null
        tick() // Announces "Get ready" straight away rather than a tick later.
    }

    fun togglePause() {
        val live = current.session?.takeIf { it.isLive } ?: return
        val now = clock()
        val session = live.togglePause(now)
        current = current.copy(session = session, now = now)
        if (session.state == ExerciseSession.State.PAUSED) {
            speech?.stop()
            announcement = null
        } else if (speech != null && session.isAtPhaseStart(now)) {
            // A pause that cut the cue short leaves the phase untouched; say it
            // again so the person knows what they are resuming into.
            announceCurrentPhase()
        }
        tick()
    }

    /**
     * Jumps to the next phase. Anything half-said is cut off so it cannot run
     * into the next cue.
     */
    fun skip() = move { session, now -> session.skip(now) }

    private fun move(reposition: (ExerciseSession, Instant) -> ExerciseSession) {
        val live = current.session?.takeIf { it.isLive } ?: return
        speech?.stop()
        announcement = null
        val now = clock()
        // An announcement that was in progress is gone with its phase; the
        // tick announces the new one.
        current = current.copy(session = reposition(live, now).finishAnnouncement(now))
        tick()
    }

    /**
     * Abandons the session; the exercise it was on stays neither done nor
     * cancelled.
     */
    fun stop() {
        speech?.stop()
        announcement = null
        current = current.copy(session = null)
    }

    // MARK: Cancels

    /**
     * "Not doing this one": dims the row and moves the suggestion on. Start on
     * the row takes it back. An exercise still to come in the run in progress
     * is taken out of it; the one being coached hands over to the next, or
     * ends the session when it was the last (or on its own).
     */
    fun cancel(id: UUID) {
        // Judge "being coached" by the clock, not the last tick.
        val now = clock()
        current = current.copy(
            now = now, completed = current.completed - id, cancelled = current.cancelled + id,
        )
        val session = current.session?.takeIf { it.isLive } ?: return
        val dropped = session.timeline.entries.firstOrNull { it.id == id } ?: return
        if (session.elapsed(now) < dropped.end) dropFromRun(dropped, session, now)
    }

    /**
     * Takes a cancelled exercise out of the run in progress. The timeline is
     * rebuilt without it, which is what keeps the coaching honest: the
     * exercise is never announced or run, its row never lights up, and the
     * next lead-in signs off the exercise that actually finished before it.
     * One still ahead of the cursor leaves the session exactly where it was,
     * in the state it was in; the one being coached hands over to whatever
     * follows it, from its lead-in, or ends the session when nothing does.
     */
    private fun dropFromRun(
        dropped: ExerciseTimeline.Entry, old: ExerciseSession, now: Instant,
    ) {
        val entries = old.timeline.entries
        val isActive = old.phase(now)?.exerciseId == dropped.id
        val kept = if (isActive) {
            entries.dropWhile { it.id != dropped.id }.drop(1)
        } else {
            entries.filter { it.id != dropped.id }
        }
        if (isActive && kept.isEmpty()) {
            // Nothing follows. A run of several is over, so it completes as it
            // would have a moment later; an exercise on its own just stops.
            if (entries.size > 1) {
                move { session, at -> session.jump(session.timeline.totalDuration, at) }
            } else {
                stop()
            }
            return
        }
        val queue = kept.mapNotNull { entry -> exercises.firstOrNull { it.id == entry.id } }
        val timeline = ExerciseTimeline.of(queue, restBetweenExercisesSeconds) ?: return stop()
        if (isActive) {
            run(timeline, paused = old.state == ExerciseSession.State.PAUSED)
            return
        }
        // Everything before the cursor is unchanged (same phases, same cues),
        // so the session carries on from the same offset. An announcement in
        // flight still matches its phase and is released as normal when the
        // synthesizer reports back.
        val moved = ExerciseSession(timeline, startedAt = now).jump(old.elapsed(now), now)
        current = current.copy(
            session = when (old.state) {
                ExerciseSession.State.PAUSED -> moved.pause(now)
                ExerciseSession.State.ANNOUNCING -> moved.beginAnnouncement(now)
                else -> moved
            },
        )
    }

    /**
     * Silences and stops everything. Done, Snooze and closing the takeover all
     * end here.
     */
    fun shutDown() {
        speech?.stop()
        announcement = null
    }

    /**
     * A hold must not "complete" in someone's pocket: pause when the takeover
     * leaves the screen, which is what both locking the phone and switching
     * apps look like from here. The user resumes when they are back in
     * position.
     */
    fun sceneDidLeave() {
        val session = current.session ?: return
        if (session.state != ExerciseSession.State.RUNNING &&
            session.state != ExerciseSession.State.ANNOUNCING
        ) {
            return
        }
        speech?.stop()
        announcement = null
        current = current.copy(session = session.pause(clock()))
    }

    // MARK: The tick

    fun tick() {
        val now = clock()
        current = current.copy(now = now)
        val before = current.session ?: return
        // If the synthesizer never reports back (no usable voice, say), the
        // hold must still start: nobody should be frozen at "Get ready".
        announcement?.let { if (now >= it.giveUpAt) return release(it.generation) }

        val timeline = before.timeline
        val elapsed = before.elapsed(now)

        // Exercises whose last set has run are done, with the finishing chime,
        // and the suggestion moves on. A cancelled one that was jumped over is
        // left as cancelled. An exercise can only end at a phase boundary.
        val phaseIndex = timeline.phaseIndex(elapsed)
        val phaseChanged = phaseIndex != lastPhaseIndex
        val finished = if (phaseChanged) {
            timeline.finishedExerciseIds(elapsed)
                .filter { it !in current.completed && it !in current.cancelled }
        } else {
            emptyList()
        }
        if (finished.isNotEmpty()) {
            current = current.copy(completed = current.completed + finished)
            if (playsSounds) play(Sounds.COUNTDOWN_COMPLETE, SoundRoute.COACH)
        }
        // A phase boundary that is also an exercise boundary has had its chime.
        if (phaseChanged && lastPhaseIndex != null && phaseIndex != null &&
            finished.isEmpty() && playsSounds
        ) {
            play(Sounds.PHASE, SoundRoute.COACH)
        }
        lastPhaseIndex = phaseIndex

        if (speech != null) {
            val isRunning = before.state == ExerciseSession.State.RUNNING
            if (phaseChanged && phaseIndex != null && isRunning) {
                // A new phase with the voice on: freeze at its start, say its
                // cue, and let the clock go when the sentence is over.
                spokenCueCount = before.beginAnnouncement(now).cueCount(now)
                announceCurrentPhase()
                return
            }
            // Cues inside a phase (the "Three. Two. One." countdown) and the
            // closing line are spoken without stopping the clock. Only the
            // newest: after a stall the ones in between are stale, not a
            // backlog to read out.
            val cueCount = before.cueCount(now)
            if (cueCount > spokenCueCount && isRunning) {
                speech.speak(timeline.cues[cueCount - 1].text)
            }
            spokenCueCount = maxOf(spokenCueCount, cueCount)
        }

        before.completedIfFinished(now)?.let { current = current.copy(session = it) }
    }

    /**
     * Says the current phase's cue and releases the session when it has been
     * said.
     */
    private fun announceCurrentPhase() {
        val speech = speech ?: return
        val now = current.now
        val session = current.session?.beginAnnouncement(now) ?: return
        val phase = session.phase(now) ?: return
        current = current.copy(session = session)
        announcementGeneration += 1
        val generation = announcementGeneration
        announcement = Announcement(generation, phase, now.plus(announcementLimit))
        speech.speak(phase.cue) { release(generation) }
    }

    /**
     * Lets the clock run if the session is still frozen by the announcement
     * numbered [generation]. The number ties the release to the utterance that
     * asked for it: a cue re-spoken after a pause, or a session restarted on
     * the same exercise, has an equal phase but must not be released by the
     * earlier utterance.
     */
    private fun release(generation: Int) {
        val pending = announcement?.takeIf { it.generation == generation } ?: return
        announcement = null
        val session = current.session ?: return
        if (session.state != ExerciseSession.State.ANNOUNCING ||
            session.phase(current.now) != pending.phase
        ) {
            return
        }
        current = current.copy(session = session.finishAnnouncement(clock()))
        tick()
    }

    private companion object {
        val announcementLimit: Duration = Duration.ofSeconds(8)
    }
}
