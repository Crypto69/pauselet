package com.pauselet.pauselet

import com.pauselet.core.Priority
import com.pauselet.core.QuietHours
import com.pauselet.core.Reminder
import com.pauselet.core.Schedule
import com.pauselet.core.Settings
import com.pauselet.pauselet.delivery.WakePlan
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** When Android is asked to wake the app. */
class WakePlanTests {
    private val nights = QuietHours(isEnabled = true, startHour = 22, endHour = 7)

    private fun plan(
        vararg reminders: Reminder, settings: Settings = Settings(), now: Instant = START,
    ) = WakePlan.build(reminders.toList(), settings, now, UTC)

    /** Every 50 minutes from 05:45, warned about five minutes ahead. */
    private val warned = critical(
        schedule = Schedule.TimedInterval(50, 5, 45, 13, 0, WEEKDAYS),
    ).copy(warningMinutes = 5, createdAt = march(9, 5))

    // MARK: Which alarm carries what

    @Test
    fun `important and critical are urgent, the rest gentle`() {
        for (priority in Priority.entries) {
            val plan = plan(reminder(priority))
            val fires = listOf(march(9, 10), march(9, 11))
            val isUrgent = priority >= Priority.IMPORTANT
            assertEquals(if (isUrgent) fires else emptyList(), plan.urgent, "$priority")
            assertEquals(if (isUrgent) emptyList() else fires, plan.gentle, "$priority")
        }
    }

    @Test
    fun `the soonest two moments are armed, and a shared one counts once`() {
        val plan = plan(
            reminder(Priority.IMPORTANT, schedule = Schedule.Interval(60)),
            reminder(Priority.CRITICAL, schedule = Schedule.Interval(30)),
            reminder(Priority.CRITICAL, schedule = Schedule.Interval(30)),
        )
        assertEquals(listOf(march(9, 9, 30), march(9, 10)), plan.urgent)
    }

    /** Frequent quiet reminders must not push an alarm out of the plan. */
    @Test
    fun `gentle reminders never crowd out an urgent one`() {
        val busy = Array(20) { reminder(Priority.NORMAL, schedule = Schedule.Interval(5)) }
        val daily = critical(schedule = Schedule.DailyAt(20, 0, 1))
        assertEquals(march(9, 20), plan(*busy, daily).urgent.first())
    }

    @Test
    fun `something overdue is woken for at once, but never in the past`() {
        val now = march(9, 12)
        val first = plan(critical(), now = now).urgent.first()
        assertTrue(first > now && first <= now.plusSeconds(5), "$first")
    }

    // MARK: Warnings

    @Test
    fun `a warning gets an alarm of its own`() {
        assertEquals(
            listOf(march(9, 5, 40), march(9, 5, 45)), plan(warned, now = march(9, 5)).urgent,
        )
    }

    @Test
    fun `a warning whose moment has passed is not woken for again`() {
        assertEquals(
            listOf(march(9, 5, 45), march(9, 6, 30)), plan(warned, now = march(9, 5, 43)).urgent,
        )
    }

    // MARK: Schedules and state

    @Test
    fun `wall-clock schedules wake at their slots`() {
        val cases = mapOf(
            Schedule.WeeklyAt(7, 30, setOf(2, 4)) to listOf(march(11, 7, 30), march(16, 7, 30)),
            Schedule.DailyAt(17, 0, 1) to listOf(march(9, 17), march(10, 17)),
            Schedule.DailyAt(17, 0, 2) to listOf(march(9, 17), march(11, 17)),
            Schedule.TimedInterval(50, 5, 40, 13, 0, WEEKDAYS) to
                listOf(march(9, 9, 50), march(9, 10, 40)),
        )
        for ((schedule, expected) in cases) {
            assertEquals(expected, plan(critical(schedule = schedule)).urgent, schedule.summary)
        }
    }

    @Test
    fun `a snooze decides the next wake-up`() {
        val snoozed = critical(schedule = Schedule.WeeklyAt(7, 30, setOf(3)))
            .copy(snoozedUntil = march(9, 9, 5))
        assertEquals(march(9, 9, 5), plan(snoozed).urgent.first())
    }

    @Test
    fun `a slot used up by an early Done is not woken for`() {
        val done = critical(schedule = Schedule.DailyAt(17, 0, 1)).copy(lastFiredAt = march(9, 17))
        assertEquals(march(10, 17), plan(done).urgent.first())
    }

    @Test
    fun `nothing is armed for a disabled reminder or during an open-ended pause`() {
        assertEquals(WakePlan(), plan(critical().copy(isEnabled = false)))
        assertEquals(
            WakePlan(),
            plan(critical(), reminder(Priority.NORMAL), settings = Settings(isPaused = true)),
        )
    }

    @Test
    fun `nothing is armed before a timed pause ends`() {
        val settings = Settings(isPaused = true, pausedAt = START, pausedUntil = march(9, 12))
        val daily = critical(schedule = Schedule.DailyAt(10, 0, 1))
        val plan = plan(daily, critical(), settings = settings)
        assertTrue(plan.urgent.isNotEmpty() && plan.urgent.all { it >= march(9, 12) }, "$plan")
    }

    @Test
    fun `quiet hours hold a repeating reminder until they end`() {
        val late = reminder(Priority.NORMAL).copy(createdAt = march(9, 21, 30))
        val plan = plan(late, settings = Settings(quietHours = nights), now = march(9, 21, 30))
        assertEquals(march(10, 7), plan.gentle.first())
    }

    @Test
    fun `quiet hours silence a nightly alarm only when Critical respects them`() {
        val nightly = critical(schedule = Schedule.DailyAt(23, 0, 1))
        val piercing = plan(nightly, settings = Settings(quietHours = nights))
        val held = plan(
            nightly, settings = Settings(quietHours = nights.copy(allowsCritical = false)),
        )
        assertEquals(march(9, 23), piercing.urgent.first())
        assertEquals(emptyList(), held.urgent)
    }
}
