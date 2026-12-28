package com.pauselet.pauselet

import com.pauselet.core.Priority
import com.pauselet.core.QuietHours
import com.pauselet.core.Reminder
import com.pauselet.core.Schedule
import com.pauselet.core.Settings
import com.pauselet.pauselet.delivery.BootSnapshot
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** What may still ring between a restart and the first unlock. */
class BootSnapshotTests {
    private fun build(
        vararg reminders: Reminder, settings: Settings = Settings(), now: Instant = START,
    ) = BootSnapshot.build(reminders.toList(), settings, now, UTC)

    private fun fire(at: Instant, stamp: Instant = at, sound: String? = "Submarine") =
        BootSnapshot.Fire(UUID.randomUUID(), at, stamp, sound)

    @Test
    fun `only enabled Critical reminders are kept`() {
        val alarm = critical()
        val others = Priority.entries.filter { it != Priority.CRITICAL }.map { reminder(it) }
        val snapshot = build(alarm, critical().copy(isEnabled = false), *others.toTypedArray())
        assertEquals(setOf(alarm.id), snapshot.fires.map { it.reminderId }.toSet())
    }

    @Test
    fun `the fires of all reminders come in order and reach through the night`() {
        val fires = build(critical(), critical(schedule = Schedule.Interval(45))).fires
        assertEquals(march(9, 9, 45), fires.first().fireDate)
        assertEquals(fires.sortedBy { it.fireDate }, fires)
        assertTrue(fires.last().fireDate >= march(10, 0))
    }

    @Test
    fun `a night is covered even for a reminder every 20 minutes`() =
        assertTrue(
            build(critical(schedule = Schedule.Interval(20))).fires.last().fireDate >= march(10, 8),
        )

    @Test
    fun `frequent reminders never crowd out a daily one`() {
        val daily = critical(schedule = Schedule.DailyAt(23, 0, 1))
        val busy = List(20) { critical("Busy $it", schedule = Schedule.Interval(5)) }
        assertTrue(build(daily, *busy.toTypedArray()).fires.any { it.reminderId == daily.id })
    }

    @Test
    fun `nothing is kept while paused`() {
        assertEquals(emptyList(), build(critical(), settings = Settings(isPaused = true)).fires)
    }

    /** As an alarm: the reminder's sound, the default, or none, whatever the master switch says. */
    @Test
    fun `each fire carries the sound it would ring with`() {
        fun sound(reminder: Reminder) =
            build(reminder, settings = Settings(soundEnabled = false)).fires.first().sound
        assertEquals("Submarine", sound(critical()))
        assertEquals("Pulse", sound(critical().copy(soundName = "Pulse")))
        assertNull(sound(critical().copy(isSilent = true)))
    }

    /** The file can be read without the user's PIN. */
    @Test
    fun `no title or message is written down`() {
        val text = build(critical("Private title").copy(message = "Private message")).encode()
        assertFalse("Private" in text)
    }

    @Test
    fun `it reads back what was written`() {
        val snapshot = BootSnapshot(
            listOf(fire(march(9, 10)), fire(march(9, 11), stamp = march(9, 8), sound = null)),
        )
        assertEquals(snapshot, BootSnapshot.decode(snapshot.encode()))
        assertEquals(BootSnapshot(emptyList()), BootSnapshot.decode(""))
    }

    @Test
    fun `a damaged line costs only itself`() {
        val good = BootSnapshot(listOf(fire(march(9, 10))))
        val id = UUID.randomUUID()
        val text = "not a fire\n${good.encode()}\n$id|soon|1|Glass\nid|1|1|Glass\n$id|1"
        assertEquals(good, BootSnapshot.decode(text))
    }

    /** Switched on again after days, or left locked for longer than was written down. */
    @Test
    fun `after its last fire each reminder goes on as before`() {
        val often = critical(schedule = Schedule.Interval(20))
        val weekly = critical(schedule = Schedule.WeeklyAt(8, 0, setOf(2)))
        for (days in listOf(2L, 30, 400)) {
            val moment = START.plus(hours(days * 24)).plus(minutes(5))
            val next = build(often).next(after = moment)!!
            assertTrue(next.fireDate > moment, "$days")
            assertTrue(next.fireDate <= moment.plus(minutes(20)), "$days")
            val due = build(often).due(moment, moment.plus(hours(1)))
            assertEquals(3, due.size, "$days")
            assertEquals(due.map { it.fireDate }, due.map { it.stampDate })
        }
        val later = march(9, 9).plus(hours(24L * 7 * 100))
        assertEquals(march(9, 8).plus(hours(24L * 7 * 101)), build(weekly).next(later)?.fireDate)
    }

    @Test
    fun `quiet hours still hold in the days after the list ends`() {
        val quiet = Settings(
            quietHours = QuietHours(
                isEnabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0,
                allowsCritical = false,
            ),
        )
        val snapshot = build(critical(schedule = Schedule.Interval(30)), settings = quiet)
        val night = march(20, 22, 30)
        assertEquals(emptyList(), snapshot.due(night, night.plus(hours(8))))
        assertEquals(march(21, 7), snapshot.next(after = night)?.fireDate)
    }

    @Test
    fun `a fire is due once, from its own second on`() {
        val (first, second) = listOf(fire(march(9, 10)), fire(march(9, 11)))
        val snapshot = BootSnapshot(listOf(first, second)) // Of two reminders.
        assertEquals(emptyList(), snapshot.due(START, march(9, 9, 59)))
        assertEquals(listOf(first), snapshot.due(START, march(9, 10)))
        assertEquals(listOf(second), snapshot.due(march(9, 10), march(9, 11)))
        assertEquals(second, snapshot.next(after = march(9, 10)))
        assertNull(snapshot.next(after = march(9, 11)))
    }
}
