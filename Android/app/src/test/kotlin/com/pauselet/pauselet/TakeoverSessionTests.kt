package com.pauselet.pauselet

import com.pauselet.core.Exercise
import com.pauselet.core.Reminder
import com.pauselet.core.Settings
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.TakeoverAction.COMPLETE
import com.pauselet.pauselet.TakeoverAction.SNOOZE
import com.pauselet.pauselet.delivery.SoundRoute
import com.pauselet.pauselet.delivery.Sounds
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** One takeover's countdown, its lock and its automatic finish. */
class TakeoverSessionTests {
    private var now = START
    private val played = mutableListOf<Pair<String, SoundRoute>>()
    private var finishes = 0

    private val chime = Sounds.COUNTDOWN_COMPLETE to SoundRoute.POLITE
    private val autoFinishing = critical().copy(autoFinish = true)

    private fun session(
        reminder: Reminder, isPreview: Boolean = false, settings: Settings = Settings(),
    ) = TakeoverSession(
        reminder, isPreview, settings, speech = null,
        play = { sound, route -> played += sound to route },
        clock = { now },
        onFinishedByItself = { finishes += 1 },
    )

    private fun TakeoverSession.tickAfter(duration: Duration) {
        now = now.plus(duration)
        tick()
    }

    private fun TakeoverSession.permitted() = TakeoverAction.entries.filter { permits(it) }

    // MARK: The countdown

    @Test
    fun `the countdown follows the clock, not the ticks`() {
        val session = session(critical())
        assertEquals(300, session.remaining.value)
        session.tickAfter(minutes(4))
        assertEquals(60, session.remaining.value)
        session.tickAfter(hours(1))
        assertEquals(0, session.remaining.value)
    }

    @Test
    fun `a second is counted until it is over`() {
        val session = session(critical())
        session.tickAfter(Duration.ofMillis(299_900))
        assertEquals(1, session.remaining.value)
        session.tickAfter(Duration.ofMillis(100))
        assertEquals(0, session.remaining.value)
    }

    @Test
    fun `it chimes once at zero`() {
        val session = session(critical())
        session.tickAfter(seconds(299))
        assertEquals(emptyList(), played)
        repeat(3) { session.tickAfter(seconds(1)) }
        assertEquals(listOf(chime), played)
    }

    @Test
    fun `no chime when the reminder or the app is silent`() {
        session(critical().copy(isSilent = true)).tickAfter(minutes(5))
        session(critical(), settings = Settings(soundEnabled = false)).tickAfter(minutes(5))
        assertEquals(emptyList(), played)
    }

    @Test
    fun `without a countdown nothing chimes or finishes`() {
        val session = session(autoFinishing.copy(activityDurationSeconds = null))
        assertFalse(session.hasCountdown)
        repeat(3) { session.tickAfter(minutes(5)) }
        assertEquals(emptyList(), played)
        assertEquals(0, finishes)
    }

    // MARK: Finishing by itself

    @Test
    fun `it finishes by itself, once, a moment after the chime`() {
        val session = session(autoFinishing)
        session.tickAfter(minutes(5))
        session.tickAfter(Duration.ofMillis(1400))
        assertEquals(listOf(chime), played)
        assertEquals(0, finishes)
        repeat(3) { session.tickAfter(Duration.ofMillis(200)) }
        assertEquals(1, finishes)
    }

    @Test
    fun `it waits for Done unless asked to finish by itself`() {
        val session = session(critical())
        repeat(3) { session.tickAfter(minutes(5)) }
        assertEquals(0, finishes)
    }

    @Test
    fun `it never closes on someone being coached`() {
        val stretch = Exercise(name = "Reach", reps = 5, holdSeconds = 120)
        val session = session(autoFinishing.copy(exercises = listOf(stretch)))
        session.coach.start(stretch.id)
        repeat(3) { session.tickAfter(minutes(5)) }
        assertEquals(0, finishes)
    }

    @Test
    fun `exercises nobody started do not hold it open`() {
        val session = session(autoFinishing.copy(exercises = listOf(Exercise(name = "Reach"))))
        session.tickAfter(minutes(5))
        session.tickAfter(seconds(2))
        assertEquals(1, finishes)
    }

    // MARK: The lock

    @Test
    fun `each level holds what it says until the countdown ends`() {
        val whileRunning = mapOf(
            null to listOf(COMPLETE, SNOOZE),
            TakeoverDismissal.ANYTIME to listOf(COMPLETE, SNOOZE),
            TakeoverDismissal.SNOOZE_ONLY to listOf(SNOOZE),
            TakeoverDismissal.LOCKED to emptyList(),
        )
        for ((level, permitted) in whileRunning) {
            val session = session(critical(dismissal = level))
            now = now.plusSeconds(299)
            assertEquals(permitted, session.permitted(), "$level, running")
            now = now.plusSeconds(1)
            assertEquals(listOf(COMPLETE, SNOOZE), session.permitted(), "$level, ended")
        }
    }

    @Test
    fun `without a countdown there is no lock`() {
        val session = session(critical(dismissal = TakeoverDismissal.LOCKED, countdown = null))
        assertTrue(session.permits(COMPLETE) && session.permits(SNOOZE))
    }

    @Test
    fun `a preview is never held`() {
        val session = session(critical(dismissal = TakeoverDismissal.LOCKED), isPreview = true)
        assertTrue(session.permits(COMPLETE) && session.permits(SNOOZE))
    }
}
