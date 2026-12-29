package com.pauselet.pauselet

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.pauselet.core.Exercise
import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.ReminderEvent
import com.pauselet.core.Schedule
import com.pauselet.core.TakeoverDismissal
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import org.junit.Test

/** Critical reminders falling due with the app open, the lock, and the coach. */
class TakeoverFlowTests : DeviceTest() {
    private val device =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private val reminder = Reminder(
        title = "Tilt back", schedule = Schedule.Interval(60), priority = Priority.CRITICAL,
        isSilent = true,
    )

    /** Falls due the moment it is added. */
    private fun fire(reminder: Reminder) {
        letFallDue(reminder)
        waitForTag("takeover")
    }

    private fun letFallDue(reminder: Reminder) {
        launch()
        waitForText("Next up")
        val due = reminder.copy(lastFiredAt = Instant.now().minus(Duration.ofMinutes(60)))
        onMain {
            model.change {
                add(due)
                tick()
            }
        }
    }

    private fun outcomes() = onMain { model.engine.events.map { it.outcome }.toSet() }

    private fun waitUntilClosed() = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag("takeover").fetchSemanticsNodes().isEmpty()
    }

    @Test
    fun doneClosesTheTakeoverAndIsRecorded() {
        fire(reminder)
        compose.onNodeWithText("Tilt back").assertIsDisplayed()
        tap("takeoverDone")
        waitUntilClosed()
        assertEquals(
            setOf(ReminderEvent.Outcome.FIRED, ReminderEvent.Outcome.COMPLETED), outcomes(),
        )
    }

    @Test
    fun aLockedTakeoverHoldsUntilItsCountdownEnds() {
        fire(reminder.copy(activityDurationSeconds = 20, dismissal = TakeoverDismissal.LOCKED))
        compose.onNodeWithTag("takeoverDone").assertIsNotEnabled()
        compose.onNodeWithTag("takeoverSnooze").assertIsNotEnabled()
        compose.onNodeWithTag("takeoverLockHint").assertIsDisplayed()
        device.pressBack()
        compose.onNodeWithTag("takeover").assertIsDisplayed()
        compose.waitUntil(40_000) {
            compose.onNodeWithTag("takeoverDone").run { isEnabled().matches(fetchSemanticsNode()) }
        }
        tap("takeoverDone")
        waitUntilClosed()
    }

    @Test
    fun aCountdownCanFinishTheTakeoverByItself() {
        letFallDue(reminder.copy(activityDurationSeconds = 2, autoFinish = true))
        // On a slow device it is over before it can be seen.
        compose.waitUntil(60_000) { ReminderEvent.Outcome.COMPLETED in outcomes() }
        waitUntilClosed()
        assertEquals(
            setOf(ReminderEvent.Outcome.FIRED, ReminderEvent.Outcome.COMPLETED), outcomes(),
        )
    }

    /** The first is still closing, in a screen of its own, when the next comes. */
    @Test
    fun aTakeoverRightBehindAnotherStaysUp() {
        fire(reminder)
        val next = reminder.copy(
            id = UUID.randomUUID(), title = "Stand up",
            lastFiredAt = Instant.now().minus(Duration.ofMinutes(60)),
        )
        onMain { model.answerTakeover(model.surfaces.value.takeover!!, TakeoverAction.COMPLETE) }
        // Straight after the first has seen that it is over.
        onMain {
            model.change {
                add(next)
                tick()
            }
        }
        waitForText("Stand up")
        device.waitForIdle()
        Thread.sleep(2_000)
        compose.onNodeWithText("Stand up").assertIsDisplayed()
        assertEquals("Stand up", onMain { model.surfaces.value.takeover?.reminder?.title })
        tap("takeoverDone")
        waitUntilClosed()
    }

    @Test
    fun turningThePhoneKeepsTheTakeover() {
        fire(reminder.copy(activityDurationSeconds = 300))
        val session = onMain { model.surfaces.value.takeover }
        try {
            device.setOrientationLandscape()
            waitForTag("takeoverDone")
            assertEquals(session, onMain { model.surfaces.value.takeover })
            compose.onNodeWithTag("takeoverDone").assertIsDisplayed()
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test
    fun theCoachRunsAnExerciseToTheEnd() {
        fire(
            reminder.copy(
                exercises = listOf(
                    Exercise(name = "Chin tucks", sets = 1, reps = 1, holdSeconds = 15),
                    Exercise(name = "Wall slides", sets = 1, reps = 1, holdSeconds = 1),
                ),
            ),
        )
        waitForText("0 of 2 done")
        tap("takeoverCoachStart")
        waitForTag("coachPause")
        tap("coachPause")
        compose.onNodeWithTag("coachPause").assertTextContains("Resume")
        tap("coachPause")
        waitForText("1 of 2 done", timeout = 60_000)
        tap("coachStartNext")
        waitForText("2 of 2 done", timeout = 60_000)
        compose.onNodeWithTag("takeoverDone").assertIsEnabled()
    }
}
