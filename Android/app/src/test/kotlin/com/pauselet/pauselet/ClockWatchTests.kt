package com.pauselet.pauselet

import com.pauselet.pauselet.delivery.ClockWatch.Reading
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class ClockWatchTests {
    private val before = Reading(boot = 7, gapMillis = 1_000_000_000)

    private fun movedBy(seconds: Long) =
        before.copy(gapMillis = before.gapMillis + seconds * 1000).movementSince(before)

    @Test
    fun `a correction or a change of format does not count as moved`() {
        for (seconds in listOf(0L, 1, -1, 45, -45)) assertEquals(Duration.ZERO, movedBy(seconds))
    }

    @Test
    fun `a clock that was moved says how far`() {
        for (count in listOf(3600L, -3600, 90)) assertEquals(seconds(count), movedBy(count))
    }

    @Test
    fun `with nothing to compare against it does not count as moved`() {
        assertEquals(Duration.ZERO, before.movementSince(null))
        assertEquals(Duration.ZERO, Reading(boot = 8, gapMillis = 0).movementSince(before))
    }
}
