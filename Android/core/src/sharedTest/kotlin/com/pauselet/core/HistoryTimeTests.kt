package com.pauselet.core

import java.time.Duration
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The History list's "when" labels, pinned against a fixed `now`, which is the
 * point of computing them rather than letting the view tick them.
 */
class HistoryTimeTests {
    private val now = epoch(1_770_000_000)

    private fun label(ago: Duration): String = HistoryTime.label(now.minus(ago), now)

    /**
     * The shape is pinned rather than the spelling, as in the Swift suite: the
     * count, the unit's first letter, "ago", and short enough for the column.
     */
    @Test
    fun labelsAreRelativeAndAbbreviated() {
        val cases = listOf(
            Triple(seconds(30), "30", 's'),
            Triple(minutes(5), "5", 'm'),
            Triple(hours(23), "23", 'h'),
            Triple(hours(48), "2", 'd'),
        )
        for ((ago, count, unit) in cases) {
            val label = label(ago)
            assertTrue(label.startsWith(count), label)
            assertTrue(label.endsWith("ago"), label)
            assertEquals(unit, label.drop(count.length).firstOrNull { it != ' ' }, label)
            assertTrue(label.length <= 12, label)
        }
    }

    @Test
    fun theNamedStyleSaysYesterdayAndNow() {
        assertEquals("yesterday", label(hours(24)))
        assertEquals("now", label(Duration.ZERO))
    }

    /**
     * The same date gives the same label for the same `now`: nothing in the
     * formatter reads the wall clock, so the view's minute refresh is the only
     * thing that moves it.
     */
    @Test
    fun labelIsAFunctionOfNowAlone() {
        val date = now.minusSeconds(90)
        assertEquals(HistoryTime.label(date, now), HistoryTime.label(date, now))
        assertNotEquals(
            HistoryTime.label(date, now), HistoryTime.label(date, now.plusSeconds(3600)),
        )
    }

    /**
     * The views pass the last minute tick as `now`; an event recorded since
     * then is "now", never "in 40 sec.".
     */
    @Test
    fun aDateAfterNowIsNeverInTheFuture() {
        val label = HistoryTime.label(now.plusSeconds(40), now)
        assertFalse(label.startsWith("in "), label)
        assertEquals(HistoryTime.label(now, now), label)
    }

    @Test
    fun exactMomentForTheTooltip() {
        val exact = HistoryTime.exact(now, locale = Locale.US)
        assertTrue("2026" in exact, exact)
        assertTrue(":" in exact, "carries the time of day: $exact")
    }
}
