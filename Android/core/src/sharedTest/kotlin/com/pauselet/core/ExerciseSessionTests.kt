package com.pauselet.core

import com.pauselet.core.ExercisePhase.Kind
import com.pauselet.core.ExerciseSession.State
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToLong
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The coached programme: what a timeline contains for one exercise and for a
 * run of them, what the coach says when, and how the session cursor follows
 * wall time through pause, resume and skip.
 */
class ExerciseSessionTests {
    private val start: Instant = epoch(1_760_000_000)

    private fun at(seconds: Double): Instant = start.plusNanos((seconds * 1e9).roundToLong())
    private fun at(seconds: Int): Instant = start.plusSeconds(seconds.toLong())

    /** 2 sets × 3 reps, 5 s hold, 2 s between reps, 10 s between sets. */
    private val twoByThree = Exercise(
        name = "Chin tucks", sets = 2, reps = 3,
        holdSeconds = 5, restBetweenRepsSeconds = 2, restBetweenSetsSeconds = 10,
    )

    private fun timeline(exercise: Exercise): ExerciseTimeline =
        assertNotNull(ExerciseTimeline.of(exercise))

    private fun timeline(exercises: List<Exercise>, rest: Int = 0): ExerciseTimeline =
        assertNotNull(ExerciseTimeline.of(exercises, restBetweenExercisesSeconds = rest))

    private fun session() = ExerciseSession(timeline(twoByThree), startedAt = start)

    // MARK: - Timeline

    /**
     * An exercise with no hold is still coached: each rep gets the fixed tempo
     * instead of a hold, so a whole programme can run unattended.
     */
    @Test
    fun exerciseWithoutAHoldIsPacedRepByRep() {
        val timeline = timeline(
            Exercise(name = "Squats", sets = 1, reps = 3, restBetweenRepsSeconds = 2),
        )

        assertEquals(
            listOf(
                Kind.GET_READY, Kind.REP, Kind.REST_BETWEEN_REPS, Kind.REP,
                Kind.REST_BETWEEN_REPS, Kind.REP,
            ),
            timeline.phases.map { it.kind },
        )
        assertEquals(ExerciseTimeline.REP_SECONDS.toDouble(), timeline.phases[1].duration)
        assertEquals("Set 1 · Rep 1", timeline.phases[1].title)
        assertEquals("Go", timeline.phases[1].label)
        assertEquals("Set 1, rep 1.", timeline.phases[1].cue)
        assertEquals("Rep 2.", timeline.phases[3].cue)
        assertEquals(3.0 + 3 * 3 + 2 * 2, timeline.totalDuration)
        assertFalse(
            timeline.cues.any { it.text == "Three." },
            "The countdown belongs to holds, not paced reps",
        )
    }

    @Test
    fun nothingRunnableHasNoTimeline() {
        assertNull(ExerciseTimeline.of(Exercise(name = "Squats", sets = 0)))
        assertNull(ExerciseTimeline.of(emptyList()))
        assertNull(ExerciseTimeline.of(listOf(Exercise(name = "Squats", reps = 0))))
    }

    @Test
    fun timelinePhasesForTwoSetsOfThree() {
        val phases = timeline(twoByThree).phases.map {
            "${it.kind} ${it.set} ${it.rep} ${it.start.toInt()} ${it.duration.toInt()}"
        }

        assertEquals(
            listOf(
                "GET_READY 0 0 0 3",
                "HOLD 1 1 3 5",
                "REST_BETWEEN_REPS 1 1 8 2",
                "HOLD 1 2 10 5",
                "REST_BETWEEN_REPS 1 2 15 2",
                "HOLD 1 3 17 5", // no rest after the last rep of a set
                "REST_BETWEEN_SETS 1 0 22 10",
                "HOLD 2 1 32 5",
                "REST_BETWEEN_REPS 2 1 37 2",
                "HOLD 2 2 39 5",
                "REST_BETWEEN_REPS 2 2 44 2",
                "HOLD 2 3 46 5", // and nothing after the last set
            ),
            phases,
        )
    }

    @Test
    fun zeroRestsEmitNoRestPhases() {
        val timeline = timeline(Exercise(name = "Plank", sets = 2, reps = 2, holdSeconds = 4))

        assertEquals(
            listOf(Kind.GET_READY, Kind.HOLD, Kind.HOLD, Kind.HOLD, Kind.HOLD),
            timeline.phases.map { it.kind },
        )
        assertEquals(3.0 + 4 * 4, timeline.totalDuration)
    }

    @Test
    fun singleSetSingleRep() {
        val timeline = timeline(
            Exercise(
                name = "Plank", sets = 1, reps = 1, holdSeconds = 30,
                restBetweenRepsSeconds = 5, restBetweenSetsSeconds = 60,
            ),
        )

        assertEquals(listOf(Kind.GET_READY, Kind.HOLD), timeline.phases.map { it.kind })
        assertEquals(33.0, timeline.totalDuration)
    }

    @Test
    fun totalDurationSumsPhases() {
        val timeline = timeline(twoByThree)
        assertEquals(51.0, timeline.totalDuration)
        assertEquals(timeline.phases.sumOf { it.duration }, timeline.totalDuration)
    }

    @Test
    fun phaseIndexAtBoundariesIsHalfOpen() {
        val timeline = timeline(twoByThree)

        assertEquals(0, timeline.phaseIndex(-1.0), "Before the start counts as the start")
        assertEquals(0, timeline.phaseIndex(0.0))
        assertEquals(0, timeline.phaseIndex(2.999))
        assertEquals(1, timeline.phaseIndex(3.0), "The end of a phase is the next phase")
        assertEquals(6, timeline.phaseIndex(22.0))
        assertEquals(11, timeline.phaseIndex(50.999))
        assertNull(timeline.phaseIndex(51.0))
        assertNull(timeline.phaseIndex(1000.0))
    }

    @Test
    fun phaseTitlesAndLabels() {
        val phases = timeline(twoByThree).phases

        assertEquals("Get ready", phases[0].title)
        assertEquals("Get ready", phases[0].label)
        assertEquals("Set 1 · Rep 1", phases[1].title)
        assertEquals("Hold", phases[1].label)
        assertEquals("Set 1 · Rep 1", phases[2].title)
        assertEquals("Rest", phases[2].label)
        assertEquals("Set 1 done", phases[6].title)
        assertEquals("Rest between sets", phases[6].label)
    }

    // MARK: - Cues

    @Test
    fun cueTextPerPhaseKind() {
        val timeline = timeline(twoByThree)

        assertEquals("Chin tucks. Get ready.", timeline.phases[0].cue)
        assertEquals("Set 1, rep 1. Hold for 5 seconds.", timeline.phases[1].cue)
        assertEquals("Rest.", timeline.phases[2].cue)
        assertEquals("Rep 2. Hold.", timeline.phases[3].cue)
        assertEquals("Set 1 done. Rest for 10 seconds.", timeline.phases[6].cue)
        assertEquals("Set 2, rep 1. Hold for 5 seconds.", timeline.phases[7].cue)

        val oneSecond = timeline(Exercise(name = "Blink", sets = 1, reps = 1, holdSeconds = 1))
        assertEquals("Set 1, rep 1. Hold for 1 second.", oneSecond.phases[1].cue)
    }

    @Test
    fun countdownCuesOnlyForHoldsOfSixSecondsOrMore() {
        val short = timeline(Exercise(name = "Short", sets = 1, reps = 1, holdSeconds = 5))
        assertFalse(short.cues.any { it.text == "Three." })

        val long = timeline(Exercise(name = "Long", sets = 1, reps = 1, holdSeconds = 6))
        val countdown = long.cues.filter { it.text in listOf("Three.", "Two.", "One.") }
        assertEquals(listOf("Three.", "Two.", "One."), countdown.map { it.text })
        // The hold runs 3...9; the words land on the last three seconds.
        assertEquals(listOf(6.0, 7.0, 8.0), countdown.map { it.at })
    }

    @Test
    fun cuesAreSortedAndEndWithExerciseComplete() {
        val timeline = timeline(
            Exercise(
                name = "Long", sets = 2, reps = 2, holdSeconds = 8,
                restBetweenRepsSeconds = 1, restBetweenSetsSeconds = 4,
            ),
        )

        assertEquals(timeline.cues.map { it.at }.sorted(), timeline.cues.map { it.at })
        assertEquals("Long. Get ready.", timeline.cues.first().text)
        assertEquals("Exercise complete.", timeline.cues.last().text)
        assertEquals(timeline.totalDuration, timeline.cues.last().at)
        // Every phase start has exactly one cue.
        for (phase in timeline.phases) {
            assertEquals(1, timeline.cues.count { it.at == phase.start }, "$phase")
        }
    }

    @Test
    fun everyPhaseNamesItsExercise() {
        val timeline = timeline(twoByThree)

        assertEquals(listOf(twoByThree.id), timeline.entries.map { it.id })
        assertEquals(0.0, timeline.entries.first().start)
        assertEquals(timeline.totalDuration, timeline.entries.first().end)
        assertEquals("Exercise complete", timeline.completionTitle)
        for (phase in timeline.phases) {
            assertEquals(twoByThree.id, phase.exerciseId)
            assertEquals("Chin tucks", phase.exerciseName)
        }
    }

    // MARK: - A run of exercises

    /**
     * Two exercises with 10 s between them: the first, the rest (which belongs
     * to the second), the second's lead-in, the second.
     */
    @Test
    fun sequencePutsTheRestBetweenExercisesBeforeTheNextLeadIn() {
        val tucks = Exercise(name = "Chin tucks", sets = 1, reps = 2, holdSeconds = 5)
        val shifts = Exercise(name = "Weight shifts", sets = 1, reps = 2)
        val timeline = timeline(listOf(tucks, shifts), rest = 10)

        assertEquals(
            listOf(
                "GET_READY 0 3",
                "HOLD 3 5",
                "HOLD 8 5",
                "REST_BETWEEN_EXERCISES 13 10",
                "GET_READY 23 3",
                "REP 26 3",
                "REP 29 3",
            ),
            timeline.phases.map { "${it.kind} ${it.start.toInt()} ${it.duration.toInt()}" },
        )
        assertEquals(shifts.id, timeline.phases[3].exerciseId, "The rest is the next one's")
        assertEquals("Up next", timeline.phases[3].title)
        assertEquals("Rest", timeline.phases[3].label)

        assertEquals(listOf(tucks.id, shifts.id), timeline.entries.map { it.id })
        assertEquals(13.0, timeline.entries[0].end)
        assertEquals(23.0, timeline.entries[1].start)
        assertEquals(32.0, timeline.entries[1].end)
        assertEquals(32.0, timeline.totalDuration)
        assertEquals("All exercises complete", timeline.completionTitle)
    }

    @Test
    fun sequenceCuesSignOffTheExerciseBefore() {
        val tucks = Exercise(name = "Chin tucks", sets = 1, reps = 1, holdSeconds = 5)
        val shifts = Exercise(name = "Weight shifts", sets = 1, reps = 1)
        val rows = Exercise(name = "Rows", sets = 1, reps = 1)

        val withRest = timeline(listOf(tucks, shifts), rest = 30)
        assertEquals(
            "Chin tucks complete. Rest for 30 seconds. Next, Weight shifts.",
            withRest.phases[2].cue,
        )
        assertEquals("Weight shifts. Get ready.", withRest.phases[3].cue)
        assertEquals("All exercises complete.", withRest.cues.last().text)

        val noRest = timeline(listOf(tucks, shifts, rows))
        assertEquals(
            listOf(
                Kind.GET_READY, Kind.HOLD, Kind.GET_READY, Kind.REP, Kind.GET_READY, Kind.REP,
            ),
            noRest.phases.map { it.kind },
        )
        assertEquals("Chin tucks complete. Weight shifts. Get ready.", noRest.phases[2].cue)
        assertEquals("Weight shifts complete. Rows. Get ready.", noRest.phases[4].cue)
    }

    @Test
    fun finishedExercisesAndTheStartOfTheNext() {
        val tucks = Exercise(name = "Chin tucks", sets = 1, reps = 2, holdSeconds = 5)
        val shifts = Exercise(name = "Weight shifts", sets = 1, reps = 2)
        val timeline = timeline(listOf(tucks, shifts), rest = 10)

        assertEquals(emptyList(), timeline.finishedExerciseIds(12.9))
        assertEquals(listOf(tucks.id), timeline.finishedExerciseIds(13.0))
        assertEquals(listOf(tucks.id), timeline.finishedExerciseIds(31.9))
        assertEquals(listOf(tucks.id, shifts.id), timeline.finishedExerciseIds(32.0))

        assertEquals(
            23.0, timeline.startOfExercise(after = tucks.id),
            message = "Past the rest, to the next lead-in",
        )
        assertEquals(
            32.0, timeline.startOfExercise(after = shifts.id), message = "The last one: the end",
        )
        assertEquals(32.0, timeline.startOfExercise(after = UUID.randomUUID()))
    }

    @Test
    fun sequenceLeavesOutWhatCannotRun() {
        val tucks = Exercise(name = "Chin tucks", sets = 1, reps = 1, holdSeconds = 5)
        val broken = Exercise(name = "Nothing", sets = 0, reps = 0)
        val timeline = timeline(listOf(broken, tucks))

        assertEquals(listOf(tucks.id), timeline.entries.map { it.id })
        assertEquals("Chin tucks. Get ready.", timeline.phases.first().cue)
    }

    @Test
    fun jumpMovesTheCursorAndClampsToTheSession() {
        var session = session()

        session = session.jump(32.0, at(4))
        assertEquals(32.0, session.elapsed(at(4)))
        assertEquals("Set 2 · Rep 1", session.phase(at(4))?.title)
        assertEquals(
            33.0, session.elapsed(at(5)), message = "Keeps running from the new position",
        )

        session = session.jump(1000.0, at(5))
        assertTrue(session.isFinished(at(5)))

        session = session.stop(at(5))
        session = session.jump(0.0, at(5))
        assertTrue(session.isFinished(at(5)), "A stopped session does not move")
    }

    // MARK: - Session

    @Test
    fun startCountsTheGetReadyCueImmediately() {
        val session = session()

        assertEquals(State.RUNNING, session.state)
        assertEquals(1, session.cueCount(start))
        assertEquals(Kind.GET_READY, session.phase(start)?.kind)
    }

    @Test
    fun elapsedFollowsWallClockNotTicks() {
        val session = session()

        // Nothing observed the session in between; it must still be right.
        assertEquals(4.7, session.elapsed(at(4.7)), 0.0001)
        val position = assertIs<ExerciseSession.Position.InPhase>(session.position(at(4.7)))
        assertEquals(1, position.index)
        assertEquals(3.3, position.remaining, 0.0001)
        assertEquals(1.7 / 5, position.progress, 0.0001)
    }

    @Test
    fun pauseFreezesElapsedAndResumeContinues() {
        var session = session()

        session = session.pause(at(4))
        assertEquals(State.PAUSED, session.state)
        assertEquals(4.0, session.elapsed(at(4)))
        assertEquals(4.0, session.elapsed(at(60)), message = "Paused time does not count")

        session = session.resume(at(60))
        assertEquals(State.RUNNING, session.state)
        assertEquals(5.5, session.elapsed(at(61.5)), 0.0001)

        session = session.togglePause(at(62))
        assertEquals(State.PAUSED, session.state)
        session = session.togglePause(at(70))
        assertEquals(State.RUNNING, session.state)
        assertEquals(6.0, session.elapsed(at(70)), 0.0001)
    }

    @Test
    fun skipJumpsToNextPhaseStart() {
        val session = session().skip(at(4)) // inside hold 1 (3...8) → rest at 8

        assertEquals(8.0, session.elapsed(at(4)))
        assertEquals(Kind.REST_BETWEEN_REPS, session.phase(at(4))?.kind)
        assertEquals(State.RUNNING, session.state)
        assertEquals(
            9.0, session.elapsed(at(5)), message = "Keeps running from the new position",
        )
    }

    @Test
    fun skipWhilePausedStaysPaused() {
        val session = session().pause(at(4)).skip(at(30))

        assertEquals(State.PAUSED, session.state)
        assertEquals(8.0, session.elapsed(at(100)))
    }

    @Test
    fun skipPastLastPhaseFinishes() {
        val session = session().skip(at(47)) // inside the last hold (46...51)

        assertTrue(session.isFinished(at(47)))
        assertEquals(ExerciseSession.Position.Complete, session.position(at(47)))
        val completed = assertNotNull(session.completedIfFinished(at(47)))
        assertEquals(State.COMPLETED, completed.state)
    }

    @Test
    fun cueCountAfterStallReportsOnlyTheCount() {
        val session = session()

        // The get-ready cue, then hold, rest, hold at 3, 8 and 10.
        assertEquals(1, session.cueCount(at(2.9)))
        assertEquals(2, session.cueCount(at(3)))
        assertEquals(4, session.cueCount(at(11)))
        // A driver that last acted on count 1 speaks cues[3] only.
        assertEquals("Rep 2. Hold.", session.timeline.cues[3].text)
        assertEquals(session.timeline.cues.size, session.cueCount(at(51)))
    }

    @Test
    fun completionIsReportedExactlyOnce() {
        val session = session()

        assertNull(session.completedIfFinished(at(50.9)))
        val completed = assertNotNull(session.completedIfFinished(at(51)))
        assertNull(completed.completedIfFinished(at(52)))
        assertEquals(State.COMPLETED, completed.state)
        assertEquals(51.0, completed.elapsed(at(500)), message = "Clamped at the end")
        assertEquals(completed.timeline.cues.size, completed.cueCount(at(500)))
    }

    @Test
    fun clockSetBackwardsDoesNotGoNegative() {
        var session = session()

        assertEquals(0.0, session.elapsed(at(-30)))
        assertEquals(Kind.GET_READY, session.phase(at(-30))?.kind)

        session = session.pause(at(10))
        session = session.resume(at(20))
        assertEquals(10.0, session.elapsed(at(15)), message = "Never below what was banked")
    }

    @Test
    fun announcementFreezesAtThePhaseStart() {
        var session = session()

        // The driver noticed the hold 0.4 s late; the hold must not be shorter
        // for it.
        session = session.beginAnnouncement(at(3.4))
        assertEquals(State.ANNOUNCING, session.state)
        assertEquals(3.0, session.elapsed(at(3.4)))
        assertEquals(3.0, session.elapsed(at(9)), message = "Frozen while the cue is spoken")
        assertTrue(session.isAtPhaseStart(at(9)))
        assertEquals(Kind.HOLD, session.phase(at(9))?.kind)

        session = session.finishAnnouncement(at(5))
        assertEquals(State.RUNNING, session.state)
        assertEquals(5.0, session.elapsed(at(7)), message = "The full 5 s hold starts now")
        assertFalse(session.isAtPhaseStart(at(7)))
    }

    @Test
    fun announcementOnlyFromRunning() {
        var session = session()

        session = session.pause(at(4))
        session = session.beginAnnouncement(at(4))
        assertEquals(State.PAUSED, session.state)
        session = session.finishAnnouncement(at(4))
        assertEquals(State.PAUSED, session.state)
    }

    @Test
    fun pauseDuringAnnouncementAndSkipWhileAnnouncing() {
        var session = session()

        session = session.beginAnnouncement(at(3.1))
        session = session.togglePause(at(4))
        assertEquals(State.PAUSED, session.state)
        assertEquals(3.0, session.elapsed(at(10)))
        session = session.togglePause(at(10))
        assertEquals(State.RUNNING, session.state)
        assertTrue(session.isAtPhaseStart(at(10)), "Nothing of the hold has run")

        session = session.beginAnnouncement(at(10))
        session = session.skip(at(12))
        assertEquals(State.ANNOUNCING, session.state, "Still the driver's turn to speak")
        assertEquals(
            8.0, session.elapsed(at(20)), message = "At the next phase's start, frozen",
        )
        assertEquals(Kind.REST_BETWEEN_REPS, session.phase(at(20))?.kind)

        session = session.stop(at(20))
        assertEquals(State.STOPPED, session.state)
    }

    @Test
    fun stopIsTerminal() {
        var session = session()

        session = session.stop(at(4))
        assertEquals(State.STOPPED, session.state)
        assertEquals(4.0, session.elapsed(at(40)))
        session = session.resume(at(40))
        session = session.togglePause(at(40))
        session = session.skip(at(40))
        assertEquals(State.STOPPED, session.state)
        assertNull(session.completedIfFinished(at(400)))
    }
}
