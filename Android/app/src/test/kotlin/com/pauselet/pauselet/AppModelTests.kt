package com.pauselet.pauselet

import com.pauselet.core.Exercise
import com.pauselet.core.ExerciseSession
import com.pauselet.core.Priority
import com.pauselet.core.Reminder
import com.pauselet.core.ReminderEngine
import com.pauselet.core.ReminderEvent.Outcome
import com.pauselet.core.Schedule
import com.pauselet.core.Settings
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.delivery.Channel
import com.pauselet.pauselet.delivery.ChannelSound
import com.pauselet.pauselet.delivery.Note
import com.pauselet.pauselet.delivery.SoundRoute
import com.pauselet.pauselet.delivery.WakePlan
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test

/** Every way a reminder reaches the user, and every way they can answer it. */
class AppModelTests {
    private val tilt = critical()
    private val stand = critical("Stand up")
    private val late = critical("Walk", schedule = Schedule.Interval(65))
    private val locked = critical(dismissal = TakeoverDismissal.LOCKED)
    private val snoozeOnly = critical(dismissal = TakeoverDismissal.SNOOZE_ONLY)
    private val subtle = reminder(Priority.SUBTLE, "Weight shift")
    private val important = reminder(Priority.IMPORTANT)
    private val warned = tilt.copy(warningMinutes = 5)

    private val alarmSound = "Submarine" to SoundRoute.PIERCING

    // MARK: Delivery by tier

    @Test
    fun `away from the app, tiers below Critical become notifications`() {
        for (priority in Priority.entries - Priority.CRITICAL) {
            val reminder = reminder(priority)
            appTest(reminder) {
                alarm()
                assertEquals(Note.reminder(reminder, Settings()), note(reminder), "$priority")
                assertNull(card)
                assertEquals(emptySet(), ringing)
            }
        }
    }

    @Test
    fun `in the app, Subtle is a card and leaves the shade alone`() = appTest(subtle) {
        openApp()
        advance(hours(1))
        assertEquals(subtle.id, card?.reminder?.id)
        assertEquals(emptyMap(), platform.shade)
    }

    @Test
    fun `under a takeover, Subtle goes to the shade`() =
        appTest(tilt, subtle.copy(schedule = Schedule.Interval(61))) {
            openApp()
            advance(hours(1))
            assertNotNull(takeover)
            advance(minutes(1))
            assertNull(card)
            assertEquals(Note.Kind.REMINDER, note(subtle)?.kind)
        }

    @Test
    fun `in the app, Normal and Important are still notifications`() {
        val normal = reminder(Priority.NORMAL)
        appTest(normal, important) {
            openApp()
            advance(hours(1))
            assertEquals(Note.Kind.REMINDER, note(normal)?.kind)
            assertEquals(Note.Kind.REMINDER, note(important)?.kind)
        }
    }

    @Test
    fun `away from the app, Critical rings`() = appTest(tilt) {
        alarm()
        assertEquals(Note.Kind.RINGING, note(tilt)?.kind)
        assertEquals(setOf(tilt.id), ringing)
        assertEquals(march(9, 10, 10), platform.ringLimits[tilt.id])
        assertNull(takeover)
        assertEquals(emptyList(), platform.played)
    }

    @Test
    fun `in the app, Critical takes over instead of ringing`() = appTest(tilt) {
        openApp()
        advance(hours(1))
        assertEquals(tilt.id, takeover?.reminder?.id)
        assertTrue(platform.takeoverOpenings > 0)
        assertEquals(listOf(alarmSound), platform.played)
        assertEquals(emptyMap(), platform.shade)
        assertEquals(emptySet(), ringing)
    }

    /** Android can leave the app open for a moment after the display goes dark. */
    @Test
    fun `behind a dark display it rings, even with the app still open`() = appTest(tilt) {
        openApp()
        platform.isDisplayOn = false
        advance(hours(1))
        assertEquals(setOf(tilt.id), ringing)
    }

    @Test
    fun `the master switch quietens the app but not the alarm`() =
        appTest(tilt, settings = Settings(soundEnabled = false)) {
            alarm()
            assertEquals(ChannelSound.Bundled("Submarine"), note(tilt)?.channel?.sound)
            openApp()
            advance(hours(1))
            assertEquals(emptyList(), platform.played)
        }

    @Test
    fun `sound None is silent everywhere`() = appTest(tilt.copy(isSilent = true)) {
        alarm()
        assertEquals(false, note(tilt)?.channel?.vibrates)
        openApp()
        advance(hours(1))
        assertEquals(emptyList(), platform.played)
    }

    @Test
    fun `each fire arms the next, and keeps it for a restart`() = appTest(tilt) {
        alarm()
        assertEquals(listOf(march(9, 11), march(9, 12)), platform.plan.urgent)
        assertEquals(march(9, 11), platform.snapshot.fires.first().fireDate)
    }

    @Test
    fun `leaving the app hands over to the alarms`() = appTest(important) {
        openApp()
        leaveApp()
        advance(hours(1))
        assertEquals(emptyMap(), platform.shade)
        assertEquals(now, platform.plan.urgent.first())
    }

    // MARK: Ringing

    @Test
    fun `after ten minutes the ringing stops and the notification stays`() = appTest(tilt) {
        alarm()
        advance(minutes(10))
        model.ringLimitReached(tilt.id)
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
        assertEquals(emptySet(), ringing)
        assertEquals(emptyMap(), platform.ringLimits)
        assertEquals(listOf(Outcome.FIRED), outcomes(tilt))
    }

    /** Replaced in place, the sound could run on. */
    @Test
    fun `the ringing notification is taken down before its silent copy goes up`() =
        appTest(tilt) {
            alarm()
            platform.cancelled.clear()
            model.ringLimitReached(tilt.id)
            assertTrue(Note.reminderTag(tilt.id) in platform.cancelled)
        }

    @Test
    fun `the ring limit holds in a process that did not start the ringing`() = appTest(tilt) {
        alarm()
        relaunch()
        assertEquals(setOf(tilt.id), ringing)
        model.ringLimitReached(tilt.id)
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
    }

    @Test
    fun `with the takeover on screen the ring limit leaves no copy`() = appTest(tilt) {
        alarm()
        openTakeover(tilt, byPerson = false)
        model.ringLimitReached(tilt.id)
        assertNull(note(tilt))
        assertEquals(emptySet(), ringing)
        assertNotNull(takeover)
    }

    @Test
    fun `a late ring limit does not bring an answered reminder back`() = appTest(tilt) {
        alarm()
        model.respond(tilt.id, NoteResponse.COMPLETE)
        model.ringLimitReached(tilt.id)
        assertNull(note(tilt))
    }

    /** Android opens the takeover only for a notification that is new. */
    @Test
    fun `ringing again, it takes its silent copy down first`() = appTest(tilt) {
        alarm()
        advance(minutes(10))
        model.ringLimitReached(tilt.id)
        platform.cancelled.clear()
        alarm(minutes(50))
        assertTrue(Note.reminderTag(tilt.id) in platform.cancelled)
        assertEquals(Note.Kind.RINGING, note(tilt)?.kind)
    }

    @Test
    fun `ignored, it rings again at the next interval`() = appTest(tilt) {
        alarm()
        model.ringLimitReached(tilt.id)
        alarm()
        assertEquals(Note.Kind.RINGING, note(tilt)?.kind)
        assertEquals(march(9, 11, 10), platform.ringLimits[tilt.id])
        assertEquals(listOf(Outcome.FIRED, Outcome.FIRED), outcomes(tilt))
    }

    @Test
    fun `touching the takeover silences it and keeps it up`() = appTest(tilt) {
        alarm()
        openTakeover(tilt, byPerson = false)
        model.silenceTakeover()
        assertEquals(emptySet(), ringing)
        assertNull(note(tilt))
        assertEquals(emptyMap(), platform.ringLimits)
        assertEquals(tilt.id, takeover?.reminder?.id)
        assertEquals(listOf(Outcome.FIRED), outcomes(tilt))
    }

    // MARK: The takeover, opened by phone or person

    @Test
    fun `brought up by the phone, it goes on ringing`() = appTest(tilt) {
        alarm()
        assertTrue(openTakeover(tilt, byPerson = false))
        assertEquals(setOf(tilt.id), ringing)
        assertEquals(Note.Kind.RINGING, note(tilt)?.kind)
    }

    @Test
    fun `opened by the person, it goes quiet`() = appTest(tilt) {
        alarm()
        assertTrue(openTakeover(tilt, byPerson = true))
        assertEquals(tilt.id, takeover?.reminder?.id)
        assertEquals(emptySet(), ringing)
        assertNull(note(tilt))
    }

    @Test
    fun `opening the app shows what is ringing`() = appTest(tilt) {
        alarm()
        openApp()
        assertEquals(tilt.id, takeover?.reminder?.id)
        assertTrue(platform.takeoverOpenings > 0)
    }

    @Test
    fun `the phone is too late once the alarm was answered`() = appTest(tilt) {
        alarm()
        model.respond(tilt.id, NoteResponse.COMPLETE)
        assertFalse(model.takeoverOpened(tilt.id, byPerson = false))
        assertNull(takeover)
    }

    @Test
    fun `there is no takeover for a reminder that is gone`() = appTest(tilt) {
        assertFalse(model.takeoverOpened(stand.id, byPerson = true))
        assertNull(takeover)
    }

    @Test
    fun `a waiting reminder can be opened long after it rang`() = appTest(tilt) {
        alarm()
        model.ringLimitReached(tilt.id)
        advance(minutes(20))
        relaunch()
        assertTrue(openTakeover(tilt, byPerson = true))
        assertEquals(300, takeover?.remainingSeconds)
        assertNull(note(tilt))
    }

    /** The lock is only worth something if its clock starts with the alarm it belongs to. */
    @Test
    fun `a new ring starts the countdown again`() = appTest(locked) {
        alarm()
        openTakeover(locked, byPerson = false)
        leaveTakeover(byPerson = true)
        alarm()
        openTakeover(locked, byPerson = false)
        assertEquals(300, takeover?.remainingSeconds)
    }

    // MARK: Leaving and returning

    @Test
    fun `leaving by hand stops the ringing and posts a silent copy`() = appTest(tilt) {
        alarm()
        openTakeover(tilt, byPerson = false)
        leaveTakeover(byPerson = true)
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
        assertEquals(emptySet(), ringing)
        assertNotNull(takeover)
    }

    @Test
    fun `the phone shuffling screens does not stop the ringing`() = appTest(tilt) {
        alarm()
        openTakeover(tilt, byPerson = false)
        leaveTakeover(byPerson = false)
        assertEquals(Note.Kind.RINGING, note(tilt)?.kind)
        assertEquals(setOf(tilt.id), ringing)
    }

    @Test
    fun `a quiet takeover leaves a copy however it left the screen`() = appTest(tilt) {
        takeoverInApp()
        leaveTakeover(byPerson = false)
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
    }

    @Test
    fun `returning withdraws the copy and resumes the same takeover`() {
        for (screen in AppModel.Screen.entries) {
            appTest(tilt) {
                val session = takeoverInApp()
                leaveTakeover(byPerson = true)
                val openings = platform.takeoverOpenings
                advance(minutes(1))
                model.screenAppeared(screen)
                assertNull(note(tilt), "$screen")
                assertSame(session, takeover, "$screen")
                assertEquals(240, takeover?.remainingSeconds, "$screen")
                // The app's own screen has to bring the takeover back over itself.
                val isBroughtUp = platform.takeoverOpenings > openings
                assertEquals(screen == AppModel.Screen.MAIN, isBroughtUp, "$screen")
            }
        }
    }

    @Test
    fun `leaving pauses the coach`() {
        val stretch = Exercise(name = "Reach", holdSeconds = 30)
        appTest(tilt.copy(exercises = listOf(stretch))) {
            val coach = takeoverInApp().coach
            coach.start(stretch.id)
            leaveTakeover(byPerson = true)
            assertEquals(ExerciseSession.State.PAUSED, coach.state.value.session?.state)
        }
    }

    // MARK: Answers

    @Test
    fun `Done and Snooze on the takeover are recorded and close it`() {
        val cases = mapOf(
            TakeoverAction.COMPLETE to Outcome.COMPLETED,
            TakeoverAction.SNOOZE to Outcome.SNOOZED,
        )
        for ((action, outcome) in cases) {
            appTest(tilt) {
                alarm()
                openTakeover(tilt, byPerson = false)
                model.answerTakeover(takeover!!, action)
                assertNull(takeover)
                assertNull(note(tilt))
                assertEquals(emptySet(), ringing)
                assertEquals(listOf(Outcome.FIRED, outcome), outcomes(tilt))
            }
        }
    }

    @Test
    fun `a second tap on Done counts once`() = appTest(tilt) {
        val session = takeoverInApp()
        repeat(2) { model.answerTakeover(session, TakeoverAction.COMPLETE) }
        assertEquals(listOf(Outcome.FIRED, Outcome.COMPLETED), outcomes(tilt))
    }

    @Test
    fun `a snoozed alarm rings again when the snooze ends`() = appTest(tilt) {
        alarm()
        model.respond(tilt.id, NoteResponse.SNOOZE)
        assertEquals(march(9, 10, 5), platform.plan.urgent.first())
        alarm(minutes(5))
        assertEquals(setOf(tilt.id), ringing)
    }

    @Test
    fun `answering the copy in the shade answers the takeover too`() = appTest(tilt) {
        takeoverInApp()
        leaveTakeover(byPerson = true)
        model.respond(tilt.id, NoteResponse.COMPLETE)
        assertNull(takeover)
        assertNull(note(tilt))
        assertEquals(listOf(Outcome.FIRED, Outcome.COMPLETED), outcomes(tilt))
    }

    @Test
    fun `swiping away a ringing alarm dismisses it`() = appTest(tilt) {
        alarm()
        swipe(tilt)
        assertEquals(emptyMap(), platform.shade)
        assertEquals(emptySet(), ringing)
        assertEquals(emptyMap(), platform.ringLimits)
        assertEquals(listOf(Outcome.FIRED, Outcome.DISMISSED), outcomes(tilt))
    }

    @Test
    fun `swiping the notification of an open takeover is tidying, not an answer`() =
        appTest(tilt) {
            alarm()
            openTakeover(tilt, byPerson = false)
            swipe(tilt)
            assertEquals(emptySet(), ringing)
            assertNotNull(takeover)
            assertEquals(listOf(Outcome.FIRED), outcomes(tilt))
        }

    @Test
    fun `swiping the copy of a takeover that was left dismisses it`() = appTest(tilt, stand) {
        val first = takeoverInApp().reminder
        val second = if (first.id == tilt.id) stand else tilt
        leaveTakeover(byPerson = true)
        swipe(first)
        assertEquals(listOf(Outcome.FIRED, Outcome.DISMISSED), outcomes(first))
        assertEquals(Note.Kind.WAITING, note(second)?.kind)
        swipe(second)
        assertNull(takeover)
        assertEquals(emptyMap(), platform.shade)
    }

    @Test
    fun `swiping the copy of a held takeover brings it back`() = appTest(locked) {
        val session = takeoverInApp()
        leaveTakeover(byPerson = true)
        swipe(locked)
        assertEquals(Note.Kind.WAITING, note(locked)?.kind)
        assertSame(session, takeover)
    }

    @Test
    fun `an answer for a deleted reminder only clears its notification`() = appTest(tilt) {
        alarm()
        engine.delete(tilt.id)
        model.respond(tilt.id, NoteResponse.COMPLETE)
        assertNull(note(tilt))
        assertEquals(listOf(Outcome.FIRED), outcomes(tilt))
    }

    // MARK: The lock

    @Test
    fun `the lock holds against the takeover's buttons until the countdown ends`() =
        appTest(locked) {
            val session = takeoverInApp()
            for (action in TakeoverAction.entries) model.answerTakeover(session, action)
            assertSame(session, takeover)
            advance(minutes(5))
            model.answerTakeover(session, TakeoverAction.COMPLETE)
            assertNull(takeover)
            assertEquals(listOf(Outcome.FIRED, Outcome.COMPLETED), outcomes(locked))
        }

    @Test
    fun `the lock holds against the notification, with or without a takeover up`() {
        for (isUp in listOf(false, true)) {
            for ((held, refused) in listOf(
                locked to NoteResponse.COMPLETE,
                locked to NoteResponse.SNOOZE,
                snoozeOnly to NoteResponse.COMPLETE,
            )) {
                appTest(held) {
                    alarm()
                    if (isUp) openTakeover(held, byPerson = false)
                    model.respond(held.id, refused)
                    val case = "${held.dismissal}, $refused, up: $isUp"
                    assertEquals(listOf(Outcome.FIRED), outcomes(held), case)
                    assertNotNull(note(held), case)
                }
            }
        }
    }

    @Test
    fun `Snooze gets through a lock that allows it`() = appTest(snoozeOnly) {
        alarm()
        model.respond(snoozeOnly.id, NoteResponse.SNOOZE)
        assertEquals(listOf(Outcome.FIRED, Outcome.SNOOZED), outcomes(snoozeOnly))
        assertEquals(emptyMap(), platform.shade)
    }

    @Test
    fun `once the countdown has run out the notification may answer`() = appTest(locked) {
        takeoverInApp()
        leaveTakeover(byPerson = true)
        advance(minutes(5))
        model.respond(locked.id, NoteResponse.COMPLETE)
        assertNull(takeover)
        assertEquals(listOf(Outcome.FIRED, Outcome.COMPLETED), outcomes(locked))
    }

    @Test
    fun `swiping away a held alarm brings back a silent copy`() {
        for (held in listOf(locked, snoozeOnly)) {
            appTest(held) {
                alarm()
                // The copy is no easier to get rid of than the alarm.
                repeat(2) {
                    swipe(held)
                    assertEquals(Note.Kind.WAITING, note(held)?.kind)
                    assertEquals(emptySet(), ringing)
                }
                assertEquals(listOf(Outcome.FIRED), outcomes(held))
            }
        }
    }

    // MARK: Several at once

    @Test
    fun `a second takeover waits for the first`() = appTest(tilt, stand) {
        val first = takeoverInApp()
        model.answerTakeover(first, TakeoverAction.COMPLETE)
        val second = assertNotNull(takeover)
        assertNotEquals(first.reminder.id, second.reminder.id)
        model.answerTakeover(second, TakeoverAction.COMPLETE)
        assertNull(takeover)
    }

    @Test
    fun `a takeover that waited too long is recorded as missed`() = appTest(tilt, stand) {
        val first = takeoverInApp()
        val waiting = if (first.reminder.id == tilt.id) stand else tilt
        advance(minutes(3))
        model.answerTakeover(first, TakeoverAction.COMPLETE)
        assertNull(takeover)
        assertEquals(listOf(Outcome.FIRED, Outcome.MISSED), outcomes(waiting))
    }

    @Test
    fun `an unanswered takeover is not replaced by its own next fire`() = appTest(tilt) {
        val session = takeoverInApp()
        advance(hours(1))
        assertSame(session, takeover)
        model.answerTakeover(session, TakeoverAction.COMPLETE)
        assertNull(takeover)
        assertEquals(listOf(Outcome.FIRED, Outcome.FIRED, Outcome.COMPLETED), outcomes(tilt))
    }

    @Test
    fun `the one the person opens goes in front, and the other returns`() =
        appTest(tilt, stand) {
            alarm()
            openTakeover(tilt, byPerson = false)
            openTakeover(stand, byPerson = true)
            assertEquals(stand.id, takeover?.reminder?.id)
            model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
            assertEquals(tilt.id, takeover?.reminder?.id)
        }

    /** Nobody has come yet, so the second must be heard as well. */
    @Test
    fun `a second alarm rings over a takeover nobody has touched`() = appTest(tilt, late) {
        alarm()
        openTakeover(tilt, byPerson = false)
        alarm(minutes(5))
        assertEquals(setOf(tilt.id, late.id), ringing)
    }

    @Test
    fun `one touch silences everything that rings, and the others wait`() =
        appTest(tilt, stand) {
            alarm()
            openTakeover(tilt, byPerson = false)
            model.silenceTakeover()
            assertEquals(emptySet(), ringing)
            assertNull(note(tilt))
            assertEquals(Note.Kind.WAITING, note(stand)?.kind)
            model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
            assertEquals(stand.id, takeover?.reminder?.id)
            assertNull(note(stand))
        }

    /** Nobody has come yet, so whatever ends the first must not quieten the second. */
    @Test
    fun `the next alarm goes on ringing when the first is over`() {
        val ways = mapOf<String, TestApp.() -> Unit>(
            "an automatic finish" to { runOutTheCountdown() },
            "Done in the shade" to { model.respond(finishing.id, NoteResponse.COMPLETE) },
        )
        for ((way, end) in ways) {
            appTest(finishing, stand) {
                alarm()
                openTakeover(finishing, byPerson = false)
                openTakeover(stand, byPerson = false)
                end()
                assertEquals(stand.id, takeover?.reminder?.id, way)
                assertEquals(setOf(stand.id), ringing, way)
                assertEquals(Note.Kind.RINGING, note(stand)?.kind, way)
            }
        }
    }

    @Test
    fun `an alarm comes up in front of a takeover the person walked away from`() {
        val ways = mapOf<String, TestApp.() -> Unit>(
            "on the lock screen" to { openTakeover(late, byPerson = false) },
            "in the app" to { openApp() },
        )
        for ((way, bringUp) in ways) {
            appTest(tilt, late) {
                alarm()
                openTakeover(tilt, byPerson = false)
                leaveTakeover(byPerson = true)
                alarm(minutes(5))
                bringUp()
                assertEquals(late.id, takeover?.reminder?.id, way)
                assertEquals(Note.Kind.WAITING, note(tilt)?.kind, way)
                model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
                assertNull(takeover, way)
                assertEquals(listOf(Outcome.FIRED), outcomes(tilt), way)
            }
        }
    }

    @Test
    fun `leaving by hand silences every alarm`() = appTest(tilt, stand) {
        alarm()
        openTakeover(tilt, byPerson = false)
        leaveTakeover(byPerson = true)
        assertEquals(emptySet(), ringing)
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
        assertEquals(Note.Kind.WAITING, note(stand)?.kind)
    }

    @Test
    fun `leaving hands over those still queued as well`() = appTest(tilt, stand) {
        val first = takeoverInApp()
        val waiting = if (first.reminder.id == tilt.id) stand else tilt
        leaveTakeover(byPerson = true)
        assertEquals(Note.Kind.WAITING, note(waiting)?.kind)
        advance(minutes(10))
        model.respond(first.reminder.id, NoteResponse.COMPLETE)
        assertEquals(Note.Kind.WAITING, note(waiting)?.kind)
        assertEquals(listOf(Outcome.FIRED), outcomes(waiting))
    }

    @Test
    fun `the one displaced by the person's choice keeps a notification`() =
        appTest(tilt, stand) {
            alarm()
            openTakeover(tilt, byPerson = false)
            openTakeover(stand, byPerson = true)
            assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
            assertNull(note(stand))
        }

    /** Answered in the shade with nothing on screen, so the next stays there too. */
    @Test
    fun `off screen the next in the queue keeps its notification`() = appTest(tilt, stand) {
        val first = takeoverInApp().reminder
        val second = if (first.id == tilt.id) stand else tilt
        leaveTakeover(byPerson = true)
        model.respond(first.id, NoteResponse.COMPLETE)
        assertEquals(Note.Kind.WAITING, note(second)?.kind)
    }

    /** Answered with nothing on screen: the other's countdown must not run unseen. */
    @Test
    fun `off screen the next countdown waits to be opened`() = appTest(tilt, locked) {
        alarm()
        openTakeover(tilt, byPerson = false)
        leaveTakeover(byPerson = true)
        model.respond(tilt.id, NoteResponse.COMPLETE)
        assertNull(takeover)
        advance(minutes(10))
        openTakeover(locked, byPerson = true)
        assertEquals(300, takeover?.remaining?.value)
    }

    @Test
    fun `one still waiting in the shade is not missed`() = appTest(tilt, stand) {
        alarm()
        openTakeover(tilt, byPerson = false)
        model.silenceTakeover()
        advance(minutes(5))
        model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
        assertNull(takeover)
        assertEquals(Note.Kind.WAITING, note(stand)?.kind)
        assertEquals(listOf(Outcome.FIRED), outcomes(stand))
    }

    @Test
    fun `Done in the list clears its notification and its place in the queue`() =
        appTest(tilt, stand) {
            alarm()
            openTakeover(tilt, byPerson = false)
            openTakeover(stand, byPerson = false)
            model.markDone(stand.id)
            assertNull(note(stand))
            model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
            assertNull(takeover)
            assertEquals(listOf(Outcome.FIRED, Outcome.COMPLETED), outcomes(stand))
        }

    @Test
    fun `a queued reminder answered from the shade does not come up again`() {
        for (response in listOf(NoteResponse.COMPLETE, NoteResponse.DISMISS)) {
            appTest(tilt, stand) {
                alarm()
                openTakeover(tilt, byPerson = false)
                openTakeover(stand, byPerson = false)
                model.respond(stand.id, response)
                model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
                assertNull(takeover, "$response")
            }
        }
    }

    // MARK: The backlog

    @Test
    fun `a cold launch by the user writes off what was missed`() = appTest(tilt, important) {
        skip(hours(3))
        relaunch()
        openApp()
        assertNull(takeover)
        assertEquals(emptyMap(), platform.shade)
        for (reminder in listOf(tilt, important)) {
            assertEquals(listOf(Outcome.MISSED), outcomes(reminder))
        }
    }

    @Test
    fun `a cold launch still delivers what has only just fallen due`() = appTest(tilt) {
        skip(minutes(61))
        relaunch()
        openApp()
        assertEquals(tilt.id, takeover?.reminder?.id)
    }

    @Test
    fun `a restart or a clock change writes off what was missed`() = appTest(tilt) {
        skip(hours(3))
        model.wakeAfterDowntime()
        assertEquals(emptyMap(), platform.shade)
        assertEquals(listOf(Outcome.MISSED), outcomes(tilt))
        assertEquals(now.plus(hours(1)), platform.plan.urgent.first())
    }

    @Test
    fun `an alarm that was held back still delivers`() = appTest(tilt, important) {
        skip(hours(3))
        relaunch()
        model.wake()
        assertEquals(Note.Kind.RINGING, note(tilt)?.kind)
        assertEquals(Note.Kind.REMINDER, note(important)?.kind)
        assertEquals(listOf(Outcome.FIRED), outcomes(tilt))
    }

    @Test
    fun `returning to a running process writes nothing off`() = appTest(important) {
        model.wake()
        skip(hours(3))
        openApp()
        assertEquals(listOf(Outcome.FIRED), outcomes(important))
    }

    // MARK: Changes to a reminder

    @Test
    fun `deleting or disabling a reminder withdraws its notifications`() {
        val changes = mapOf<String, ReminderEngine.(Reminder) -> Unit>(
            "delete" to { delete(it.id) },
            "disable" to { setEnabled(false, it.id) },
        )
        for ((name, change) in changes) {
            for (gone in listOf(tilt, important)) {
                appTest(gone, stand) {
                    alarm()
                    model.change { change(gone) }
                    assertNull(note(gone), "$name ${gone.priority}")
                    assertEquals(setOf(stand.id), ringing, name)
                    assertEquals(setOf(stand.id), platform.ringLimits.keys.toSet(), name)
                    assertNotNull(note(stand), name)
                }
            }
        }
    }

    @Test
    fun `deleting a reminder withdraws its warning`() = appTest(warned) {
        alarm(minutes(55))
        model.change { delete(warned.id) }
        assertNull(warning(warned))
        assertEquals(WakePlan(), platform.plan)
    }

    @Test
    fun `a change to a reminder re-arms the alarms`() = appTest(tilt) {
        model.change { applyEdits(tilt.copy(schedule = Schedule.Interval(30))) }
        assertEquals(march(9, 9, 30), platform.plan.urgent.first())
    }

    // MARK: Pausing

    @Test
    fun `a pause stops the ringing and arms nothing`() = appTest(tilt, stand) {
        alarm()
        model.change { setPaused(true) }
        assertEquals(emptyMap(), platform.shade)
        assertEquals(emptySet(), ringing)
        assertEquals(emptyMap(), platform.ringLimits)
        assertEquals(WakePlan(), platform.plan)
    }

    @Test
    fun `a pause takes down the takeover, its copy and what was queued`() =
        appTest(tilt, stand) {
            takeoverInApp()
            leaveTakeover(byPerson = true)
            model.change { pause(minutes = 30) }
            assertNull(takeover)
            assertEquals(emptyMap(), platform.shade)
            // Closing any takeover would bring on the next in the queue.
            model.preview(tilt)
            model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
            assertNull(takeover)
        }

    @Test
    fun `a pause takes down the subtle card and those behind it`() =
        appTest(subtle, subtle.copy(id = tilt.id)) {
            openApp()
            advance(hours(1))
            model.change { setPaused(true) }
            assertNull(card)
            // Any card would bring on the next in the queue when it goes.
            model.preview(subtle)
            advance(seconds(Settings().subtleDisplaySeconds.toLong()))
            assertNull(card)
        }

    /** The Mac closes every Critical and Important card it has up, warnings included. */
    @Test
    fun `a pause withdraws a reminder still waiting after its ringing stopped`() =
        appTest(tilt) {
            alarm()
            model.ringLimitReached(tilt.id)
            model.change { setPaused(true) }
            assertNull(note(tilt))
        }

    /** "Takes over your screen at 10:00" is no longer true. */
    @Test
    fun `a pause withdraws a warning`() = appTest(warned) {
        alarm(minutes(55))
        assertNotNull(warning(warned))
        model.change { setPaused(true) }
        assertNull(warning(warned))
    }

    // MARK: Warnings

    @Test
    fun `a warning comes ahead of the takeover, in the app or away from it`() {
        for (isOpen in listOf(false, true)) {
            appTest(warned) {
                if (isOpen) openApp()
                alarm(minutes(55))
                assertEquals(Note.warning(warned, march(9, 10), Settings(), UTC), warning(warned))
                assertNull(takeover)
                assertEquals(emptyList(), outcomes(warned))
            }
        }
    }

    @Test
    fun `a warning is shown once, even if the process ends in between`() = appTest(warned) {
        alarm(minutes(55))
        alarm(minutes(1))
        relaunch()
        alarm(minutes(1))
        assertEquals(1, platform.warningsPosted.size)
        alarm(minutes(3))
        alarm(minutes(55))
        assertEquals(2, platform.warningsPosted.size, "the next takeover has its own")
    }

    @Test
    fun `the takeover replaces its warning`() {
        for (isOpen in listOf(false, true)) {
            appTest(warned) {
                alarm(minutes(55))
                if (isOpen) openApp()
                alarm(minutes(5))
                assertNull(warning(warned), "in the app: $isOpen")
            }
        }
    }

    // MARK: Before the first unlock

    @Test
    fun `what rang before the unlock is history, and still waiting`() = appTest(tilt) {
        platform.bootDeliveries = listOf(1L, 2L).map {
            ReminderEngine.ExternalFire(tilt.id, START.plus(hours(it)), START.plus(hours(it)))
        }
        skip(minutes(150))
        relaunch()
        model.wakeAfterDowntime()
        assertEquals(listOf(march(9, 10), march(9, 11)), engine.events.map { it.date })
        assertEquals(listOf(Outcome.FIRED, Outcome.FIRED), outcomes(tilt))
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
        assertEquals(1, platform.shade.size)
        assertTrue(Note.BOOT_TAG in platform.cancelled)
        assertEquals(march(9, 12), platform.plan.urgent.first())
    }

    /** A restart empties the shade, and what rang before it is still owed an answer. */
    @Test
    fun `an unanswered alarm is back in the shade after a restart`() = appTest(tilt, important) {
        alarm()
        platform.shade.clear()
        skip(minutes(30))
        relaunch()
        model.wakeAfterRestart()
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
        assertNull(note(important))
    }

    /** Once at the unlock, and again when Android has started everything. */
    @Test
    fun `hearing of a restart twice brings nothing back that was cleared`() = appTest(tilt) {
        alarm()
        platform.shade.clear()
        relaunch()
        model.wakeAfterRestart()
        assertEquals(Note.Kind.WAITING, note(tilt)?.kind)
        platform.shade.clear()
        model.wakeAfterRestart()
        assertEquals(emptyMap(), platform.shade)
    }

    @Test
    fun `an answered alarm does not come back after a restart`() = appTest(tilt) {
        alarm()
        model.respond(tilt.id, NoteResponse.COMPLETE)
        relaunch()
        model.wakeAfterRestart()
        assertEquals(emptyMap(), platform.shade)
    }

    @Test
    fun `setting the clock back does not silence a repeating alarm`() = appTest(tilt) {
        alarm()
        model.respond(tilt.id, NoteResponse.COMPLETE)
        skip(hours(-24))
        model.clockMoved(by = hours(-24))
        assertEquals(now.plus(hours(1)), platform.plan.urgent.first())
    }

    /** Held back a little, then the phone corrects its clock by a second. */
    @Test
    fun `a corrected clock still delivers what is late`() = appTest(important) {
        advance(minutes(65))
        model.clockMoved(by = Duration.ZERO)
        assertNotNull(note(important))
        assertEquals(listOf(Outcome.FIRED), outcomes(important))
    }

    @Test
    fun `a reminder switched off before the restart does not wait`() {
        val off = tilt.copy(isEnabled = false)
        appTest(off) {
            platform.bootDeliveries = listOf(ReminderEngine.ExternalFire(off.id, march(9, 10)))
            skip(hours(2))
            relaunch()
            assertEquals(emptyMap(), platform.shade)
        }
    }

    // MARK: Previews

    @Test
    fun `a preview touches neither schedule nor history`() {
        for (priority in Priority.entries) {
            val reminder = reminder(priority)
            appTest(reminder) {
                openApp()
                val before = engine.reminders
                advance(minutes(1))
                model.preview(reminder)
                card?.let { model.answerSubtle(it, completed = true) }
                takeover?.let { model.answerTakeover(it, TakeoverAction.COMPLETE) }
                assertEquals(before, engine.reminders, "$priority")
                assertEquals(emptyList(), engine.events, "$priority")
                assertNull(note(reminder), "$priority")
                assertNull(card)
                assertNull(takeover)
            }
        }
    }

    @Test
    fun `a preview below Critical is a notification of its own`() = appTest(important) {
        model.preview(important)
        assertEquals(Note.Kind.PREVIEW, platform.shade.values.single().kind)
    }

    @Test
    fun `a previewed takeover sounds, is never held, and leaves nothing behind`() =
        appTest(locked) {
            openApp()
            model.preview(locked)
            assertEquals(listOf(alarmSound), platform.played)
            assertTrue(platform.takeoverOpenings > 0)
            leaveTakeover(byPerson = true)
            assertEquals(emptyMap(), platform.shade)
            model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
            assertNull(takeover)
        }

    @Test
    fun `a real reminder outranks a preview`() = appTest(tilt) {
        openApp()
        model.preview(stand)
        advance(hours(1))
        assertEquals(tilt.id, takeover?.reminder?.id)
        assertEquals(false, takeover?.isPreview)
    }

    // MARK: Subtle cards

    @Test
    fun `cards take turns, each for its own time`() {
        val first = subtle.copy(displaySeconds = 20)
        val second = subtle.copy(id = tilt.id)
        appTest(first, second) {
            openApp()
            advance(hours(1))
            assertEquals(first.id, card?.reminder?.id)
            advance(seconds(19))
            assertEquals(first.id, card?.reminder?.id)
            advance(seconds(1))
            assertEquals(second.id, card?.reminder?.id)
            advance(seconds(Settings().subtleDisplaySeconds.toLong()))
            assertNull(card)
            assertEquals(listOf(Outcome.FIRED), outcomes(first))
        }
    }

    @Test
    fun `Done in the list and then on the card leaves tomorrow alone`() {
        val daily = subtle.copy(schedule = Schedule.DailyAt(17, 0, 1), displaySeconds = 20)
        appTest(daily) {
            openApp()
            advance(hours(8))
            assertEquals(daily.id, card?.reminder?.id)
            model.markDone(daily.id)
            card?.let { model.answerSubtle(it, completed = true) }
            advance(hours(24))
            assertEquals(2, outcomes(daily).count { it == Outcome.FIRED })
        }
    }

    @Test
    fun `a card is up for at least two seconds`() = appTest(subtle.copy(displaySeconds = 0)) {
        openApp()
        advance(hours(1))
        advance(seconds(1))
        assertNotNull(card)
        advance(seconds(1))
        assertNull(card)
    }

    @Test
    fun `cards still up or waiting go to the shade when the app is left`() {
        val other = subtle.copy(id = UUID.randomUUID(), title = "Look away")
        appTest(subtle, other) {
            openApp()
            advance(hours(1))
            assertNotNull(card)
            leaveApp()
            assertNull(card)
            assertNotNull(note(subtle))
            assertNotNull(note(other))
        }
    }

    @Test
    fun `ticking a card completes it and shows the next, swiping records nothing`() {
        val second = subtle.copy(id = tilt.id)
        appTest(subtle, second) {
            openApp()
            advance(hours(1))
            val ticked = card!!
            model.answerSubtle(ticked, completed = true)
            assertEquals(second.id, card?.reminder?.id)
            model.answerSubtle(ticked, completed = true) // A late tap on the card now gone.
            assertEquals(second.id, card?.reminder?.id)
            model.answerSubtle(card!!, completed = false)
            assertNull(card)
            assertEquals(listOf(Outcome.FIRED, Outcome.COMPLETED), outcomes(subtle))
            assertEquals(listOf(Outcome.FIRED), outcomes(second))
        }
    }

    // MARK: Finishing by itself

    private val finishing = tilt.copy(autoFinish = true)

    /** The takeover screen ticks its session while it is showing. */
    private fun TestApp.runOutTheCountdown() {
        val session = takeover!!
        advance(minutes(5))
        session.tick()
        advance(seconds(2))
        session.tick()
    }

    @Test
    fun `an automatic finish counts as Done`() = appTest(finishing) {
        alarm()
        openTakeover(finishing, byPerson = false)
        runOutTheCountdown()
        assertNull(takeover)
        assertEquals(emptyMap(), platform.shade)
        assertEquals(emptySet(), ringing)
        assertEquals(listOf(Outcome.FIRED, Outcome.COMPLETED), outcomes(finishing))
    }

    // MARK: The rating request

    @Test
    fun `a rating is asked for a moment after a person's Done`() = appTest(tilt) {
        model.answerTakeover(takeoverInApp(), TakeoverAction.COMPLETE)
        backToApp()
        assertEquals(0, ratingRequests)
        advance(seconds(2))
        assertEquals(1, ratingRequests)
        assertNotNull(lastRatingRequest)
    }

    @Test
    fun `a rating request that never reached the store does not count`() = appTest(tilt) {
        isStoreReachable = false
        model.answerTakeover(takeoverInApp(), TakeoverAction.COMPLETE)
        backToApp()
        advance(seconds(2))
        assertEquals(1, ratingRequests)
        assertNull(lastRatingRequest)
    }

    @Test
    fun `no rating is asked for after anything else`() {
        val ways = mapOf<String, TestApp.() -> Unit>(
            "Snooze" to { model.answerTakeover(takeover!!, TakeoverAction.SNOOZE) },
            "Done in the shade" to { model.respond(finishing.id, NoteResponse.COMPLETE) },
            "an automatic finish" to { runOutTheCountdown() },
            "a preview" to {
                model.preview(finishing)
                model.answerTakeover(takeover!!, TakeoverAction.COMPLETE)
            },
        )
        for ((way, close) in ways) {
            appTest(finishing) {
                takeoverInApp()
                close()
                assertNull(takeover, way)
                backToApp()
                advance(seconds(2))
                assertEquals(0, ratingRequests, way)
            }
        }
    }

    @Test
    fun `no rating is asked for while another takeover is queued`() = appTest(tilt, stand) {
        model.answerTakeover(takeoverInApp(), TakeoverAction.COMPLETE)
        assertNotNull(takeover)
        backToApp()
        advance(seconds(2))
        assertEquals(0, ratingRequests)
    }

    @Test
    fun `no rating is asked for if the moment has passed`() {
        val interruptions = mapOf<String, TestApp.() -> Unit>(
            "the app was left" to { leaveApp() },
            "a card came up" to { model.preview(subtle) },
            "a takeover came up" to { model.preview(stand) },
        )
        for ((name, interrupt) in interruptions) {
            appTest(tilt) {
                model.answerTakeover(takeoverInApp(), TakeoverAction.COMPLETE)
                backToApp()
                interrupt()
                advance(seconds(2))
                assertEquals(0, ratingRequests, name)
            }
        }
    }
}
