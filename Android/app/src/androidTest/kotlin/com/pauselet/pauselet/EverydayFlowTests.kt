package com.pauselet.pauselet

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.LayoutDirection
import com.pauselet.pauselet.ui.SwipeRow
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** The same six flows as the iPhone app's UI tests, and a few more. */
class EverydayFlowTests : DeviceTest() {
    private fun save() = compose.onNodeWithTag("editorSave")

    private fun openEditor(title: String? = null) {
        launch()
        tap("addReminder")
        waitForTag("editorTitle")
        if (title != null) compose.onNodeWithTag("editorTitle").performTextInput(title)
    }

    @Test
    fun launchShowsReminderListWithStarterSet() {
        launch()
        waitForText("Next up")
        waitForTag("reminder-Tilt Back")
        compose.onNodeWithTag("reminder-Drink Water").assertIsDisplayed()
    }

    @Test
    fun allTabsOpen() {
        launch()
        waitForText("Next up")
        for (tab in listOf("History", "Settings", "About")) {
            compose.onNode(hasText(tab) and hasClickAction()).performClick()
            compose.onNode(hasText(tab) and isHeading()).assertIsDisplayed()
        }
        compose.onNode(hasText("Reminders") and hasClickAction()).performClick()
        compose.onNode(hasText("Pauselet") and isHeading()).assertIsDisplayed()
    }

    @Test
    fun addReminderFlow() {
        openEditor("UITest Reminder")
        save().assertIsEnabled().performClick()
        waitForTag("reminder-UITest Reminder")
        assertTrue(onMain { model.engine.reminders.any { it.title == "UITest Reminder" } })
    }

    @Test
    fun editorValidationDisablesSaveWithoutTitle() {
        openEditor()
        save().assertIsNotEnabled()
        tap("editorCancel")
        waitForText("Next up")
    }

    @Test
    fun exerciseEditorRequiresANamedExercise() {
        openEditor("Physio")
        save().assertIsEnabled()
        compose.onNodeWithText("Exercise").performClick()
        // Switching seeds one blank row, which blocks saving until it is named.
        save().assertIsNotEnabled()
        compose.onNodeWithTag("exerciseName").performScrollTo().performTextInput("Squats")
        save().assertIsEnabled()
    }

    @Test
    fun aTypedNumberAndItsButtonsAgree() {
        openEditor("Physio")
        compose.onNodeWithText("Exercise").performClick()
        val reps = compose.onNode(hasContentDescription("Reps") and hasSetTextAction())
        reps.performScrollTo().performTextReplacement("10")
        reps.assertTextEquals("10")
        repeat(2) { compose.onNodeWithContentDescription("Increase Reps").performClick() }
        reps.assertTextEquals("12")
        // Emptied, it stays empty until something is typed or pressed.
        reps.performTextReplacement("")
        reps.assertTextEquals("")
        compose.onNodeWithContentDescription("Decrease Reps").performClick()
        reps.assertTextEquals("11")
    }

    /** The row goes where the finger goes, whichever way the phone is read. */
    @Test
    fun aRowFollowsTheFingerInBothDirections() {
        launch()
        waitForText("Next up")
        for (direction in LayoutDirection.entries) {
            var done = 0
            show {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    SwipeRow(onDone = { done += 1 }, onEdit = {}, onDelete = {}) {
                        Text("Row", Modifier.fillMaxWidth().testTag("row"))
                    }
                }
            }
            waitForTag("row")
            val row = compose.onNodeWithTag("row")
            val start = row.fetchSemanticsNode().positionInRoot.x
            val step = 60f
            row.performTouchInput {
                down(center)
                repeat(5) { moveBy(Offset(step, 0f)) }
            }
            compose.waitForIdle()
            assertTrue(row.fetchSemanticsNode().positionInRoot.x > start, "$direction")
            row.performTouchInput {
                repeat(5) { moveBy(Offset(-step, 0f)) }
                up()
            }
            compose.waitForIdle()
            // All the way towards the reading direction's end is Done.
            row.performTouchInput {
                if (direction == LayoutDirection.Ltr) swipeRight() else swipeLeft()
            }
            compose.waitForIdle()
            assertEquals(1, done, "$direction")
        }
    }

    @Test
    fun pauseMenuOffersDurations() {
        launch()
        tap("pauseMenu")
        for (length in listOf("30 minutes", "1 hour", "2 hours")) {
            compose.onNodeWithText("Pause for $length").assertIsDisplayed()
        }
        compose.onNodeWithText("Pause for 1 hour").performClick()
        waitForText("Paused")
    }

    @Test
    fun leavingAnEditedReminderAsksFirst() {
        openEditor("Unsaved")
        tap("editorCancel")
        waitForText("Discard changes?")
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithTag("editorTitle").assertIsDisplayed()
        tap("editorCancel")
        tap("confirm")
        waitForText("Next up")
    }

    @Test
    fun pastedTextBecomesExercises() {
        openEditor("Neck")
        compose.onNodeWithText("Exercise").performClick()
        compose.onNodeWithTag("editorImportExercises").performScrollTo().performClick()
        waitForTag("importText")
        compose.onNodeWithTag("importText")
            .performTextInput("3 sets of 10 chin tucks, hold 5 seconds")
        compose.onNodeWithTag("importReadText").performScrollTo().performClick()
        compose.onNodeWithText("Found 1 exercise").performScrollTo().assertIsDisplayed()
        tap("importAdd")
        waitForTag("editorSave")
        save().performClick()
        waitForTag("reminder-Neck")
        val exercise = onMain {
            model.engine.reminders.first { it.title == "Neck" }.exercises!!.single()
        }
        assertEquals("Chin tucks", exercise.name)
        assertEquals(listOf(3, 10, 5), exercise.run { listOf(sets, reps, holdSeconds) })
    }
}
