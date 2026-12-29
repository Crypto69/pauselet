package com.pauselet.pauselet

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.pauselet.core.Exercise
import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.Schedule
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Pauselet is for people who may not be able to touch the screen precisely, or
 * see it: every control needs a name to be read out and room to be hit.
 */
class AccessibilityTests : DeviceTest() {
    private fun check(screen: String) {
        compose.waitForIdle()
        val controls = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue(controls.size > 2, "$screen has only ${controls.size} controls")
        val problems = controls
            .mapNotNull { node -> problem(node)?.let { "$screen: $it" } }
        assertEquals(emptyList(), problems)
    }

    private fun problem(node: SemanticsNode): String? {
        val config = node.config
        val label = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: config.getOrNull(SemanticsProperties.Text)?.joinToString()
            ?: config.getOrNull(SemanticsActions.OnClick)?.label
        val size = with(node.layoutInfo.density) {
            node.touchBoundsInRoot.run { minOf(width, height) }.toDp().value
        }
        return when {
            label.isNullOrBlank() -> "no label at ${node.boundsInRoot}"
            // Partly scrolled out of view, so its real size is not known here.
            node.boundsInRoot.height < node.size.height -> null
            size < 47.5f -> "\"$label\" is $size dp"
            else -> null
        }
    }

    @Test
    fun everydayScreens() {
        launch()
        waitForText("Next up")
        check("Reminders")
        for (tab in listOf("History", "Settings", "About")) {
            compose.onNode(hasText(tab) and hasClickAction()).performClick()
            check(tab)
        }
    }

    @Test
    fun editor() {
        launch()
        tap("addReminder")
        waitForTag("editorTitle")
        check("Editor, top")
        compose.onNodeWithText("Exercise").performClick()
        compose.onNodeWithTag("editorAddExercise").performScrollTo()
        check("Editor, exercises")
        compose.onNodeWithTag("editorWarning").performScrollTo()
        check("Editor, end")
    }

    @Test
    fun takeover() {
        val exercises = listOf(Exercise(name = "Chin tucks"), Exercise(name = "Wall slides"))
        launch()
        onMain {
            model.preview(
                Reminder(
                    title = "Neck", schedule = Schedule.Interval(60), priority = Priority.CRITICAL,
                    exercises = exercises, isSilent = true,
                ),
            )
        }
        waitForTag("takeoverDone")
        check("Takeover")
        tap("takeoverCoachStart")
        waitForTag("coachPause")
        check("Coach")
        tap("takeoverDone")
    }
}
