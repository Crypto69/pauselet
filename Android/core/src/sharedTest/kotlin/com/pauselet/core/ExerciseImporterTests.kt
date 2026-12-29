package com.pauselet.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/**
 * What a person can paste from a physiotherapist's handout and get back as
 * exercises: the phrasings that must be understood, the ones that must be left
 * alone, and the guarantee that whatever comes out is something the editor
 * would have accepted if it had been typed by hand.
 *
 * This file also runs on an Android device, whose regex engine is not the
 * desktop JVM's, so it uses nothing but JUnit and kotlin.test.
 */
class ExerciseImporterTests {

    // MARK: - Helpers

    /** One exercise from text: most cases parse a single line. */
    private fun parseOne(text: String): Exercise {
        val exercises = ExerciseImporter.parse(text)
        assertEquals(1, exercises.size, "Expected exactly one exercise from: $text")
        return exercises.first()
    }

    /**
     * "name | sets × reps | hold | rest reps | rest sets": the whole parse in
     * one line, so a table of cases diffs like a table.
     */
    private fun describe(exercise: Exercise): String =
        "${exercise.name} | ${exercise.sets}×${exercise.reps} | ${exercise.holdSeconds} | " +
            "${exercise.restBetweenRepsSeconds} | ${exercise.restBetweenSetsSeconds}"

    private fun names(text: String): List<String> = ExerciseImporter.parse(text).map { it.name }

    // MARK: - Sets and reps

    @Test
    fun parsesTheCommonSetsAndRepsPhrasings() {
        val cases = listOf(
            "3 sets of 10 chin tucks",
            "chin tucks 3 x 10",
            "chin tucks 3 × 10",
            "chin tucks, 3 sets of 10 reps",
            "chin tucks: 10 reps, 3 sets",
            "three sets of ten chin tucks",
        )
        val parsed = cases.map { text ->
            ExerciseImporter.parse(text).firstOrNull()?.let { "${it.sets}×${it.reps}" }
                ?: "$text → nothing"
        }
        assertEquals(listOf("3×10", "3×10", "3×10", "3×10", "3×10", "3×10"), parsed)
    }

    @Test
    fun unstatedCountsKeepTheEditorDefaults() {
        val exercise = parseOne("Shoulder rolls")
        assertEquals(1, exercise.sets, "The Exercise default: one set unless told otherwise")
        assertEquals(10, exercise.reps, "The Exercise default")
        assertEquals(0, exercise.holdSeconds, "Nothing said to hold, so untimed")
    }

    // MARK: - Hold

    @Test
    fun parsesHoldPhrasings() {
        val cases = listOf(
            "Chin tucks 3 x 10, hold 5 seconds",
            "Chin tucks 3 x 10, hold for 5 seconds",
            "Chin tucks 3 x 10, hold 5s",
            "Chin tucks 3 x 10, hold 5 sec",
            "Chin tucks 3 x 10, 5 second hold",
            "Chin tucks 3 x 10, hold five seconds",
        )
        val parsed = cases.map { ExerciseImporter.parse(it).firstOrNull()?.holdSeconds ?: -1 }
        assertEquals(listOf(5, 5, 5, 5, 5, 5), parsed)
    }

    @Test
    fun aBareHoldNumberMeansSeconds() {
        assertEquals(5, parseOne("Chin tucks 3 x 10, hold 5").holdSeconds)
    }

    @Test
    fun minutesConvertToSeconds() {
        assertEquals(120, parseOne("Plank 1 x 1, hold 2 minutes").holdSeconds)
        assertEquals(120, parseOne("Plank 1 x 1, hold 2 min").holdSeconds)
    }

    @Test
    fun aHoldMakesTheExerciseGuided() {
        assertTrue(parseOne("Chin tucks 3 x 10 hold 5 seconds").hasHold)
        assertFalse(parseOne("Shoulder rolls 3 x 10").hasHold)
    }

    // MARK: - Rest

    @Test
    fun parsesRestBetweenSets() {
        val exercise = parseOne("Squats 3 x 10, rest 30 seconds between sets")
        assertEquals(30, exercise.restBetweenSetsSeconds)
        assertEquals(0, exercise.restBetweenRepsSeconds, "Only the set rest was stated")
    }

    @Test
    fun parsesRestBetweenReps() {
        val exercise = parseOne("Squats 3 x 10, rest 10 seconds between reps")
        assertEquals(10, exercise.restBetweenRepsSeconds)
        assertEquals(0, exercise.restBetweenSetsSeconds, "Only the rep rest was stated")
    }

    /**
     * The set rest must be claimed first; the looser rep pattern would
     * otherwise swallow "rest 30 seconds between sets".
     */
    @Test
    fun parsesBothRestsInOneLine() {
        val exercise = parseOne(
            "Squats 3 x 10, rest 10 seconds between reps and 30 seconds between sets",
        )
        assertEquals(10, exercise.restBetweenRepsSeconds)
        assertEquals(30, exercise.restBetweenSetsSeconds)
    }

    // MARK: - The whole table

    @Test
    fun realisticPhysioLines() {
        val cases = listOf(
            "3 sets of 10 chin tucks, hold 5 seconds, rest 30 seconds between sets",
            "Wall slides 3 x 15",
            "Bird dog: 2 sets of 8 each side, hold 10 seconds",
            "Glute bridges 4 x 12, rest 45 seconds between sets",
        )
        assertEquals(
            listOf(
                "Chin tucks | 3×10 | 5 | 0 | 30",
                "Wall slides | 3×15 | 0 | 0 | 0",
                "Bird dog | 2×8 | 10 | 0 | 0",
                "Glute bridges | 4×12 | 0 | 0 | 45",
            ),
            cases.mapNotNull { ExerciseImporter.parse(it).firstOrNull() }.map(::describe),
        )
    }

    // MARK: - Multiple exercises

    @Test
    fun parsesABulletedList() {
        val text = """
            - Chin tucks 3 x 10, hold 5 seconds
            - Wall slides 3 x 15
            - Glute bridges 4 x 12
        """.trimIndent()
        assertEquals(
            listOf(
                "Chin tucks | 3×10 | 5 | 0 | 0",
                "Wall slides | 3×15 | 0 | 0 | 0",
                "Glute bridges | 4×12 | 0 | 0 | 0",
            ),
            ExerciseImporter.parse(text).map(::describe),
        )
    }

    @Test
    fun parsesANumberedList() {
        val text = """
            1. Chin tucks 3 x 10
            2. Wall slides 3 x 15
        """.trimIndent()
        assertEquals(listOf("Chin tucks", "Wall slides"), names(text))
    }

    /** A numbered marker must not be mistaken for the exercise's set count. */
    @Test
    fun aNumberedMarkerIsNotReadAsACount() {
        val parsed = ExerciseImporter.parse("2. Wall slides 3 x 15")
        assertEquals(3, parsed.firstOrNull()?.sets)
        assertEquals(15, parsed.firstOrNull()?.reps)
    }

    @Test
    fun parsesBlankLineSeparatedParagraphs() {
        val text = """
            Chin tucks 3 x 10, hold 5 seconds

            Wall slides 3 x 15
        """.trimIndent()
        assertEquals(listOf("Chin tucks", "Wall slides"), names(text))
    }

    @Test
    fun instructionsKeepTheProseAfterTheName() {
        val exercise =
            parseOne("Chin tucks 3 x 10\nKeep your chin level and your shoulders relaxed.")
        assertEquals("Chin tucks", exercise.name)
        assertEquals("Keep your chin level and your shoulders relaxed.", exercise.instructions)
    }

    // MARK: - Continuous prose

    /**
     * A handout is often one flowing paragraph with no bullets and no blank
     * lines. Before this was handled the whole thing parsed as a single
     * exercise called "Chin tucks,, then", with the rest swept into its
     * instructions.
     */
    @Test
    fun parsesAParagraphThatRunsExercisesTogether() {
        val text = "3 sets of 10 chin tucks, holding for 5 seconds, then resting 30 " +
            "seconds between sets. Then perform wall slides 3 times for 15 seconds, " +
            "followed by 30 seconds of rest. Finally, perform bicep curls mimicking " +
            "hand-to-mouth movements: 3 sets of 10 reps, with 30 seconds of rest " +
            "between each rep."
        val parsed = ExerciseImporter.parse(text)
        assertEquals(3, parsed.size, "One exercise per clause, not one for the paragraph")
        assertEquals(
            listOf("Chin tucks", "Wall slides", "Bicep curls mimicking hand-to-mouth movements"),
            parsed.map { it.name },
        )
        assertEquals(5, parsed[0].holdSeconds)
        assertEquals(30, parsed[0].restBetweenSetsSeconds)
        assertEquals(15, parsed[1].holdSeconds, "\"3 times for 15 seconds\" is a held rep")
        assertEquals(30, parsed[2].restBetweenRepsSeconds)
    }

    /**
     * The hand-over word only splits when another exercise follows it, so an
     * instruction that merely contains "then" stays in one piece.
     */
    @Test
    fun thenInsideAnInstructionDoesNotSplit() {
        val parsed = ExerciseImporter.parse("Chin tucks 3 x 10. Hold, then release slowly.")
        assertEquals(1, parsed.size)
        assertEquals("Chin tucks", parsed.first().name)
    }

    @Test
    fun anImperativeIsNotPartOfTheName() {
        assertEquals("Wall slides", names("Perform wall slides 3 x 15").firstOrNull())
    }

    @Test
    fun timesForIsARepCountWithAHold() {
        val exercise = parseOne("Wall slides 3 times for 15 seconds")
        assertEquals(3, exercise.reps, "\"3 times\" counts repetitions")
        assertEquals(15, exercise.holdSeconds)
        assertEquals(1, exercise.sets, "No set count was stated, so the default stands")
    }

    // MARK: - Phrasings from real handouts that used to mis-parse

    /** "3 sets of 30 seconds" is three held sets, not thirty reps. */
    @Test
    fun timedSetsAreHoldsNotReps() {
        assertEquals(
            "Plank | 3×1 | 30 | 0 | 0", describe(parseOne("Plank: 3 sets of 30 seconds")),
        )
        assertEquals("Plank | 3×1 | 30 | 0 | 0", describe(parseOne("Plank 3 x 30 seconds")))
        assertEquals(
            "Side plank | 2×1 | 60 | 0 | 0",
            describe(parseOne("Side plank, 2 sets of 1 minute")),
        )
    }

    /** The rest verb may follow the number. */
    @Test
    fun restPhrasesWithTheVerbAfterTheNumber() {
        assertEquals(
            "Bridges | 3×10 | 0 | 0 | 30",
            describe(parseOne("Bridges 3 sets of 10 with 30 seconds rest between sets")),
        )
        assertEquals(
            "Bridges | 3×10 | 0 | 0 | 60",
            describe(parseOne("Bridges 3 sets of 10, 1 minute rest between sets")),
        )
        assertEquals(
            "Calf raises | 2×12 | 0 | 5 | 0",
            describe(parseOne("Calf raises 2 x 12, 5 seconds pause between reps")),
        )
    }

    @Test
    fun holdWithFillerWordsIsStillAHold() {
        val exercise =
            parseOne("Chin tucks. Hold this position for 10 seconds. Repeat 10 times.")
        assertEquals(10, exercise.holdSeconds)
        assertEquals(10, exercise.reps)
        assertEquals(
            20, parseOne("Hamstring stretch, hold the stretch for 20 seconds").holdSeconds,
        )
    }

    @Test
    fun setCountSurvivesTheTimesForForm() {
        assertEquals(
            "Glute squeeze | 3×10 | 5 | 0 | 0",
            describe(parseOne("3 sets of 10 times for 5 seconds glute squeeze")),
        )
    }

    /** A bare "s" or "m" unit must not eat the first letter of the next word. */
    @Test
    fun unitsNeedAWordBoundary() {
        val exercise = parseOne("Bridge, hold 5 more seconds")
        assertEquals(5, exercise.holdSeconds, "Not 5 minutes")
        assertEquals("Bridge", exercise.name)
    }

    @Test
    fun trailingCrossIsARepCount() {
        assertEquals("Wall slides | 1×15 | 0 | 0 | 0", describe(parseOne("Wall slides x 15")))
        assertEquals("Wall slides | 1×15 | 0 | 0 | 0", describe(parseOne("Wall slides × 15")))
    }

    // MARK: - Nothing to import

    @Test
    fun emptyTextParsesToNothing() {
        assertEquals(0, ExerciseImporter.parse("").size)
        assertEquals(0, ExerciseImporter.parse("   \n\n  ").size)
    }

    @Test
    fun textWithNoNameParsesToNothing() {
        assertEquals(0, ExerciseImporter.parse("3 x 10").size, "A count with nothing to call it")
    }

    // MARK: - The output is always editor-legal

    @Test
    fun everyParsedExerciseIsValid() {
        val text = """
            - Chin tucks 3 x 10, hold 5 seconds
            - Wall slides 3 x 15
            - 3 x 10
        """.trimIndent()
        val parsed = ExerciseImporter.parse(text)
        assertTrue(parsed.all { it.isValid }, "Invalid rows must be dropped, not returned")
        assertEquals(2, parsed.size, "The nameless row is dropped")
    }

    @Test
    fun parsingIsIdempotentThroughNormalization() {
        val parsed = ExerciseImporter.parse("Chin tucks 3 x 10, hold 5 seconds")
        assertEquals(
            parsed, Exercise.normalized(parsed), "parse already returns normalized rows",
        )
    }

    @Test
    fun outOfRangeTimingIsClampedNotRejected() {
        val exercise = parseOne("Plank 1 x 1, hold 60 minutes")
        assertEquals(
            Exercise.holdRange.last, exercise.holdSeconds,
            "3600 s clamps to the editor's ceiling rather than dropping the exercise",
        )
    }

    @Test
    fun theLowerEndOfARangeIsTaken() {
        assertEquals("Squats | 3×8 | 0 | 0 | 0", describe(parseOne("3 sets of 8-10 reps squats")))
        assertEquals("Squats | 3×8 | 0 | 0 | 0", describe(parseOne("squats 3 x 8 to 10")))
        assertEquals("Plank | 3×1 | 60 | 0 | 0", describe(parseOne("Plank 3 x 1, hold 1-2 minutes")))
        assertEquals("Plank | 3×1 | 0 | 0 | 30", describe(parseOne("Plank 3 x 1, rest 30–60 seconds between sets")))
    }

    @Test
    fun aNumberInsideAWordIsNotANumber() {
        assertEquals("Ankle weight | 1×15 | 0 | 0 | 0", describe(parseOne("Ankle weight x 15")))
        assertEquals("Bodyweight | 1×20 | 0 | 0 | 0", describe(parseOne("Bodyweight x 20")))
        assertEquals("Tennis ball rolls | 3×10 | 0 | 0 | 0", describe(parseOne("3 sets of tennis ball rolls")))
        assertEquals("Heel raises | 3×10 | 0 | 0 | 0", describe(parseOne("Heel raises three x ten")))
    }

    /** The example shown in the empty box. */
    @Test
    fun consecutiveLinesWithTheirOwnSetsAreSeparateExercises() {
        val parsed = ExerciseImporter.parse(
            "3 sets of 10 chin tucks, hold 5 seconds, rest 30 seconds between sets\nWall slides 3 x 15",
        )
        assertEquals(
            listOf("Chin tucks | 3×10 | 5 | 0 | 30", "Wall slides | 3×15 | 0 | 0 | 0"),
            parsed.map(::describe),
        )
    }

    @Test
    fun oneExerciseOverSeveralLinesStaysTogether() {
        assertEquals(
            "Chin tucks | 3×10 | 5 | 0 | 0",
            describe(parseOne("Chin tucks\n3 sets of 10\nHold 5 seconds\nKeep your chin level")),
        )
    }

    @Test
    fun aLineOfSpacesSeparatesLikeABlankOne() {
        for (blank in listOf(" ", "\t", "\u00a0 ")) {
            assertEquals(
                listOf("Chin tucks", "Wall slides"),
                names("Chin tucks 3 x 10\n$blank\nWall slides 2 x 15"),
            )
        }
    }

    @Test
    fun windowsLineEndingsParseTheSame() {
        assertEquals(
            listOf("Chin tucks", "Wall slides"),
            names("- Chin tucks 3 x 10\r\n- Wall slides 3 x 15"),
        )
    }

    /**
     * Kotlin's Int is 32-bit where Swift's is 64, so a pasted count past its
     * range has to clamp on the way in rather than be lost to the default.
     */
    @Test
    fun aCountPastIntRangeIsClampedNotForgotten() {
        assertEquals(Exercise.repsRange.last, parseOne("Squats 99999999999 reps").reps)
        assertEquals(
            Exercise.holdRange.last, parseOne("Plank, hold 99999999 minutes").holdSeconds,
        )
    }
}
