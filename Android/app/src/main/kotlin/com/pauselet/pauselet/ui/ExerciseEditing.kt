package com.pauselet.pauselet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pauselet.core.Exercise
import com.pauselet.pauselet.R

/** [this] with the item at [from] moved to [to]. */
fun <T> List<T>.moved(from: Int, to: Int): List<T> =
    if (from == to || from !in indices || to !in indices) {
        this
    } else {
        toMutableList().apply { add(to, removeAt(from)) }
    }

/**
 * The editor's list for an Exercise reminder: the exercises, the rest the
 * coach takes between them when it runs them all, and buttons to add another
 * or import a whole programme from pasted text.
 *
 * Rows are put in order with arrow buttons rather than by dragging: a drag is
 * the one gesture a switch, a head pointer or a shaking hand cannot make.
 */
@Composable
fun ExerciseListSection(
    exercises: List<Exercise>,
    restBetweenExercises: Int,
    onExercises: (List<Exercise>) -> Unit,
    onRest: (Int) -> Unit,
    onImport: () -> Unit,
) = Section("Exercises", footer = Exercise.summary(exercises) ?: "Add at least one exercise.") {
    exercises.forEachIndexed { index, exercise ->
        key(exercise.id) {
            ExerciseRowEditor(
                exercise,
                onChange = { changed ->
                    onExercises(exercises.map { if (it.id == changed.id) changed else it })
                },
                onRemove = { onExercises(exercises.filter { it.id != exercise.id }) },
                onMoveUp = { onExercises(exercises.moved(index, index - 1)) }
                    .takeIf { index > 0 },
                onMoveDown = { onExercises(exercises.moved(index, index + 1)) }
                    .takeIf { index < exercises.lastIndex },
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
    }
    if (exercises.size > 1) {
        StepperRow(
            "Rest between exercises (s)", restBetweenExercises, Exercise.restRange, onRest,
            Modifier.testTag("editorRestBetweenExercises"), step = 5, isTyped = true,
        )
        Caption(
            "Seconds between one exercise and the next when you Start All.",
            Modifier.padding(horizontal = 16.dp),
        )
    }
    ActionRow(
        "Add Exercise", R.drawable.ic_add_circle_fill,
        { onExercises(exercises + Exercise(name = "")) }, Modifier.testTag("editorAddExercise"),
    )
    ActionRow(
        "Import from Text…", R.drawable.ic_content_paste, onImport,
        Modifier.testTag("editorImportExercises"),
    )
}

/**
 * The fields for one exercise: name, instructions, sets, reps, and the hold
 * and rest times the coach runs it by. Also the preview rows of the import
 * screen, so a mis-read is corrected with the same controls.
 */
@Composable
fun ExerciseRowEditor(
    exercise: Exercise,
    onChange: (Exercise) -> Unit,
    onRemove: () -> Unit,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    val spoken = exercise.name.ifBlank { "exercise" }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                exercise.name, { onChange(exercise.copy(name = it)) },
                Modifier.weight(1f).testTag("exerciseName"),
                label = { Text("Exercise name") }, singleLine = true,
                keyboardOptions = sentences,
            )
            if (onMoveUp != null || onMoveDown != null) {
                IconButton(onClick = { onMoveUp?.invoke() }, enabled = onMoveUp != null) {
                    Glyph(R.drawable.ic_keyboard_arrow_up, description = "Move $spoken up")
                }
                IconButton(onClick = { onMoveDown?.invoke() }, enabled = onMoveDown != null) {
                    Glyph(R.drawable.ic_keyboard_arrow_down, description = "Move $spoken down")
                }
            }
            IconButton(onClick = onRemove) {
                Glyph(
                    R.drawable.ic_delete, tint = MaterialTheme.colorScheme.error,
                    description = "Remove $spoken",
                )
            }
        }
        OutlinedTextField(
            exercise.instructions, { onChange(exercise.copy(instructions = it)) },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text("Instructions") }, minLines = 1, maxLines = 4,
            keyboardOptions = sentences,
        )
        StepperRow("Sets", exercise.sets, Exercise.setsRange, {
            onChange(exercise.copy(sets = it))
        }, isTyped = true)
        StepperRow("Reps", exercise.reps, Exercise.repsRange, {
            onChange(exercise.copy(reps = it))
        }, isTyped = true)
        StepperRow("Hold (s)", exercise.holdSeconds, Exercise.holdRange, {
            onChange(exercise.copy(holdSeconds = it))
        }, isTyped = true)
        StepperRow(
            "Rest between reps (s)", exercise.restBetweenRepsSeconds, Exercise.restRange,
            { onChange(exercise.copy(restBetweenRepsSeconds = it)) }, isTyped = true,
        )
        StepperRow(
            "Rest between sets (s)", exercise.restBetweenSetsSeconds, Exercise.restRange,
            { onChange(exercise.copy(restBetweenSetsSeconds = it)) }, isTyped = true,
        )
        Caption(
            if (exercise.hasHold) {
                "Seconds per rep, between reps, and between sets."
            } else {
                "Seconds. With no hold, each rep is counted at a steady pace."
            },
            Modifier.padding(horizontal = 16.dp),
        )
    }
}
