package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The "when" column of the History list.
 *
 * A static string relative to a moment the caller supplies ("2 min. ago",
 * "yesterday"). History is a record, not a stopwatch: the view refreshes
 * these labels once a minute, and a test can pin them against a fixed `now`.
 */
object HistoryTime {
    /**
     * [date] relative to [now], abbreviated so it fits a narrow column, in
     * the wording Apple's abbreviated relative formatter uses in English.
     *
     * Never in the future: the view passes the last minute tick as [now], and
     * an event recorded since then would otherwise read "in 40 sec.".
     */
    fun label(date: Instant, now: Instant = Instant.now()): String {
        val seconds = Duration.between(minOf(date, now), now).seconds
        val minutes = seconds / 60
        val hours = minutes / 60
        val days = hours / 24
        return when {
            seconds < 1 -> "now"
            minutes < 1 -> "$seconds sec. ago"
            hours < 1 -> "$minutes min. ago"
            days < 1 -> "$hours hr. ago"
            days == 1L -> "yesterday"
            days < 7 -> "$days days ago"
            days < 14 -> "last wk."
            days < 30 -> "${days / 7} wk. ago"
            days < 60 -> "last mo."
            days < 365 -> "${days / 30} mo. ago"
            days < 730 -> "last yr."
            else -> "${days / 365} yr. ago"
        }
    }

    /**
     * The exact moment, for the accessibility description, so the
     * abbreviation never hides when something actually happened.
     */
    fun exact(
        date: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = DateTimeFormatter
        .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale)
        .format(date.atZone(zone))

    /** The start of a History window [days] calendar days back from [now]. */
    fun windowStart(days: Int, now: Instant, zone: ZoneId): Instant =
        now.atZone(zone).minus(days.toLong(), ChronoUnit.DAYS).toInstant()
}
