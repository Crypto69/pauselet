package com.pauselet.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Calendar plumbing shared by the scheduler and quiet hours: turning an
 * instant into a local day and materialising "this day at HH:MM" as an
 * instant, daylight-saving changes included.
 */
object CalendarMath {
    fun dayOf(instant: Instant, zone: ZoneId): LocalDate = instant.atZone(zone).toLocalDate()

    /**
     * The instant at [hour]:[minute] on [day], or `null` for values no day
     * can contain.
     *
     * Apple's `Calendar.date(bySettingHour:)` returns the first instant after
     * a daylight-saving gap for a time the clocks skipped, and the earlier of
     * two moments for a time they repeat. `java.time` shifts a gap time
     * forward by the gap's length instead, which would put a 02:30 reminder
     * half an hour behind the Mac on spring-forward day.
     */
    fun slotAt(day: LocalDate, hour: Int, minute: Int, zone: ZoneId): Instant? {
        if (hour !in 0..23 || minute !in 0..59) return null
        val local = day.atTime(hour, minute)
        val transition = zone.rules.getTransition(local)
        if (transition != null && transition.isGap) return transition.instant
        return local.atZone(zone).withEarlierOffsetAtOverlap().toInstant()
    }

    /**
     * Apple `Calendar` weekday numbering (1 = Sunday ... 7 = Saturday), which
     * is what the persisted data uses.
     */
    fun weekday(day: LocalDate): Int = day.dayOfWeek.value % 7 + 1

    fun daysBetween(from: LocalDate, to: LocalDate): Int = ChronoUnit.DAYS.between(from, to).toInt()

    fun minuteOfDay(instant: Instant, zone: ZoneId): Int {
        val time = instant.atZone(zone)
        return time.hour * 60 + time.minute
    }
}

/**
 * The instant rounded to a whole second, matching the on-disk precision.
 * Mirrors Swift's `rounded()`: half-seconds round away from zero.
 */
fun Instant.roundedToSecond(): Instant {
    val roundsUp = if (epochSecond >= 0) nano >= 500_000_000 else nano > 500_000_000
    return Instant.ofEpochSecond(if (roundsUp) epochSecond + 1 else epochSecond)
}
