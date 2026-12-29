package com.pauselet.pauselet.coach

import com.pauselet.core.Exercise
import com.pauselet.core.ExerciseSession
import com.pauselet.core.Settings
import com.pauselet.pauselet.delivery.SoundRoute
import java.time.Instant
import java.util.UUID

/**
 * Records what it was asked to say, and only reports a line finished when the
 * test says so: the coach's announcement gate is the thing under test, and a
 * real synthesizer would make it a race.
 */
class CoachStubSpeech : SpeechCoaching {
    val spoken = mutableListOf<String>()
    var stopCount = 0
        private set
    private val callbacks = mutableListOf<(() -> Unit)?>()
    private var isSpeaking = false

    override fun speak(text: String, onFinish: (() -> Unit)?) {
        spoken += text
        callbacks += onFinish
        isSpeaking = true
    }

    override fun stop() {
        stopCount += 1
        isSpeaking = false
    }

    /** Reports the line in flight as fully said. */
    fun finishSpeaking() {
        if (!isSpeaking) return
        isSpeaking = false
        callbacks.last()?.invoke()
    }

    /** A report for line [index] that was already on its way when it was cut off. */
    fun finishLate(index: Int) = callbacks[index]?.invoke()
}

/** A coach on a clock the test moves by hand, so a hold takes no time. */
class CoachFixture(
    vararg exercises: Exercise,
    restBetweenExercises: Int = 0,
    hasVoice: Boolean = false,
    soundEnabled: Boolean = false,
) {
    var now: Instant = Instant.ofEpochSecond(1_000_000)
        private set
    val speech = CoachStubSpeech()
    val played = mutableListOf<Pair<String, SoundRoute>>()
    val coach = ExerciseCoach(
        exercises = exercises.toList(),
        restBetweenExercisesSeconds = restBetweenExercises,
        settings = Settings(soundEnabled = soundEnabled),
        speech = speech.takeIf { hasVoice },
        play = { sound, route -> played += sound to route },
        clock = { now },
    )

    val state: ExerciseCoach.State get() = coach.state.value
    val sessionState: ExerciseSession.State? get() = state.session?.state
    val elapsed: Double? get() = state.session?.elapsed(now)
    val queue: List<UUID>? get() = state.session?.timeline?.entries?.map { it.id }

    fun row(exercise: Exercise): ExerciseRowState = state.rowState(exercise.id)

    /** Time passing with no tick to notice it. */
    fun letPass(seconds: Long) {
        now = now.plusSeconds(seconds)
    }

    fun advance(seconds: Long) {
        letPass(seconds)
        coach.tick()
    }
}

fun coachExercise(
    name: String = "Chin tucks", sets: Int = 2, reps: Int = 2, hold: Int = 5,
): Exercise = Exercise(name = name, sets = sets, reps = reps, holdSeconds = hold)

/** One rep: a 3 s lead-in, then [hold] seconds. */
fun coachSingleRep(name: String, hold: Int = 5): Exercise =
    coachExercise(name, sets = 1, reps = 1, hold = hold)
