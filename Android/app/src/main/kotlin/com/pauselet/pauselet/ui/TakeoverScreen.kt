package com.pauselet.pauselet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pauselet.core.Exercise
import com.pauselet.core.ExerciseSession
import com.pauselet.core.ExerciseTimeline
import com.pauselet.core.Priority
import com.pauselet.core.Takeover
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.R
import com.pauselet.pauselet.TakeoverAction
import com.pauselet.pauselet.TakeoverSession
import com.pauselet.pauselet.coach.ExerciseCoach
import com.pauselet.pauselet.coach.ExerciseRowState
import kotlin.math.ceil

/** The takeover's own palette, the same in light and dark mode. */
private object Night {
    val top = Color(0xFF0A171C)
    val bottom = Color(0xFF050D12)
    val icon = Color(0xFF9EE3D9)
    val button = Color(0xFF8CE0D1)
    val onButton = Color(0xFF081F21)

    /** Progress: finished rows, the active row and both rings. */
    val done = Color(0xFF6BD9C7)
    val quiet = Color.White.copy(alpha = 0.62f)
}

private val contentLimit = 560.dp

/** "5:00". */
fun clockText(seconds: Int): String =
    "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

/** "2 of 5 done", plus the skipped tally once there is one. */
fun progressCaption(state: ExerciseCoach.State, total: Int): String {
    val done = "${state.completed.size} of $total done"
    return if (state.cancelled.isEmpty()) done else "$done · ${state.cancelled.size} skipped"
}

/**
 * What the held buttons are waiting for, or what a preview would hold.
 * Android cannot stop Home and does not try: leaving keeps the reminder as a
 * notification, and this says so.
 */
fun lockHint(session: TakeoverSession, remaining: Int): String? {
    val real = Takeover.dismissal(session.reminder)
    return when {
        session.isPreview && real != TakeoverDismissal.ANYTIME ->
            "Preview: would be ${if (real == TakeoverDismissal.LOCKED) "locked" else "Done-locked"} " +
                "for ${clockText(session.totalSeconds)}."
        Takeover.canFinish(session.lock, remaining) -> null
        session.lock == TakeoverDismissal.LOCKED ->
            "Unlocks when the timer ends. Leaving keeps it as a notification."
        else -> "Done unlocks when the timer ends."
    }
}

/**
 * The full screen for a Critical reminder.
 *
 * It interrupts someone who is concentrating, or wakes them, so it is calm
 * rather than alarming: dark, soft and unhurried. A countdown turns "stop
 * working" into a concrete, finite thing to do. An exercise reminder lists its
 * exercises, each with Start and Cancel, and the answer stays pinned beneath
 * however long the list is.
 */
@Composable
fun TakeoverScreen(
    session: TakeoverSession,
    isRinging: Boolean,
    onSilence: () -> Unit,
    onAnswer: (TakeoverAction) -> Unit,
) {
    val reminder = session.reminder
    val coach = session.coach
    val coachState by coach.state.collectAsStateWithLifecycle()
    val remaining by session.remaining.collectAsStateWithLifecycle()
    var hasAppeared by remember { mutableStateOf(false) }
    LaunchedEffect(session.id) { hasAppeared = true }
    val appearance by animateFloatAsState(
        if (hasAppeared) 1f else 0f, tween(450, easing = FastOutSlowInEasing), label = "appear",
    )
    // A switch or a screen reader presses buttons without touching the glass,
    // so every one of them ends the ringing too.
    fun act(action: () -> Unit) {
        onSilence()
        action()
    }

    // Only an answer closes it, except a preview, which nobody owes one.
    BackHandler { if (session.isPreview) onAnswer(TakeoverAction.SNOOZE) }

    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Night.top, Night.bottom)))
            .testTag("takeover"),
    ) {
        Column(
            Modifier.fillMaxSize().alpha(appearance),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .statusBarsPadding().scale(0.97f + 0.03f * appearance)
                    .padding(top = 40.dp, bottom = 24.dp, start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                Symbol(reminder.symbolName, Modifier.size(72.dp), tint = Night.icon)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        reminder.title, Modifier.semantics { heading() },
                        color = Color.White, fontSize = 34.sp, lineHeight = 40.sp,
                        fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    )
                    if (reminder.message.isNotEmpty()) {
                        Text(
                            reminder.message, color = Color.White.copy(alpha = 0.76f),
                            fontSize = 18.sp, lineHeight = 26.sp, textAlign = TextAlign.Center,
                        )
                    }
                }
                val run = coachState.session
                if (run != null) {
                    CoachPanel(coachState, run, coach, ::act)
                } else if (coachState.suggestedId != null) {
                    Row(
                        Modifier.widthIn(max = if (coachState.canStartAll) 320.dp else 200.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TakeoverButton(
                            "Start", { act(coach::startSuggested) },
                            Modifier.weight(1f).testTag("takeoverCoachStart"),
                        )
                        if (coachState.canStartAll) {
                            TakeoverButton(
                                "Start All", { act(coach::startAll) },
                                Modifier.weight(1f).testTag("takeoverCoachStartAll"),
                                isPrimary = false,
                            )
                        }
                    }
                }
                if (coach.exercises.isNotEmpty()) {
                    ExerciseList(coach.exercises, coachState, coach, ::act)
                }
                // Hidden behind a running coach, so the eye has one place to
                // look; it keeps counting and comes back.
                if (session.hasCountdown && run == null) {
                    Countdown(remaining, session.totalSeconds)
                }
            }
            Answers(session, remaining, isRinging, onSilence) { act { onAnswer(it) } }
        }
        CriticalGlow()
    }
}

/** Pinned under the content, so a long list never scrolls Done out of reach. */
@Composable
private fun Answers(
    session: TakeoverSession,
    remaining: Int,
    isRinging: Boolean,
    onSilence: () -> Unit,
    onAnswer: (TakeoverAction) -> Unit,
) = Column(
    Modifier.widthIn(max = contentLimit).fillMaxWidth().navigationBarsPadding()
        .padding(start = 36.dp, end = 36.dp, top = 14.dp, bottom = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    if (isRinging) {
        TakeoverButton(
            "Stop the sound", onSilence, Modifier.fillMaxWidth().testTag("takeoverSilence"),
            isPrimary = false, icon = R.drawable.ic_volume_off,
        )
    }
    val canFinish = Takeover.canFinish(session.lock, remaining)
    val canSnooze = Takeover.canSnooze(session.lock, remaining)
    TakeoverButton(
        if (remaining > 0) "Finish Early" else "Done", { onAnswer(TakeoverAction.COMPLETE) },
        Modifier.fillMaxWidth().testTag("takeoverDone"), isEnabled = canFinish,
        icon = R.drawable.ic_lock_fill.takeIf { !canFinish },
    )
    TakeoverButton(
        "Snooze", { onAnswer(TakeoverAction.SNOOZE) },
        Modifier.fillMaxWidth().testTag("takeoverSnooze"), isPrimary = false,
        isEnabled = canSnooze, icon = R.drawable.ic_lock_fill.takeIf { !canSnooze },
    )
    lockHint(session, remaining)?.let {
        Text(
            it, Modifier.testTag("takeoverLockHint"), color = Night.quiet,
            fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TakeoverButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPrimary: Boolean = true,
    isEnabled: Boolean = true,
    icon: Int? = null,
) = Button(
    onClick = onClick,
    // Dimmed, not hidden: it says what will come back.
    modifier = modifier.heightIn(min = 54.dp).alpha(if (isEnabled) 1f else 0.5f),
    enabled = isEnabled,
    shape = RoundedCornerShape(14.dp),
    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    border = if (isPrimary) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
    colors = nightColors(isPrimary),
) {
    if (icon != null) Glyph(icon, Modifier.padding(end = 6.dp).size(18.dp))
    Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
}

/** The small Start, Cancel, Pause, Skip and Stop buttons. */
@Composable
private fun Pill(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, isFilled: Boolean = false,
) = Button(
    onClick = onClick,
    modifier = modifier.heightIn(min = 48.dp),
    contentPadding = PaddingValues(horizontal = 12.dp),
    border = if (isFilled) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
    colors = nightColors(isFilled),
) { Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }

@Composable
private fun nightColors(isPrimary: Boolean) = ButtonDefaults.buttonColors(
    containerColor = if (isPrimary) Night.button else Color.White.copy(alpha = 0.13f),
    contentColor = if (isPrimary) Night.onButton else Color.White,
    disabledContainerColor = if (isPrimary) Night.button else Color.White.copy(alpha = 0.13f),
    disabledContentColor = if (isPrimary) Night.onButton else Color.White,
)

/** A ring that fills as time passes, with [content] in the middle. */
@Composable
private fun Ring(
    progress: Float,
    description: String,
    modifier: Modifier = Modifier,
    animationMillis: Int = 200,
    content: @Composable () -> Unit,
) {
    val shown by animateFloatAsState(
        progress.coerceIn(0f, 1f), tween(animationMillis, easing = LinearEasing), label = "ring",
    )
    // Grows with the text inside it, up to a point, so large type still fits.
    val size = 168.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    Box(
        modifier.size(size).clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(4.dp)) {
            val stroke = Stroke(8.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(Color.White.copy(alpha = 0.12f), style = stroke)
            drawArc(Night.done, -90f, 360f * shown, useCenter = false, style = stroke)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}

/** Digits of one width, so a countdown does not wobble. */
private val digits = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium)

@Composable
private fun Countdown(remaining: Int, total: Int) = Ring(
    progress = 1f - remaining.toFloat() / total,
    description = if (remaining > 0) "${clockText(remaining)} remaining" else "Activity complete",
    modifier = Modifier.testTag("takeoverCountdown"),
    animationMillis = 1_000,
) {
    Text(clockText(remaining), color = Color.White, fontSize = 40.sp, style = digits)
    Text(if (remaining > 0) "remaining" else "complete", color = Night.quiet, fontSize = 13.sp)
}

/**
 * The running session: a ring counting down the current hold or rest, which
 * set and rep it is, and the controls.
 */
@Composable
private fun CoachPanel(
    state: ExerciseCoach.State,
    session: ExerciseSession,
    coach: ExerciseCoach,
    act: (() -> Unit) -> Unit,
) {
    val phase = state.phase
    val isPaused = session.state == ExerciseSession.State.PAUSED
    val isComplete = session.state == ExerciseSession.State.COMPLETED
    val position = session.position(state.now) as? ExerciseSession.Position.InPhase
    val seconds = position?.let { ceil(it.remaining).toInt() } ?: 0
    val title = if (isComplete) session.timeline.completionTitle else phase?.title.orEmpty()
    val spoken = if (isComplete) {
        title
    } else {
        val where = phase?.let { "${it.title}, ${it.label}" }.orEmpty()
        val time = "${ExerciseTimeline.seconds(seconds)} remaining"
        if (isPaused) "Paused. $where, $time" else "$where, $time"
    }
    Column(
        Modifier.widthIn(max = contentLimit).fillMaxWidth()
            .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(18.dp))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Ring(
            (position?.progress ?: 1.0).toFloat(), spoken,
            Modifier.alpha(if (isPaused) 0.55f else 1f).testTag("coachRing"),
        ) {
            if (isComplete) {
                Glyph(R.drawable.ic_check, Modifier.size(48.dp), tint = Night.done)
            } else {
                Text("$seconds", color = Color.White, fontSize = 46.sp, style = digits)
            }
            Text(
                when {
                    isComplete -> "done"
                    isPaused -> "paused"
                    else -> phase?.label?.lowercase().orEmpty()
                },
                color = Night.quiet, fontSize = 13.sp,
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                title, color = Color.White, fontSize = 24.sp, lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            )
            Text(
                phase?.exerciseName ?: session.timeline.entries.lastOrNull()?.name.orEmpty(),
                color = Night.quiet, fontSize = 15.sp, textAlign = TextAlign.Center,
            )
        }
        Row(
            Modifier.widthIn(max = 340.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) { CoachControls(state, isPaused, isComplete, coach, act) }
    }
}

@Composable
private fun RowScope.CoachControls(
    state: ExerciseCoach.State, isPaused: Boolean, isComplete: Boolean, coach: ExerciseCoach,
    act: (() -> Unit) -> Unit,
) {
    if (isComplete) {
        if (state.suggestedId != null) {
            Pill(
                "Start Next", { act(coach::startSuggested) },
                Modifier.weight(1f).testTag("coachStartNext"), isFilled = true,
            )
        }
        if (state.canStartAll) {
            Pill(
                "Start All", { act(coach::startAll) }, Modifier.weight(1f).testTag("coachStartAll"),
            )
        }
    } else {
        Pill(
            if (isPaused) "Resume" else "Pause", { act(coach::togglePause) },
            Modifier.weight(1.2f).testTag("coachPause"), isFilled = isPaused,
        )
        Pill("Skip", { act(coach::skip) }, Modifier.weight(1f).testTag("coachSkip"))
        Pill("Stop", { act(coach::stop) }, Modifier.weight(1f).testTag("coachStop"))
    }
}

@Composable
private fun ExerciseList(
    exercises: List<Exercise>,
    state: ExerciseCoach.State,
    coach: ExerciseCoach,
    act: (() -> Unit) -> Unit,
) = Column(
    Modifier.widthIn(max = contentLimit).fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp),
) {
    Text(
        progressCaption(state, exercises.size), Modifier.fillMaxWidth(),
        color = Night.quiet, fontSize = 13.sp, textAlign = TextAlign.Center,
    )
    exercises.forEachIndexed { index, exercise ->
        ExerciseRow(
            exercise, state.rowState(exercise.id),
            onStart = { act { coach.start(exercise.id) } },
            onCancel = { act { coach.cancel(exercise.id) } },
            modifier = Modifier.testTag("takeoverExercise-$index"),
        )
    }
}

/**
 * One exercise: its name with "3 × 10" and instructions, and Start and Cancel.
 * Finished and cancelled rows dim rather than hide, so what has happened stays
 * legible.
 */
@Composable
private fun ExerciseRow(
    exercise: Exercise,
    state: ExerciseRowState,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActive = state is ExerciseRowState.Active
    val isDimmed = state == ExerciseRowState.Completed || state == ExerciseRowState.Cancelled
    val shape = RoundedCornerShape(14.dp)
    val (glyph, tint) = when (state) {
        ExerciseRowState.Completed -> R.drawable.ic_check_circle_fill to Night.done
        ExerciseRowState.Cancelled -> R.drawable.ic_cancel to Night.quiet
        is ExerciseRowState.Active -> R.drawable.ic_timer to Night.done
        else -> R.drawable.ic_play_circle to Night.quiet
    }
    Column(
        modifier.fillMaxWidth()
            .background(
                if (isActive) {
                    Night.done.copy(alpha = 0.14f)
                } else {
                    Color.White.copy(alpha = if (isDimmed) 0.04f else 0.08f)
                },
                shape,
            )
            .border(1.dp, if (isActive) Night.done.copy(alpha = 0.6f) else Color.Transparent, shape)
            .alpha(if (isDimmed) 0.6f else 1f)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.semantics(mergeDescendants = true) {
                stateDescription = when (state) {
                    is ExerciseRowState.Active -> state.caption
                    ExerciseRowState.Cancelled -> "Cancelled"
                    ExerciseRowState.Completed -> "Done"
                    else -> "Not done"
                }
            },
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Glyph(glyph, Modifier.size(28.dp), tint = tint)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    exercise.name, color = Color.White, fontSize = 20.sp, lineHeight = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = TextDecoration.LineThrough
                        .takeIf { state == ExerciseRowState.Completed },
                )
                Text(
                    when (state) {
                        is ExerciseRowState.Active -> state.caption
                        ExerciseRowState.Cancelled -> "Cancelled"
                        else -> exercise.summary
                    },
                    color = if (isActive) Night.done else Night.quiet, fontSize = 15.sp,
                )
                if (exercise.instructions.isNotEmpty()) {
                    Text(
                        exercise.instructions, color = Night.quiet,
                        fontSize = 15.sp, lineHeight = 21.sp,
                    )
                }
            }
        }
        val showsStart = !isActive && state != ExerciseRowState.Completed
        val showsCancel = !isDimmed
        if (showsStart || showsCancel) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                Spacer(Modifier.weight(1f))
                if (showsStart) {
                    Pill(
                        "Start", onStart,
                        Modifier.semantics { contentDescription = "Start ${exercise.name}" },
                        isFilled = state == ExerciseRowState.Suggested,
                    )
                }
                if (showsCancel) {
                    Pill(
                        "Cancel", onCancel,
                        Modifier.semantics { contentDescription = "Cancel ${exercise.name}" },
                    )
                }
            }
        }
    }
}

/**
 * A soft red glow feathering in from every edge: the Critical tier's colour,
 * without an alarm-red backdrop. Still, so nothing moves at the edge of
 * vision.
 */
@Composable
private fun BoxScope.CriticalGlow(reach: Dp = 26.dp) = Box(
    Modifier.matchParentSize().drawWithCache {
        val band = reach.toPx()
        val red = Tint.of(Priority.CRITICAL).copy(alpha = 0.30f)
        val clear = red.copy(alpha = 0f)
        val top = Brush.verticalGradient(listOf(red, clear), 0f, band)
        val bottom = Brush.verticalGradient(listOf(clear, red), size.height - band, size.height)
        val left = Brush.horizontalGradient(listOf(red, clear), 0f, band)
        val right = Brush.horizontalGradient(listOf(clear, red), size.width - band, size.width)
        onDrawBehind {
            drawRect(top, size = Size(size.width, band))
            drawRect(bottom, Offset(0f, size.height - band), Size(size.width, band))
            drawRect(left, size = Size(band, size.height))
            drawRect(right, Offset(size.width - band, 0f), Size(band, size.height))
        }
    },
)
