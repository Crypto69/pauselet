package com.pauselet.pauselet

import com.pauselet.core.Reminder
import com.pauselet.core.Settings
import com.pauselet.core.Takeover
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.coach.ExerciseCoach
import com.pauselet.pauselet.coach.SpeechCoaching
import com.pauselet.pauselet.delivery.SoundRoute
import com.pauselet.pauselet.delivery.Sounds
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TakeoverAction { COMPLETE, SNOOZE }

/**
 * One Critical takeover while it is up: its countdown, its lock, its coach and
 * its automatic finish. Lives in the model rather than in the screen, so
 * turning the phone or resizing a window loses nothing.
 */
class TakeoverSession(
    val reminder: Reminder,
    val isPreview: Boolean,
    settings: Settings,
    speech: SpeechCoaching?,
    private val play: (sound: String, route: SoundRoute) -> Unit,
    private val clock: () -> Instant,
    private val onFinishedByItself: (TakeoverSession) -> Unit,
) {
    val id: UUID = UUID.randomUUID()

    /**
     * When the takeover went up. The countdown is this plus the activity's
     * length, judged by the clock, so the minutes spent with the phone locked
     * mid-tilt still count.
     */
    private val startedAt = clock()

    val totalSeconds: Int = reminder.activityDurationSeconds?.takeIf { it > 0 } ?: 0
    val hasCountdown: Boolean get() = totalSeconds > 0

    val coach = ExerciseCoach(
        exercises = reminder.exercises.orEmpty(),
        restBetweenExercisesSeconds = reminder.restBetweenExercisesSeconds ?: 0,
        settings = settings,
        speech = speech,
        play = play,
        clock = clock,
    )

    /** Whether the countdown chimes at zero. */
    private val playsChime = settings.playsSound(reminder)
    private var closesAt: Instant? = null

    private val _remaining = MutableStateFlow(remainingSeconds)
    val remaining: StateFlow<Int> = _remaining.asStateFlow()

    /** Seconds left on the countdown, 0 without one. */
    val remainingSeconds: Int
        get() {
            val elapsed = Duration.between(startedAt, clock()).toMillis().coerceAtLeast(0)
            val left = totalSeconds * 1000L - elapsed
            return if (left <= 0) 0 else ((left + 999) / 1000).toInt()
        }

    /** How firmly it holds the screen. A preview is never held. */
    val lock: TakeoverDismissal =
        if (isPreview) TakeoverDismissal.ANYTIME else Takeover.dismissal(reminder)

    /** Whether the lock lets [action] answer this takeover right now. */
    fun permits(action: TakeoverAction): Boolean = when (action) {
        TakeoverAction.COMPLETE -> Takeover.canFinish(lock, remainingSeconds)
        TakeoverAction.SNOOZE -> Takeover.canSnooze(lock, remainingSeconds)
    }

    /** Called five times a second while the takeover is on screen. */
    fun tick() {
        coach.tick()
        closesAt?.let {
            if (clock() >= it) {
                closesAt = null
                onFinishedByItself(this)
            }
            return
        }
        if (!hasCountdown || _remaining.value == 0) return
        _remaining.value = remainingSeconds
        if (_remaining.value > 0) return
        // The activity is finished; let the user hear that before it closes.
        if (playsChime) play(Sounds.COUNTDOWN_COMPLETE, SoundRoute.POLITE)
        // Hand the screen back as if Done had been tapped, unless the coach is
        // mid-hold: then the user finishes when the set does.
        if (Takeover.finishesAutomatically(reminder) &&
            coach.state.value.session?.isLive != true
        ) {
            closesAt = clock().plus(Takeover.autoFinishDelay)
        }
    }
}
