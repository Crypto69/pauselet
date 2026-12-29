package com.pauselet.pauselet.coach

import com.pauselet.core.ExercisePhase
import com.pauselet.core.ExerciseSession.State
import com.pauselet.pauselet.delivery.SoundRoute
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The coach *driver*: the platform layer around the shared `ExerciseSession`,
 * whose own behaviour the core's tests pin. These cover what the driver adds:
 * which exercise is suggested, what the rows report, what is spoken and when,
 * and the two rules that matter medically (a cue is never spoken twice, and a
 * hold never completes while the app is in the background).
 */
class ExerciseCoachTests {
    private val chinTucks = coachExercise()
    private val walk = coachExercise("Walk", sets = 1, reps = 1, hold = 0)
    private val first = coachSingleRep("First")
    private val second = coachSingleRep("Second")
    private val third = coachSingleRep("Third")

    // MARK: - Suggestion

    @Test
    fun `suggests the first exercise whatever its hold`() {
        val state = CoachFixture(walk, chinTucks).state

        assertEquals(walk.id, state.suggestedId)
        assertTrue(state.canStartAll)
        assertEquals(listOf(walk.id, chinTucks.id), state.remainingIds)
    }

    @Test
    fun `cancelling moves the suggestion on`() = with(CoachFixture(first, second)) {
        coach.cancel(first.id)

        assertEquals(second.id, state.suggestedId)
        assertEquals(ExerciseRowState.Cancelled, row(first))
        assertEquals(ExerciseRowState.Suggested, row(second))
    }

    @Test
    fun `starting a cancelled exercise takes it back`() = with(CoachFixture(chinTucks)) {
        coach.cancel(chinTucks.id)
        coach.start(chinTucks.id)

        assertFalse(chinTucks.id in state.cancelled)
        assertEquals(chinTucks.id, state.activeExerciseId)
    }

    @Test
    fun `start suggested starts the first one left`() = with(CoachFixture(first, second)) {
        coach.cancel(first.id)
        coach.startSuggested()

        assertEquals(second.id, state.activeExerciseId)
        assertEquals(ExerciseRowState.Active("Get ready · Get ready"), row(second))
    }

    // MARK: - Row state

    @Test
    fun `an exercise without a hold is coached rep by rep`() = with(CoachFixture(walk)) {
        assertEquals(ExerciseRowState.Suggested, row(walk))
        assertFalse(state.canStartAll, "One exercise: Start All would just be Start")

        coach.start(walk.id)
        advance(4) // Past the lead-in, into the first paced rep.

        assertEquals(ExerciseRowState.Active("Set 1 · Rep 1 · Go"), row(walk))
    }

    @Test
    fun `the active row names the set, rep and phase`() = with(CoachFixture(chinTucks)) {
        coach.start(chinTucks.id)
        advance(4)

        assertEquals(chinTucks.id, state.activeExerciseId)
        assertEquals(ExerciseRowState.Active("Set 1 · Rep 1 · Hold"), row(chinTucks))
    }

    @Test
    fun `a paused row says so`() = with(CoachFixture(chinTucks)) {
        coach.start(chinTucks.id)
        letPass(4)
        coach.togglePause()

        assertEquals(ExerciseRowState.Active("Paused · Set 1 · Rep 1 · Hold"), row(chinTucks))
    }

    @Test
    fun `an exercise further down the list is idle`() = with(CoachFixture(first, second)) {
        assertEquals(ExerciseRowState.Idle, row(second))
    }

    // MARK: - Speech

    @Test
    fun `get ready is announced immediately on start`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)

            assertEquals(listOf("Chin tucks. Get ready."), speech.spoken)
        }

    /** So a five-second hold is not five seconds minus the sentence. */
    @Test
    fun `the clock is frozen while the cue is spoken`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)
            assertEquals(State.ANNOUNCING, sessionState)

            advance(2)
            assertEquals(0.0, elapsed)

            speech.finishSpeaking()
            assertEquals(State.RUNNING, sessionState)

            advance(1)
            assertEquals(1.0, elapsed)
        }

    /** One line, not the backlog of every cue the stall skipped over. */
    @Test
    fun `a clock jump speaks only the newest cue`() {
        // A ten-second hold has "Three. Two. One." inside it.
        val exercise = coachSingleRep("Chin tucks", hold = 10)
        with(CoachFixture(exercise, hasVoice = true)) {
            coach.start(exercise.id)
            speech.finishSpeaking()
            advance(3)
            speech.finishSpeaking()
            val before = speech.spoken.toList()

            advance(9)

            assertEquals(before + "One.", speech.spoken)
        }
    }

    @Test
    fun `no cue is spoken twice across a whole exercise`() {
        val exercise = coachSingleRep("Chin tucks", hold = 10)
        with(CoachFixture(exercise, hasVoice = true)) {
            coach.start(exercise.id)
            repeat(20) {
                speech.finishSpeaking()
                advance(1)
            }

            assertEquals(
                listOf(
                    "Chin tucks. Get ready.", "Set 1, rep 1. Hold for 10 seconds.",
                    "Three.", "Two.", "One.", "Exercise complete.",
                ),
                speech.spoken,
            )
        }
    }

    /** A phone with no usable voice must not leave anyone at "Get ready". */
    @Test
    fun `the clock runs after eight seconds if the voice never reports back`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)

            advance(7)
            assertEquals(State.ANNOUNCING, sessionState)
            advance(1)
            assertEquals(State.RUNNING, sessionState)
            assertEquals(0.0, elapsed)
        }

    @Test
    fun `resuming says a cue the pause cut short again`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)
            coach.togglePause()
            assertEquals(State.PAUSED, sessionState)

            coach.togglePause()

            assertEquals(State.ANNOUNCING, sessionState)
            assertEquals(List(2) { "Chin tucks. Get ready." }, speech.spoken)
        }

    /** The repeated cue is for an equal phase, so only its number tells them apart. */
    @Test
    fun `a late report for a cut-off cue does not release its repeat`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)
            coach.togglePause()
            coach.togglePause()

            speech.finishLate(0)
            assertEquals(State.ANNOUNCING, sessionState)

            speech.finishLate(1)
            assertEquals(State.RUNNING, sessionState)
        }

    @Test
    fun `resuming inside a phase does not repeat its cue`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)
            speech.finishSpeaking()
            advance(1)
            coach.togglePause()
            coach.togglePause()

            assertEquals(State.RUNNING, sessionState)
            assertEquals(1, speech.spoken.size)
        }

    @Test
    fun `stop silences the voice and clears the session`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)
            val stopsBefore = speech.stopCount
            coach.stop()

            assertNull(state.session)
            assertNull(state.activeExerciseId)
            assertTrue(speech.stopCount > stopsBefore)
            // Abandoning is neither doing nor refusing it.
            assertEquals(ExerciseRowState.Suggested, row(chinTucks))
        }

    // MARK: - Skip

    @Test
    fun `skip cuts the cue off and announces the next phase`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)
            coach.skip()

            assertEquals("Set 1, rep 1. Hold for 5 seconds.", speech.spoken.last())
            assertEquals(State.ANNOUNCING, sessionState)
            assertEquals(3.0, elapsed)
        }

    @Test
    fun `skipping the last phase finishes the exercise`() = with(CoachFixture(first)) {
        coach.start(first.id)
        repeat(2) { coach.skip() }

        assertEquals(State.COMPLETED, sessionState)
        assertEquals(ExerciseRowState.Completed, row(first))
    }

    // MARK: - Backgrounding

    /** Asserted on the clock, not just the state: this keeps a coached rep honest. */
    @Test
    fun `leaving the foreground pauses a running hold`() {
        val exercise = coachExercise(hold = 30)
        with(CoachFixture(exercise, hasVoice = true)) {
            coach.start(exercise.id)
            speech.finishSpeaking()
            letPass(2)

            coach.sceneDidLeave()
            assertEquals(State.PAUSED, sessionState)

            advance(600) // Ten minutes in a pocket.
            assertEquals(2.0, elapsed)
            assertEquals(State.PAUSED, sessionState)
        }
    }

    @Test
    fun `leaving the foreground leaves a paused session alone`() = with(CoachFixture(chinTucks)) {
        coach.start(chinTucks.id)
        letPass(1)
        coach.togglePause()
        letPass(5)

        coach.sceneDidLeave()

        assertEquals(State.PAUSED, sessionState)
        assertEquals(1.0, elapsed)
    }

    @Test
    fun `leaving the foreground is harmless with no session`() = with(CoachFixture(chinTucks)) {
        coach.sceneDidLeave()

        assertNull(state.session)
    }

    @Test
    fun `leaving mid-cue pauses, and only a resume says it again`() =
        with(CoachFixture(chinTucks, hasVoice = true)) {
            coach.start(chinTucks.id)
            coach.sceneDidLeave()

            advance(60)
            assertEquals(State.PAUSED, sessionState)
            assertEquals(1, speech.spoken.size)

            coach.togglePause()
            assertEquals(State.ANNOUNCING, sessionState)
            assertEquals(2, speech.spoken.size)
        }

    // MARK: - Completion

    @Test
    fun `finishing the timeline marks the exercise done`() = with(CoachFixture(first)) {
        coach.start(first.id)
        advance(10)

        assertNull(state.activeExerciseId)
        assertEquals(ExerciseRowState.Completed, row(first))
        assertNull(state.suggestedId)
    }

    @Test
    fun `cancelling the active exercise on its own ends the session`() =
        with(CoachFixture(chinTucks)) {
            coach.start(chinTucks.id)
            coach.cancel(chinTucks.id)

            assertEquals(setOf(chinTucks.id), state.cancelled)
            assertEquals(emptySet(), state.completed)
            assertNull(state.session)
        }

    // MARK: - Start All

    @Test
    fun `start all runs the remaining exercises in order`() {
        val done = coachSingleRep("Done already", hold = 1)
        with(CoachFixture(done, first, walk, restBetweenExercises = 10)) {
            coach.start(done.id)
            advance(10)
            assertEquals(ExerciseRowState.Completed, row(done))

            coach.startAll()
            assertEquals(listOf(first.id, walk.id), queue)
            assertEquals(ExerciseRowState.Active("Get ready · Get ready"), row(first))

            advance(8) // The last hold has ended; the rest begins.
            assertEquals(ExerciseRowState.Completed, row(first))
            assertEquals(walk.id, state.activeExerciseId, "The rest belongs to the next one")
            assertEquals(ExerciseRowState.Active("Up next · Rest"), row(walk))

            advance(10 + 6)
            assertEquals(ExerciseRowState.Completed, row(walk))
            assertEquals(State.COMPLETED, sessionState)
            assertNull(state.activeExerciseId)
            assertFalse(state.canStartAll)
        }
    }

    @Test
    fun `start all skips cancelled exercises`() = with(CoachFixture(first, second, third)) {
        coach.cancel(second.id)
        coach.startAll()

        assertEquals(listOf(first.id, third.id), queue)
    }

    @Test
    fun `cancelling the active exercise in a run moves on`() =
        with(CoachFixture(first, second, restBetweenExercises = 10)) {
            coach.startAll()
            advance(4)
            assertEquals(first.id, state.activeExerciseId)

            coach.cancel(first.id)

            assertEquals(ExerciseRowState.Cancelled, row(first))
            assertEquals(emptySet(), state.completed, "Jumping past its end is not finishing it")
            assertEquals(second.id, state.activeExerciseId)
            // Past the rest, straight to the next lead-in.
            assertEquals(ExercisePhase.Kind.GET_READY, state.phase?.kind)
            assertEquals(State.RUNNING, sessionState)
        }

    @Test
    fun `cancelling the last exercise in a run finishes it`() = with(CoachFixture(first, second)) {
        coach.startAll()
        advance(8) // First done, into the second's lead-in.
        assertEquals(second.id, state.activeExerciseId)

        coach.cancel(second.id)

        assertEquals(State.COMPLETED, sessionState)
        assertEquals(setOf(first.id), state.completed)
        assertEquals(setOf(second.id), state.cancelled)
    }

    /** The hand-over names the exercise that actually finished before the next. */
    @Test
    fun `cancelling a queued exercise takes it out of the run`() =
        with(CoachFixture(first, second, third, hasVoice = true)) {
            coach.startAll()
            speech.finishSpeaking()
            advance(1)
            coach.cancel(second.id)

            assertEquals(listOf(first.id, third.id), queue)
            assertEquals(1.0, elapsed, "The cursor stays put")
            assertEquals(State.RUNNING, sessionState)
            assertEquals(ExerciseRowState.Cancelled, row(second))

            advance(2)
            speech.finishSpeaking()
            advance(5) // The hold is over: into the next lead-in.

            assertEquals("First complete. Third. Get ready.", speech.spoken.last())
            assertEquals(third.id, state.activeExerciseId)
            assertEquals(ExerciseRowState.Cancelled, row(second))
            assertTrue(speech.spoken.none { "Second" in it }, "Never mentioned")
        }

    @Test
    fun `cancelling a queued exercise mid-cue lets the cue finish`() =
        with(CoachFixture(first, second, hasVoice = true)) {
            coach.startAll()
            coach.cancel(second.id)
            assertEquals(State.ANNOUNCING, sessionState)

            speech.finishSpeaking()

            assertEquals(State.RUNNING, sessionState)
            assertEquals(listOf("First. Get ready."), speech.spoken)
        }

    @Test
    fun `cancelling the active exercise skips an already cancelled one`() =
        with(CoachFixture(first, second, third, restBetweenExercises = 10, hasVoice = true)) {
            coach.startAll()
            speech.finishSpeaking()
            advance(1)
            coach.cancel(second.id)
            coach.cancel(first.id)

            assertEquals(third.id, state.activeExerciseId)
            assertEquals(listOf(third.id), queue)
            // No sign-off for a cancelled exercise.
            assertEquals("Third. Get ready.", speech.spoken.last())
            assertEquals(ExerciseRowState.Cancelled, row(first))
            assertEquals(ExerciseRowState.Cancelled, row(second))
        }

    @Test
    fun `cancelling a queued exercise while paused stays paused`() =
        with(CoachFixture(first, second)) {
            coach.startAll()
            advance(2)
            coach.togglePause()
            letPass(5)
            coach.cancel(second.id)

            assertEquals(State.PAUSED, sessionState)
            assertEquals(2.0, elapsed)
            assertEquals(listOf(first.id), queue)

            coach.togglePause()
            assertEquals(State.RUNNING, sessionState)
            assertEquals(first.id, state.activeExerciseId)
        }

    @Test
    fun `cancelling the active exercise while paused hands over in silence`() =
        with(CoachFixture(first, second, hasVoice = true)) {
            coach.startAll()
            speech.finishSpeaking()
            advance(1)
            coach.togglePause()
            coach.cancel(first.id)

            assertEquals(State.PAUSED, sessionState)
            assertEquals(second.id, state.activeExerciseId)
            assertEquals(listOf("First. Get ready."), speech.spoken)

            coach.togglePause()
            assertEquals("Second. Get ready.", speech.spoken.last())
        }

    /** The last tick may be 200 ms old in the app. */
    @Test
    fun `cancel judges the active exercise by the clock`() = with(CoachFixture(first, second)) {
        coach.startAll()
        letPass(8) // Into the second's lead-in, with no tick since.
        coach.cancel(second.id)

        assertEquals(State.COMPLETED, sessionState, "The second was the last; the run is over")
        assertEquals(setOf(first.id), state.completed)
        assertEquals(ExerciseRowState.Cancelled, row(second))
    }

    @Test
    fun `the run speaks the handover between exercises`() =
        with(CoachFixture(first, second, restBetweenExercises = 10, hasVoice = true)) {
            coach.startAll()
            speech.finishSpeaking()
            advance(3)
            speech.finishSpeaking()
            advance(5) // Into the rest between exercises.

            assertEquals(
                "First complete. Rest for 10 seconds. Next, Second.", speech.spoken.last(),
            )
            assertEquals(State.ANNOUNCING, sessionState)
        }

    // MARK: - No voice

    @Test
    fun `without a voice the phases run without announcing`() = with(CoachFixture(chinTucks)) {
        coach.start(chinTucks.id)

        assertEquals(State.RUNNING, sessionState)
        advance(2)
        assertEquals(2.0, elapsed)
    }

    // MARK: - Chimes

    @Test
    fun `phases chime, and finishing an exercise has its own sound`() =
        with(CoachFixture(first, soundEnabled = true)) {
            coach.start(first.id)
            assertEquals(emptyList(), played, "Nothing has ended yet")

            advance(3)
            assertEquals(listOf("Chime" to SoundRoute.COACH), played)

            advance(1)
            assertEquals(1, played.size, "Only at a boundary")

            advance(4)
            assertEquals(
                listOf("Chime" to SoundRoute.COACH, "Glass" to SoundRoute.COACH), played,
            )
        }

    /** The boundary is a phase's end too, and must not play both. */
    @Test
    fun `the end of an exercise mid-run plays one sound`() =
        with(CoachFixture(first, second, restBetweenExercises = 10, soundEnabled = true)) {
            coach.startAll()
            advance(3)
            advance(5)

            assertEquals(listOf("Chime", "Glass"), played.map { it.first })
        }

    @Test
    fun `nothing chimes with sounds off`() = with(CoachFixture(first)) {
        coach.start(first.id)
        advance(3)
        advance(5)

        assertEquals(ExerciseRowState.Completed, row(first))
        assertEquals(emptyList(), played)
    }
}
