package com.pauselet.pauselet

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
