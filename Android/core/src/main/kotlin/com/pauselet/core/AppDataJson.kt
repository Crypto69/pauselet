package com.pauselet.core

import java.time.Instant
import java.util.TreeMap
import java.util.UUID
import kotlin.math.abs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The data file is not what any version of the app writes. */
class DataFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Encodes and decodes [AppData] in exactly the JSON dialect the Mac app's
 * Swift encoder produces, so one data file can be moved between a Mac, a PC
 * and a phone in any direction. Verified byte for byte against files the Mac
 * wrote (`GoldenFileTests`).
 *
 * The shape: two-space indentation with a space on *both* sides of the colon;
 * keys sorted by code point; empty containers as an open bracket, an empty
 * line and the closing bracket; dates as whole seconds since 1970; forward
 * slashes escaped, non-ASCII raw; UUIDs uppercase; Swift enums with payloads
 * as single-key objects; no trailing newline.
 *
 * The one deliberate deviation: Swift writes weekday *sets* in hash order,
 * which is random per process. This always writes them ascending.
 *
 * Decoding is tolerant exactly where the Swift decoder is (fields added after
 * 1.0 fall back to their defaults; unknown keys are ignored) and strict where
 * it is strict, so the engine's corrupt-file path engages rather than half
 * loading a file.
 */
object AppDataJson {

    // MARK: Encoding

    fun encode(data: AppData): ByteArray {
        val root = obj(
            "schemaVersion" to data.schemaVersion,
            "reminders" to data.reminders.map(::encode),
            "settings" to encode(data.settings),
            "events" to data.events.map(::encode),
        )
        return StringBuilder().also { write(it, root, 0) }.toString().toByteArray(Charsets.UTF_8)
    }

    /** A sorted object with the absent (`null`) fields left out, as Swift does. */
    private fun obj(vararg members: Pair<String, Any?>): TreeMap<String, Any> {
        val map = TreeMap<String, Any>()
        for ((key, value) in members) if (value != null) map[key] = value
        return map
    }

    private fun encode(reminder: Reminder) = obj(
        "id" to encode(reminder.id),
        "title" to reminder.title,
        "message" to reminder.message,
        "schedule" to encode(reminder.schedule),
        "priority" to reminder.priority.rawValue,
        "isEnabled" to reminder.isEnabled,
        "symbolName" to reminder.symbolName,
        "activityDurationSeconds" to reminder.activityDurationSeconds,
        "autoFinish" to reminder.autoFinish,
        "dismissal" to reminder.dismissal?.rawValue,
        "soundName" to reminder.soundName,
        "isSilent" to reminder.isSilent,
        "displaySeconds" to reminder.displaySeconds,
        "music" to encode(reminder.music),
        "exercises" to reminder.exercises?.map(::encode),
        "restBetweenExercisesSeconds" to reminder.restBetweenExercisesSeconds,
        "warningMinutes" to reminder.warningMinutes,
        "warningIsSilent" to reminder.warningIsSilent,
        "warningSoundName" to reminder.warningSoundName,
        "lastFiredAt" to reminder.lastFiredAt?.let(::encode),
        "lastAcknowledgedAt" to reminder.lastAcknowledgedAt?.let(::encode),
        "snoozedUntil" to reminder.snoozedUntil?.let(::encode),
        "createdAt" to encode(reminder.createdAt),
    )

    private fun encode(schedule: Schedule) = when (schedule) {
        is Schedule.Interval -> obj("interval" to obj("minutes" to schedule.minutes))
        is Schedule.DailyAt -> obj(
            "dailyAt" to obj(
                "hour" to schedule.hour,
                "minute" to schedule.minute,
                "dayInterval" to schedule.dayInterval,
            ),
        )
        is Schedule.WeeklyAt -> obj(
            "weeklyAt" to obj(
                "hour" to schedule.hour,
                "minute" to schedule.minute,
                "weekdays" to schedule.weekdays.sorted(),
            ),
        )
        is Schedule.TimedInterval -> {
            val hasEnd = schedule.endHour != null && schedule.endMinute != null
            obj(
                "timedInterval" to obj(
                    "minutes" to schedule.minutes,
                    "startHour" to schedule.startHour,
                    "startMinute" to schedule.startMinute,
                    "endHour" to schedule.endHour.takeIf { hasEnd },
                    "endMinute" to schedule.endMinute.takeIf { hasEnd },
                    "weekdays" to schedule.weekdays.sorted(),
                ),
            )
        }
    }

    private fun encode(music: MusicChoice) = when (music) {
        MusicChoice.None -> obj("none" to obj())
        MusicChoice.DefaultPlaylist -> obj("defaultPlaylist" to obj())
        is MusicChoice.Playlist -> obj("playlist" to obj("uri" to music.uri))
    }

    private fun encode(exercise: Exercise) = obj(
        "id" to encode(exercise.id),
        "name" to exercise.name,
        "instructions" to exercise.instructions,
        "sets" to exercise.sets,
        "reps" to exercise.reps,
        "holdSeconds" to exercise.holdSeconds,
        "restBetweenRepsSeconds" to exercise.restBetweenRepsSeconds,
        "restBetweenSetsSeconds" to exercise.restBetweenSetsSeconds,
    )

    private fun encode(settings: Settings) = obj(
        "quietHours" to obj(
            "isEnabled" to settings.quietHours.isEnabled,
            "startHour" to settings.quietHours.startHour,
            "startMinute" to settings.quietHours.startMinute,
            "endHour" to settings.quietHours.endHour,
            "endMinute" to settings.quietHours.endMinute,
            "allowsCritical" to settings.quietHours.allowsCritical,
        ),
        "isPaused" to settings.isPaused,
        "pausedUntil" to settings.pausedUntil?.let(::encode),
        "pausedAt" to settings.pausedAt?.let(::encode),
        "snoozeMinutes" to settings.snoozeMinutes,
        "subtleDisplaySeconds" to settings.subtleDisplaySeconds,
        "launchAtLogin" to settings.launchAtLogin,
        "showsNextReminderInMenuBar" to settings.showsNextReminderInMenuBar,
        "soundEnabled" to settings.soundEnabled,
        "defaultPlaylistURI" to settings.defaultPlaylistUri,
        "musicEnabled" to settings.musicEnabled,
        "musicVolume" to settings.musicVolume,
        "voiceCoachEnabled" to settings.voiceCoachEnabled,
        "voiceCoachVoiceIdentifier" to settings.voiceCoachVoiceIdentifier,
        "voiceCoachRate" to settings.voiceCoachRate,
        "aiImportEnabled" to settings.aiImportEnabled,
        "aiImportModel" to settings.aiImportModel,
    )

    private fun encode(event: ReminderEvent) = obj(
        "id" to encode(event.id),
        "reminderID" to encode(event.reminderId),
        "reminderTitle" to event.reminderTitle,
        "date" to encode(event.date),
        "outcome" to event.outcome.rawValue,
    )

    private fun encode(id: UUID): String = id.toString().uppercase()

    private fun encode(date: Instant): Long = date.roundedToSecond().epochSecond

    // MARK: Writer

    private fun write(out: StringBuilder, value: Any, depth: Int) {
        when (value) {
            is Map<*, *> -> writeContainer(out, '{', '}', value.entries, depth) { (key, member) ->
                writeString(out, key as String)
                out.append(" : ")
                write(out, member!!, depth + 1)
            }
            is List<*> -> writeContainer(out, '[', ']', value, depth) { write(out, it!!, depth + 1) }
            is String -> writeString(out, value)
            else -> out.append(value) // Whole numbers and booleans.
        }
    }

    private fun <T> writeContainer(
        out: StringBuilder, open: Char, close: Char, items: Collection<T>, depth: Int,
        writeItem: (T) -> Unit,
    ) {
        out.append(open).append('\n')
        items.forEachIndexed { index, item ->
            if (index > 0) out.append(",\n")
            indent(out, depth + 1)
            writeItem(item)
        }
        out.append('\n')
        indent(out, depth)
        out.append(close)
    }

    private fun indent(out: StringBuilder, depth: Int) {
        repeat(depth) { out.append("  ") }
    }

    private fun writeString(out: StringBuilder, value: String) {
        out.append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '/' -> out.append("\\/")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c < ' ') {
                    out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(c)
                }
            }
        }
        out.append('"')
    }

    // MARK: Decoding

    /** @throws DataFormatException for anything that is not a data file. */
    fun decode(raw: ByteArray): AppData {
        // Tolerate a UTF-8 BOM, which a Windows editor easily adds. Refusing
        // it would replace the user's reminders with the starter set: far too
        // high a price for three invisible bytes.
        val text = raw.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        try {
            val root = Json.parseToJsonElement(text).asObject("file")
            return AppData(
                schemaVersion = root.int("schemaVersion"),
                reminders = root.required("reminders").asArray("reminders").map {
                    decodeReminder(it.asObject("reminder"))
                },
                settings = decodeSettings(root.required("settings").asObject("settings")),
                events = root.required("events").asArray("events").map {
                    decodeEvent(it.asObject("event"))
                },
            )
        } catch (error: SerializationException) {
            throw DataFormatException("Not valid JSON", error)
        } catch (error: StackOverflowError) {
            throw DataFormatException("Nested too deeply", error)
        }
    }

    private fun decodeReminder(o: JsonObject) = Reminder(
        id = o.uuid("id"),
        title = o.string("title"),
        message = o.string("message"),
        schedule = decodeSchedule(o.required("schedule").asObject("schedule")),
        priority = o.string("priority").let {
            Priority.fromRaw(it) ?: throw DataFormatException("Unknown priority '$it'")
        },
        isEnabled = o.bool("isEnabled"),
        symbolName = o.string("symbolName"),
        activityDurationSeconds = o.optionalInt("activityDurationSeconds"),
        autoFinish = o.optionalBool("autoFinish"),
        dismissal = TakeoverDismissal.fromRaw(o.optionalString("dismissal")),
        soundName = o.optionalString("soundName"),
        isSilent = o.optionalBool("isSilent"),
        displaySeconds = o.optionalInt("displaySeconds"),
        // Lenient, so a file written before the music feature still loads.
        music = o.optional("music")?.let { decodeMusic(it.asObject("music")) } ?: MusicChoice.None,
        exercises = o.optional("exercises")?.asArray("exercises")?.map {
            decodeExercise(it.asObject("exercise"))
        },
        restBetweenExercisesSeconds = o.optionalInt("restBetweenExercisesSeconds"),
        warningMinutes = o.optionalInt("warningMinutes"),
        warningIsSilent = o.optionalBool("warningIsSilent"),
        warningSoundName = o.optionalString("warningSoundName"),
        lastFiredAt = o.optionalDate("lastFiredAt"),
        lastAcknowledgedAt = o.optionalDate("lastAcknowledgedAt"),
        snoozedUntil = o.optionalDate("snoozedUntil"),
        createdAt = o.date("createdAt"),
    )

    private fun decodeSchedule(o: JsonObject): Schedule {
        o.optional("interval")?.asObject("interval")?.let {
            return Schedule.Interval(it.int("minutes"))
        }
        o.optional("dailyAt")?.asObject("dailyAt")?.let {
            return Schedule.DailyAt(it.int("hour"), it.int("minute"), it.int("dayInterval"))
        }
        o.optional("weeklyAt")?.asObject("weeklyAt")?.let {
            return Schedule.WeeklyAt(it.int("hour"), it.int("minute"), it.weekdays())
        }
        o.optional("timedInterval")?.asObject("timedInterval")?.let {
            val endHour = it.optionalInt("endHour")
            val endMinute = it.optionalInt("endMinute")
            val hasEnd = endHour != null && endMinute != null
            return Schedule.TimedInterval(
                it.int("minutes"), it.int("startHour"), it.int("startMinute"),
                endHour.takeIf { hasEnd }, endMinute.takeIf { hasEnd }, it.weekdays(),
            )
        }
        throw DataFormatException("Unrecognised schedule kind")
    }

    private fun decodeMusic(o: JsonObject): MusicChoice = when {
        "none" in o -> MusicChoice.None
        "defaultPlaylist" in o -> MusicChoice.DefaultPlaylist
        "playlist" in o ->
            MusicChoice.Playlist(o.required("playlist").asObject("playlist").string("uri"))
        else -> throw DataFormatException("Unrecognised music kind")
    }

    /** Lenient only for the timing keys, which were added after the others. */
    private fun decodeExercise(o: JsonObject) = Exercise(
        id = o.uuid("id"),
        name = o.string("name"),
        instructions = o.string("instructions"),
        sets = o.int("sets"),
        reps = o.int("reps"),
        holdSeconds = o.optionalInt("holdSeconds") ?: 0,
        restBetweenRepsSeconds = o.optionalInt("restBetweenRepsSeconds") ?: 0,
        restBetweenSetsSeconds = o.optionalInt("restBetweenSetsSeconds") ?: 0,
    )

    private fun decodeSettings(o: JsonObject): Settings {
        val quiet = o.required("quietHours").asObject("quietHours")
        return Settings(
            quietHours = QuietHours(
                isEnabled = quiet.bool("isEnabled"),
                startHour = quiet.int("startHour"),
                startMinute = quiet.int("startMinute"),
                endHour = quiet.int("endHour"),
                endMinute = quiet.int("endMinute"),
                allowsCritical = quiet.bool("allowsCritical"),
            ),
            isPaused = o.bool("isPaused"),
            pausedUntil = o.optionalDate("pausedUntil"),
            pausedAt = o.optionalDate("pausedAt"),
            snoozeMinutes = o.int("snoozeMinutes"),
            subtleDisplaySeconds = o.int("subtleDisplaySeconds"),
            launchAtLogin = o.bool("launchAtLogin"),
            showsNextReminderInMenuBar = o.bool("showsNextReminderInMenuBar"),
            soundEnabled = o.bool("soundEnabled"),
            defaultPlaylistUri = o.optionalString("defaultPlaylistURI"),
            musicEnabled = o.optionalBool("musicEnabled") ?: true,
            musicVolume = o.optionalInt("musicVolume") ?: 55,
            voiceCoachEnabled = o.optionalBool("voiceCoachEnabled") ?: false,
            voiceCoachVoiceIdentifier = o.optionalString("voiceCoachVoiceIdentifier"),
            voiceCoachRate = o.optionalInt("voiceCoachRate") ?: 45,
            aiImportEnabled = o.optionalBool("aiImportEnabled") ?: false,
            aiImportModel = o.optionalString("aiImportModel"),
        )
    }

    private fun decodeEvent(o: JsonObject) = ReminderEvent(
        id = o.uuid("id"),
        reminderId = o.uuid("reminderID"),
        reminderTitle = o.string("reminderTitle"),
        date = o.date("date"),
        outcome = o.string("outcome").let {
            ReminderEvent.Outcome.fromRaw(it) ?: throw DataFormatException("Unknown outcome '$it'")
        },
    )

    // MARK: Accessors

    private fun JsonElement.asObject(name: String): JsonObject =
        this as? JsonObject ?: throw DataFormatException("$name is not an object")

    private fun JsonElement.asArray(name: String): JsonArray =
        this as? JsonArray ?: throw DataFormatException("$name is not an array")

    private fun JsonObject.optional(name: String): JsonElement? =
        get(name).takeIf { it != JsonNull }

    private fun JsonObject.required(name: String): JsonElement =
        optional(name) ?: throw DataFormatException("Missing required field '$name'")

    private fun JsonObject.optionalString(name: String): String? = optional(name)?.let {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
            ?: throw DataFormatException("$name is not a string")
    }

    private fun JsonObject.string(name: String): String =
        optionalString(name) ?: throw DataFormatException("Missing required field '$name'")

    private fun JsonObject.optionalBool(name: String): Boolean? = optional(name)?.let {
        when ((it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.content) {
            "true" -> true
            "false" -> false
            else -> throw DataFormatException("$name is not true or false")
        }
    }

    private fun JsonObject.bool(name: String): Boolean =
        optionalBool(name) ?: throw DataFormatException("Missing required field '$name'")

    private fun JsonElement.number(name: String): Double =
        (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
            ?.takeIf { it.isFinite() } ?: throw DataFormatException("$name is not a number")

    /**
     * A whole number. One past Int's range, which only a hand-edited file
     * holds, is clamped rather than refused: the Mac loads it, and refusing
     * would cost the user every reminder in the file.
     */
    private fun JsonElement.wholeNumber(name: String): Int {
        val value = number(name)
        if (value % 1.0 != 0.0) throw DataFormatException("$name is not a whole number")
        return value.toInt()
    }

    private fun JsonObject.optionalInt(name: String): Int? = optional(name)?.wholeNumber(name)

    private fun JsonObject.int(name: String): Int = required(name).wholeNumber(name)

    private fun JsonObject.weekdays(): Set<Int> =
        required("weekdays").asArray("weekdays").map { it.wholeNumber("weekday") }.toSet()

    private fun JsonObject.uuid(name: String): UUID {
        val text = string(name)
        // `UUID.fromString` also accepts "1-1-1-1-1"; no app writes that.
        if (text.length != 36) throw DataFormatException("$name is not a UUID")
        return try {
            UUID.fromString(text)
        } catch (error: IllegalArgumentException) {
            throw DataFormatException("$name is not a UUID", error)
        }
    }

    /** Whole seconds since 1970, rounding as the Swift decoder does. */
    private fun JsonObject.optionalDate(name: String): Instant? = optional(name)?.let {
        val seconds = it.number(name)
        if (abs(seconds) > MAX_SECONDS) throw DataFormatException("$name is not a date")
        val whole = seconds.toLong()
        val roundsAway = abs(seconds - whole) >= 0.5
        Instant.ofEpochSecond(if (roundsAway) whole + (if (seconds < 0) -1 else 1) else whole)
    }

    private fun JsonObject.date(name: String): Instant =
        optionalDate(name) ?: throw DataFormatException("Missing required field '$name'")

    /** Year 9999, comfortably inside every calendar calculation. */
    private const val MAX_SECONDS = 253_402_300_799.0
}
