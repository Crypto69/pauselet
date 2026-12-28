package com.pauselet.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

val UTC: ZoneId = ZoneId.of("UTC")

/** A local wall-clock moment in [zone]. Mirrors the Swift tests' `date(...)`. */
fun date(
    year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0,
    zone: ZoneId = UTC,
): Instant = LocalDateTime.of(year, month, day, hour, minute, second).atZone(zone).toInstant()

fun epoch(seconds: Long): Instant = Instant.ofEpochSecond(seconds)

fun seconds(count: Long): Duration = Duration.ofSeconds(count)
fun minutes(count: Long): Duration = Duration.ofMinutes(count)
fun hours(count: Long): Duration = Duration.ofHours(count)

/**
 * Records what the engine asked to present, so tests can assert on
 * user-visible behaviour rather than internal state alone.
 */
class RecordingPresenter : ReminderPresenting {
    val presented = mutableListOf<Reminder>()
    var dismissAllCount = 0
        private set

    /** Advance warnings, as (reminder title, takeover moment). */
    val warnings = mutableListOf<Pair<String, Instant>>()

    override fun present(reminder: Reminder, settings: Settings) {
        presented += reminder
    }

    override fun presentWarning(reminder: Reminder, takeoverAt: Instant, settings: Settings) {
        warnings += reminder.title to takeoverAt
    }

    override fun dismissAll() {
        dismissAllCount += 1
    }
}

/** An engine on a hand-driven clock, with everything a test may want to look at. */
class EngineFixture(
    reminders: List<Reminder> = emptyList(),
    settings: Settings = Settings(),
    now: Instant,
    zone: ZoneId = UTC,
    events: List<ReminderEvent> = emptyList(),
) {
    val store = InMemoryDataStore(
        AppData(reminders = reminders, settings = settings, events = events),
    )
    val clock = MutableDateProvider(now)
    val presenter = RecordingPresenter()
    val engine = ReminderEngine(store, clock, presenter) { zone }
}
