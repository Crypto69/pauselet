package com.pauselet.core

import java.io.File
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The exercise list on a reminder: what it means, how the editor tidies it,
 * and (the part that matters for file interchange) that the encoder writes
 * exactly the bytes the Mac's does.
 */
class ExerciseTests {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    // MARK: - Model

    @Test
    fun summaryFormatsSetsAndReps() {
        assertEquals("3 × 10", Exercise(name = "Squats", sets = 3, reps = 10).summary)
        assertEquals(
            "3 × 10 · hold 5 s",
            Exercise(name = "Chin tucks", sets = 3, reps = 10, holdSeconds = 5).summary,
        )
    }

    @Test
    fun validationRequiresANameAndPositiveCounts() {
        assertTrue(Exercise(name = "Squats").isValid)
        assertFalse(Exercise(name = "   ").isValid)
        assertFalse(Exercise(name = "Squats", sets = 0).isValid)
        assertFalse(Exercise(name = "Squats", reps = 0).isValid)
    }

    @Test
    fun validationRejectsNegativeTiming() {
        assertTrue(Exercise(name = "Squats", holdSeconds = 0).isValid)
        assertFalse(Exercise(name = "Squats", holdSeconds = -1).isValid)
        assertFalse(Exercise(name = "Squats", restBetweenRepsSeconds = -1).isValid)
        assertFalse(Exercise(name = "Squats", restBetweenSetsSeconds = -1).isValid)
    }

    @Test
    fun hasHoldMeansAHoldTime() {
        assertFalse(Exercise(name = "Squats").hasHold)
        assertFalse(Exercise(name = "Squats", restBetweenRepsSeconds = 10).hasHold)
        assertTrue(Exercise(name = "Chin tucks", holdSeconds = 5).hasHold)
    }

    @Test
    fun normalizationClampsTimingIntoRange() {
        val kept = assertNotNull(
            Exercise.normalized(
                listOf(
                    Exercise(
                        name = "Squats", holdSeconds = -5,
                        restBetweenRepsSeconds = 10_000, restBetweenSetsSeconds = 30,
                    ),
                ),
            ),
        )

        assertEquals(0, kept[0].holdSeconds, "A negative hold is untimed, not dropped")
        assertEquals(Exercise.restRange.last, kept[0].restBetweenRepsSeconds)
        assertEquals(30, kept[0].restBetweenSetsSeconds)
    }

    @Test
    fun normalizationCollapsesAnEmptyListToNull() {
        assertNull(Exercise.normalized(emptyList()))
        assertNull(
            Exercise.normalized(listOf(Exercise(name = ""), Exercise(name = "x", sets = 0))),
        )
    }

    @Test
    fun normalizationTrimsNamesAndUnifiesLineEndings() {
        val id = UUID.randomUUID()
        val typed = Exercise(
            id = id,
            name = "  Squats ",
            instructions = "Feet apart.\r\nLower slowly.\rHold.  ",
        )

        val kept = assertNotNull(Exercise.normalized(listOf(typed)))

        assertEquals(1, kept.size)
        assertEquals(id, kept[0].id)
        assertEquals("Squats", kept[0].name)
        assertEquals("Feet apart.\nLower slowly.\nHold.", kept[0].instructions)
    }

    @Test
    fun reminderWithoutExercisesIsNotAnExerciseReminder() {
        val plain = Reminder(title = "Water", schedule = Schedule.Interval(60))
        assertFalse(plain.isExercise)
        assertNull(plain.exerciseSummary)

        val empty = plain.copy(exercises = emptyList())
        assertFalse(empty.isExercise)
        assertNull(empty.exerciseSummary)
    }

    @Test
    fun reminderWithExercisesReportsASummary() {
        val physio = Reminder(
            title = "Physio",
            schedule = Schedule.Interval(60),
            exercises = listOf(
                Exercise(name = "Squats", sets = 3, reps = 10),
                Exercise(name = "Wall Push-ups", sets = 2, reps = 15),
            ),
        )
        assertTrue(physio.isExercise)
        assertEquals("2 exercises · 5 sets", physio.exerciseSummary)

        val single = physio.copy(exercises = listOf(Exercise(name = "Plank", sets = 1, reps = 1)))
        assertEquals("1 exercise · 1 set", single.exerciseSummary)
    }

    @Test
    fun starterSetContainsNoExerciseReminders() {
        assertTrue(DefaultReminders.starterSet().none { it.isExercise })
    }

    // MARK: - Persistence

    /**
     * Adding the field must not make an existing install fail to decode.
     * [ReminderEngine] reacts to a decode failure by falling back to the
     * starter set, which would silently wipe every reminder the user has.
     */
    @Test
    fun dataWrittenBeforeExercisesExistedStillDecodes() {
        val data = decode(
            legacyFile(
                """
                {
                  "id": "9E1B4A2C-1F3D-4B5E-8A7C-0D2E3F4A5B6C",
                  "title": "Tilt Back",
                  "message": "Tilt your chair back.",
                  "schedule": { "interval": { "minutes": 60 } },
                  "priority": "critical",
                  "isEnabled": true,
                  "symbolName": "figure.seated.side",
                  "music": { "none": {} },
                  "createdAt": 1700000000
                }
                """,
            ),
        )

        assertEquals(1, data.reminders.size)
        assertNull(data.reminders[0].exercises)
        assertFalse(data.reminders[0].isExercise)
    }

    @Test
    fun exercisesDecodeFromRawJson() {
        val data = decode(
            legacyFile(
                """
                {
                  "id": "9E1B4A2C-1F3D-4B5E-8A7C-0D2E3F4A5B6C",
                  "title": "Physio",
                  "message": "",
                  "schedule": { "interval": { "minutes": 60 } },
                  "priority": "critical",
                  "isEnabled": true,
                  "symbolName": "dumbbell.fill",
                  "music": { "none": {} },
                  "exercises": [
                    { "id": "11111111-aaaa-bbbb-cccc-dddddddddddd", "name": "Squats",
                      "instructions": "Line one.\nLine 2\/3.", "sets": 3, "reps": 10 },
                    { "id": "22222222-aaaa-bbbb-cccc-dddddddddddd", "name": "Bridge",
                      "instructions": "", "sets": 2, "reps": 12 }
                  ],
                  "createdAt": 1700000000
                }
                """,
            ),
        )
        val reminder = data.reminders.first()
        val exercises = assertNotNull(reminder.exercises)

        assertTrue(reminder.isExercise)
        assertEquals(2, exercises.size)
        assertEquals(UUID.fromString("11111111-aaaa-bbbb-cccc-dddddddddddd"), exercises[0].id)
        assertEquals("Squats", exercises[0].name)
        assertEquals("Line one.\nLine 2/3.", exercises[0].instructions)
        assertEquals(3, exercises[0].sets)
        assertEquals(10, exercises[0].reps)
        assertEquals("Bridge", exercises[1].name)
        assertEquals(12, exercises[1].reps)
        // Written before the timing fields existed: untimed, not a decode error.
        assertEquals(0, exercises[0].holdSeconds)
        assertEquals(0, exercises[0].restBetweenRepsSeconds)
        assertEquals(0, exercises[0].restBetweenSetsSeconds)
        assertFalse(exercises[0].hasHold)
    }

    @Test
    fun exercisesRoundTripThroughTheStore() {
        val store = FileDataStore(dataFile())

        val original = AppData(
            reminders = listOf(
                Reminder(
                    title = "Physio",
                    schedule = Schedule.Interval(45),
                    priority = Priority.CRITICAL,
                    exercises = listOf(
                        Exercise(
                            name = "Squats",
                            instructions = "Feet apart.\nLower slowly, 2/3 depth.",
                            sets = 3, reps = 10,
                            holdSeconds = 5, restBetweenRepsSeconds = 3,
                            restBetweenSetsSeconds = 30,
                        ),
                        Exercise(name = "Bridge", sets = 2, reps = 12),
                    ),
                    createdAt = epoch(1_760_000_000),
                ),
            ),
            settings = Settings(),
        )

        store.save(original)
        val loaded = store.load()

        assertEquals(original.reminders[0].exercises, loaded.reminders[0].exercises)
        assertEquals(original, loaded)
    }

    /**
     * An ordinary reminder must not grow an `exercises` key: the encoder omits
     * absent optionals, and a key that is sometimes there would change the
     * bytes of every existing file.
     */
    @Test
    fun exercisesKeyIsOmittedWhenNull() {
        val file = dataFile()

        FileDataStore(file).save(
            AppData(
                reminders = listOf(Reminder(title = "Water", schedule = Schedule.Interval(60))),
                settings = Settings(),
            ),
        )

        assertFalse("\"exercises\"" in file.readText())
    }

    // MARK: - Byte compatibility with the other platforms

    @Test
    fun exerciseReminderEncodesToTheGoldenBytes() {
        val file = dataFile()

        FileDataStore(file).save(goldenExerciseModel())

        assertEquals(goldenExerciseFile, file.readText())
    }

    @Test
    fun goldenBytesDecodeToTheModel() {
        assertEquals(goldenExerciseModel(), decode(goldenExerciseFile))
    }

    // MARK: - Rest between exercises

    /**
     * The rest the takeover takes between exercises when it runs them all: on
     * disk only when set, and absent from files written before it existed.
     */
    @Test
    fun restBetweenExercisesIsStoredOnlyWhenSet() {
        val reminder = Reminder(
            title = "Physio", schedule = Schedule.Interval(60),
            exercises = listOf(Exercise(name = "Squats"), Exercise(name = "Bridges")),
        )
        val without = encode(AppData(reminders = listOf(reminder)))
        assertFalse("restBetweenExercisesSeconds" in without)
        assertNull(decode(without).reminders[0].restBetweenExercisesSeconds)

        val with = encode(
            AppData(reminders = listOf(reminder.copy(restBetweenExercisesSeconds = 30))),
        )
        assertTrue("\"restBetweenExercisesSeconds\" : 30" in with)
        assertEquals(30, decode(with).reminders[0].restBetweenExercisesSeconds)
    }

    /**
     * A pasted "99999999999 reps" must not become a timeline with that many
     * phases, and an absurd count in a hand-edited file must not overflow the
     * list row's summary.
     */
    @Test
    fun countsAreClampedAndTheSummaryCannotOverflow() {
        val kept = assertNotNull(
            Exercise.normalized(
                listOf(
                    Exercise(name = "Squats", sets = Int.MAX_VALUE, reps = Int.MAX_VALUE),
                    Exercise(name = "Bridges", sets = 3, reps = 10),
                ),
            ),
        )
        assertEquals(Exercise.setsRange.last, kept[0].sets)
        assertEquals(Exercise.repsRange.last, kept[0].reps)
        assertEquals(3, kept[1].sets)
        assertEquals(10, kept[1].reps)
        assertEquals(
            1 + Exercise.setsRange.last * Exercise.repsRange.last,
            ExerciseTimeline.of(kept[0])?.phases?.size,
        )

        val raw = listOf(
            Exercise(name = "A", sets = Int.MAX_VALUE), Exercise(name = "B", sets = Int.MAX_VALUE),
        )
        assertEquals("2 exercises · 40 sets", Exercise.summary(raw))
    }

    // MARK: - Also covered by the Windows suite

    /**
     * A hand-edited `"music": null` loads as no music, as it does on the Mac,
     * rather than being treated as a corrupt file.
     */
    @Test
    fun aNullMusicKeyDecodesAsNoMusic() {
        val data = decode(
            legacyFile(
                """
                {
                  "id": "9E1B4A2C-1F3D-4B5E-8A7C-0D2E3F4A5B6C",
                  "title": "Tilt Back",
                  "message": "",
                  "schedule": { "interval": { "minutes": 60 } },
                  "priority": "normal",
                  "isEnabled": true,
                  "symbolName": "bell",
                  "music": null,
                  "createdAt": 1700000000
                }
                """,
            ),
        )
        assertEquals(MusicChoice.None, data.reminders.single().music)
    }

    /** The editor never stores one, but a file that has one must not change. */
    @Test
    fun emptyExercisesArrayReencodesByteIdentically() {
        val list = goldenExerciseFile.substringAfter("\"exercises\" : ")
            .substringBefore(",\n      \"id\" : \"EEEEEEEE")
        val original = goldenExerciseFile.replace(list, "[\n\n      ]")

        val data = decode(original)

        assertEquals(emptyList(), data.reminders[0].exercises)
        assertEquals(original, encode(data))
    }

    @Test
    fun settingsWithoutVoiceCoachKeysDecodeToDefaults() {
        val settings = decode(legacyFile("")).settings
        assertFalse(settings.voiceCoachEnabled)
        assertNull(settings.voiceCoachVoiceIdentifier)
        assertEquals(45, settings.voiceCoachRate)
    }

    /** The voice identifier is on disk only when one was chosen. */
    @Test
    fun voiceIdentifierRoundTripsAndIsOmittedWhenNull() {
        val silent = encode(AppData())
        assertTrue("\"voiceCoachEnabled\" : false" in silent)
        assertTrue("\"voiceCoachRate\" : 45" in silent)
        assertFalse("voiceCoachVoiceIdentifier" in silent)

        val chosen = Settings(
            voiceCoachEnabled = true, voiceCoachVoiceIdentifier = "en-gb-x-rjs-local",
        )
        val text = encode(AppData(settings = chosen))
        assertTrue("\"voiceCoachVoiceIdentifier\" : \"en-gb-x-rjs-local\"" in text)
        assertEquals(chosen, decode(text).settings)
    }

    // MARK: - Helpers

    private fun dataFile() = File(temporaryFolder.root, "data.json")

    private fun decode(text: String): AppData = AppDataJson.decode(text.toByteArray())

    private fun encode(data: AppData): String = AppDataJson.encode(data).toString(Charsets.UTF_8)

    /** A file from before any of the later settings existed, holding [reminder]. */
    private fun legacyFile(reminder: String) = """
        {
          "schemaVersion": 1,
          "reminders": [$reminder],
          "settings": {
            "quietHours": {
              "isEnabled": false, "startHour": 22, "startMinute": 0,
              "endHour": 7, "endMinute": 0, "allowsCritical": true
            },
            "isPaused": false,
            "snoozeMinutes": 5,
            "subtleDisplaySeconds": 8,
            "launchAtLogin": false,
            "showsNextReminderInMenuBar": true,
            "soundEnabled": true
          },
          "events": []
        }
    """

    /**
     * The bytes the Mac encoder writes for an exercise reminder. The Swift and
     * Windows suites hold the same literal; if this fails, the Mac encoder
     * defines the format: fix the code, not the literal.
     */
    private val goldenExerciseFile = """
        {
          "events" : [

          ],
          "reminders" : [
            {
              "createdAt" : 1760000004,
              "exercises" : [
                {
                  "holdSeconds" : 5,
                  "id" : "11111111-AAAA-BBBB-CCCC-DDDDDDDDDDDD",
                  "instructions" : "Feet shoulder-width apart.\nLower slowly, 2\/3 depth.",
                  "name" : "Squats",
                  "reps" : 10,
                  "restBetweenRepsSeconds" : 3,
                  "restBetweenSetsSeconds" : 30,
                  "sets" : 3
                },
                {
                  "holdSeconds" : 0,
                  "id" : "22222222-AAAA-BBBB-CCCC-DDDDDDDDDDDD",
                  "instructions" : "",
                  "name" : "Wall Push-ups",
                  "reps" : 15,
                  "restBetweenRepsSeconds" : 0,
                  "restBetweenSetsSeconds" : 0,
                  "sets" : 2
                }
              ],
              "id" : "EEEEEEEE-0000-1111-2222-333333333333",
              "isEnabled" : true,
              "message" : "Work through the list, then press Done.",
              "music" : {
                "none" : {

                }
              },
              "priority" : "critical",
              "schedule" : {
                "interval" : {
                  "minutes" : 45
                }
              },
              "symbolName" : "dumbbell.fill",
              "title" : "Physio Set"
            }
          ],
          "schemaVersion" : 1,
          "settings" : {
            "aiImportEnabled" : false,
            "isPaused" : false,
            "launchAtLogin" : false,
            "musicEnabled" : true,
            "musicVolume" : 55,
            "quietHours" : {
              "allowsCritical" : true,
              "endHour" : 7,
              "endMinute" : 0,
              "isEnabled" : false,
              "startHour" : 22,
              "startMinute" : 0
            },
            "showsNextReminderInMenuBar" : true,
            "snoozeMinutes" : 5,
            "soundEnabled" : true,
            "subtleDisplaySeconds" : 8,
            "voiceCoachEnabled" : false,
            "voiceCoachRate" : 45
          }
        }
    """.trimIndent()

    private fun goldenExerciseModel() = AppData(
        reminders = listOf(
            Reminder(
                id = UUID.fromString("EEEEEEEE-0000-1111-2222-333333333333"),
                title = "Physio Set",
                message = "Work through the list, then press Done.",
                schedule = Schedule.Interval(45),
                priority = Priority.CRITICAL,
                symbolName = "dumbbell.fill",
                exercises = listOf(
                    Exercise(
                        id = UUID.fromString("11111111-AAAA-BBBB-CCCC-DDDDDDDDDDDD"),
                        name = "Squats",
                        instructions = "Feet shoulder-width apart.\nLower slowly, 2/3 depth.",
                        sets = 3, reps = 10,
                        holdSeconds = 5, restBetweenRepsSeconds = 3, restBetweenSetsSeconds = 30,
                    ),
                    Exercise(
                        id = UUID.fromString("22222222-AAAA-BBBB-CCCC-DDDDDDDDDDDD"),
                        name = "Wall Push-ups",
                        instructions = "",
                        sets = 2, reps = 15,
                    ),
                ),
                createdAt = epoch(1_760_000_004),
            ),
        ),
        settings = Settings(),
    )
}
