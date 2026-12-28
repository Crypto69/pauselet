package com.pauselet.core

/**
 * Turns the text a physiotherapist hands someone ("3 sets of 10 chin tucks,
 * hold 5 seconds, rest 30 seconds between sets") into [Exercise] rows, so a
 * programme can be pasted into the editor instead of typed field by field.
 *
 * Deliberately lenient: anything it cannot recognise is left at the [Exercise]
 * defaults rather than guessed at, and every result goes through
 * [Exercise.normalized]. The import screen shows what was understood and lets
 * the person fix it, so being wrong here costs an edit, not a bad reminder.
 *
 * The patterns are the Mac's, except that ranges ("8-10 reps") are understood
 * and a number word must be a whole word. Android's regex engine is ICU, the
 * same as Apple's; the desktop JVM's is not, which is why the tests run on both.
 */
object ExerciseImporter {

    /**
     * Parses free text into exercises, in the order they appear. Empty when
     * nothing usable is found.
     */
    fun parse(text: String): List<Exercise> =
        Exercise.normalized(split(text).mapNotNull(::exercise)).orEmpty()

    // MARK: Splitting

    /**
     * Breaks the text into one chunk per exercise.
     *
     * Two shapes are common on a physio handout: a bulleted or numbered list,
     * where every marker starts an exercise, and prose paragraphs separated by
     * blank lines. When the text has bullets we trust them; otherwise a blank
     * line is the separator.
     */
    internal fun split(text: String): List<String> {
        val unified = text.replace("\r\n", "\n").replace("\r", "\n")
        // A line of spaces, common in text copied from a PDF, is a blank line.
        val lines = unified.split("\n").map { it.ifBlank { "" } }

        if (lines.any(::isMarker)) {
            val chunks = mutableListOf<String>()
            var current = mutableListOf<String>()
            for (line in lines) {
                if (isMarker(line)) {
                    if (current.isNotEmpty()) chunks += current.joinToString("\n")
                    current = mutableListOf(marker.replace(line.trim(), ""))
                } else if (current.isNotEmpty()) {
                    current += line
                }
            }
            if (current.isNotEmpty()) chunks += current.joinToString("\n")
            return chunks.filter { it.isNotBlank() }
        }

        // A handout is often one flowing paragraph ("... then perform wall
        // slides ... Finally, do bicep curls ...") with no bullet or blank
        // line to split on, so each paragraph is split again on its sequence
        // words.
        return lines.joinToString("\n").split("\n\n").filter { it.isNotBlank() }
            .flatMap(::splitOnCountedLines).flatMap(::splitOnSequenceWords)
    }

    /**
     * One exercise to a line, without bullets: a line with sets and a name of
     * its own starts another, once the one before it has its sets.
     */
    private fun splitOnCountedLines(paragraph: String): List<String> {
        val chunks = mutableListOf<String>()
        for (line in paragraph.split("\n")) {
            val startsAnother = chunks.isNotEmpty() && hasSets(chunks.last()) && hasSets(line) &&
                exercise(line) != null
            if (chunks.isEmpty() || startsAnother) {
                chunks += line
            } else {
                chunks[chunks.lastIndex] += "\n$line"
            }
        }
        return chunks
    }

    private fun hasSets(text: String): Boolean =
        listOf(setsOfReps, cross, timedSets).any { it.containsMatchIn(text) }

    /** A leading "-", "*", "•", "1." or "1)" marks a new exercise. */
    private val marker = regex("""^([-*•]|\d+[.)])\s+""")

    private fun isMarker(line: String): Boolean = marker.containsMatchIn(line.trim())

    /**
     * Splits continuous prose where one exercise hands over to the next.
     *
     * Only splits at a word that starts a clause *and* is followed by
     * something that looks like another exercise, so "hold, then release"
     * inside a single instruction does not fracture it.
     */
    internal fun splitOnSequenceWords(paragraph: String): List<String> {
        val chunks = mutableListOf<String>()
        var cursor = 0
        for (match in sequenceBoundary.findAll(paragraph)) {
            // The boundary word itself belongs to neither side.
            chunks += paragraph.substring(cursor, match.range.first)
            cursor = match.range.last + 1
        }
        chunks += paragraph.substring(cursor)
        return chunks.filter { it.isNotBlank() }.ifEmpty { listOf(paragraph) }
    }

    /**
     * A sentence break or comma, then a hand-over word, then a verb that
     * introduces the next exercise. Requiring the verb is what keeps "hold for
     * 5 seconds, then rest" in one piece.
     */
    private val sequenceBoundary = regex(
        """(?:[.;]\s*|,\s*)(?:then|next|after\s+that|followed\s+by|finally|lastly|and\s+then)\s*,?\s*(?=(?:perform|do|complete|repeat)\b)""" +
            """|(?:[.;]\s*)(?:then|next|after\s+that|finally|lastly)\s*,?\s+""",
    )

    // MARK: One exercise

    /**
     * Pulls the numbers out of one chunk, then treats what is left as the name
     * and instructions. `null` when there is no name to show.
     */
    internal fun exercise(chunk: String): Exercise? {
        var remainder = chunk.trim()
        if (remainder.isEmpty()) return null
        var sets: Int? = null
        var reps: Int? = null
        var hold: Int? = null

        /** Finds [pattern], takes its clause out of the text, and returns its captures. */
        fun take(pattern: Regex): Captures? {
            val found = firstMatch(remainder, pattern) ?: return null
            remainder = remainder.replaceFirst(found.whole, " ")
            return found
        }

        // "3 times for 15 seconds": a count of held repetitions, which would
        // otherwise read as a bare rep count and lose the hold.
        take(timesFor)?.let {
            reps = number(it.first)
            hold = seconds(it.second, unit = null)
        }

        if (reps != null) {
            // The rep count has been consumed, so only a standalone set count
            // is still read; re-reading the pair would double-count it.
            take(setsOnly)?.let { sets = number(it.first) }
        } else {
            // "3 sets of 30 seconds": timed sets, one held rep each. Read
            // before the plain pair so the seconds are not taken for a rep
            // count.
            val timed = take(timedSets)
            // "3 sets of 10", then "3 x 10".
            val pair = if (timed == null) take(setsOfReps) ?: take(cross) else null
            if (timed != null) {
                sets = number(timed.first)
                reps = 1
                hold = seconds(timed.second, timed.third)
            } else if (pair != null) {
                sets = number(pair.first)
                reps = number(pair.second)
            } else {
                // "10 reps" and "3 sets" written separately, in either order.
                take(repsOnly)?.let { reps = number(it.first) }
                take(setsOnly)?.let { sets = number(it.first) }
                // "Wall slides x 15": the handout shorthand for a rep count.
                if (reps == null) take(trailingCross)?.let { reps = number(it.first) }
            }
        }

        // Rest between sets before rest between reps: "rest 30s between sets"
        // must not be claimed by the looser rep pattern.
        val setRest = take(restBetweenSets)?.let { seconds(it.first, it.second) }
        val repRest = take(restBetweenReps)?.let { seconds(it.first, it.second) }
        take(holdPattern)?.let { hold = seconds(it.first, it.second) }

        val (name, instructions) = nameAndInstructions(remainder)
        if (name.isEmpty()) return null
        return Exercise(
            name = name,
            instructions = instructions,
            sets = sets ?: 1,
            reps = reps ?: 10,
            holdSeconds = hold ?: 0,
            restBetweenRepsSeconds = repRest ?: 0,
            restBetweenSetsSeconds = setRest ?: 0,
        )
    }

    // MARK: Patterns

    /**
     * Spelled-out numbers appear as often as digits in dictated text. Whole
     * words only: there is an "eight" in "weight x 15".
     */
    private const val COUNT =
        """\d+|(?<![a-z])(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|sixty)(?![a-z])"""

    /** Of a range, "8-10" or "8 to 10", the lower end is the one captured. */
    private const val NUMBER = """($COUNT)(?:(?:[-–—]|\s+to\s+)(?:$COUNT))?"""

    /**
     * The word boundary keeps the bare "s" and "m" from eating the first
     * letter of whatever follows ("5 more" is not five minutes).
     */
    private const val UNIT = """(?:(seconds?|secs?|s|minutes?|mins?|m)\b)"""

    private val setsOfReps = regex(
        """$NUMBER\s*(?:sets?|rounds?)\s*(?:of|x|×|\*)?\s*$NUMBER\s*(?:reps?|repetitions?|times)?""",
    )
    private val cross = regex("""$NUMBER\s*(?:x|×|\*)\s*$NUMBER""")

    /** "3 sets of 30 seconds", "3 x 30 seconds": a timed set is one held rep. */
    private val timedSets = regex(
        """$NUMBER\s*(?:sets?|rounds?)?\s*(?:of|x|×|\*)\s*$NUMBER\s*$UNIT""",
    )

    /** "x 15" with nothing in front of it: a rep count. */
    private val trailingCross = regex("""(?:^|(?<=\s))(?:x|×)\s*$NUMBER\b""")
    private val repsOnly = regex("""$NUMBER\s*(?:reps?|repetitions?|times)""")

    /** "3 times for 15 seconds" / "10 times holding 3 s". */
    private val timesFor = regex(
        """$NUMBER\s*times?\s*(?:for|holding|hold)\s*$NUMBER\s*(?:seconds?|secs?|s)\b""",
    )
    private val setsOnly = regex("""$NUMBER\s*(?:sets?|rounds?)""")
    private val holdPattern = regex(
        """(?:hold(?:ing)?(?:\s+(?:it|for|each|this|the|that|position|stretch|there))*\s*$NUMBER\s*$UNIT?|$NUMBER\s*$UNIT\s*hold)""",
    )

    /**
     * The rest verb is optional so the second half of "rest 10s between reps
     * and 30s between sets" is still recognised once the first clause has been
     * removed. It may come before the number or after it; a leading "with"
     * goes with the clause so it is not left dangling in the name.
     */
    private val restBetweenSets = regex(
        """(?:with\s+)?(?:(?:rest|break|pause)\w*\s*)?(?:for\s*)?$NUMBER\s*$UNIT?\s*(?:(?:of\s*)?(?:rest|break|pause)\w*\s*)?between\s*(?:each\s*)?sets?""",
    )
    private val restBetweenReps = regex(
        """(?:with\s+)?(?:(?:rest|break|pause)\w*\s*(?:for\s*)?$NUMBER\s*$UNIT?(?:\s*(?:(?:of\s*)?(?:rest|break|pause)\w*\s*)?between\s*(?:each\s*)?(?:reps?|repetitions?))?|$NUMBER\s*$UNIT?\s*(?:(?:of\s*)?(?:rest|break|pause)\w*\s*)?between\s*(?:each\s*)?(?:reps?|repetitions?))""",
    )

    // MARK: Name and instructions

    /**
     * What is left after the numbers are removed. The first sentence or line
     * is the exercise's name; anything after it is instructions.
     */
    internal fun nameAndInstructions(remainder: String): Pair<String, String> {
        // Split before tidying: tidy collapses newlines, and a line break is
        // the strongest signal that the name has ended.
        for (separator in listOf("\n", ". ", "; ", ": ", " - ", " — ", ", ")) {
            val index = remainder.indexOf(separator)
            if (index < 0) continue
            val head = tidy(remainder.substring(0, index))
            // Only split when the head is a plausible name.
            if (head.length >= 3) {
                return capitalizedName(head) to tidy(remainder.substring(index + separator.length))
            }
        }
        return capitalizedName(tidy(remainder)) to ""
    }

    private val whitespace = regex("""\s+""")
    private val leadingPunctuation = regex("""^[\s,;:.\-–—]+""")
    private val trailingSeparators = regex("""[\s,;:\-–—]+$""")
    private val trailingPunctuation = regex("""[\s,;:.\-–—]+$""")
    private val leadingConnective = regex("""^(of|for|then|and|with|at)\b\s*""")
    private val leadingVerb = regex("""^(perform|do|complete|repeat|practise|practice)\b\s*""")
    private val spaceBeforePunctuation = regex("""\s+([,;.])""")

    /**
     * Collapses the whitespace and stray punctuation left behind by removing
     * matched clauses.
     */
    private fun tidy(text: String): String {
        var result = whitespace.replace(text, " ")
        result = leadingPunctuation.replace(result, "")
        result = trailingSeparators.replace(result, "")
        result = leadingConnective.replace(result, "")
        // "Perform wall slides" is an instruction to the reader, not a name.
        result = leadingVerb.replace(result, "")
        // Trailing punctuation is left alone here: instructions are whole
        // sentences and keep their full stop; `capitalizedName` trims it.
        result = leadingPunctuation.replace(result, "")
        result = spaceBeforePunctuation.replace(result) { it.groupValues[1] }
        return result.trim()
    }

    /**
     * Upper-cases the first letter only; the rest of the name is left as
     * typed, so "single-leg RDL" keeps its capitals.
     */
    private fun capitalizedName(name: String): String =
        trailingPunctuation.replace(name, "").replaceFirstChar { it.uppercaseChar() }

    // MARK: Numbers

    private val words = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11,
        "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "sixty" to 60,
    )

    internal fun number(text: String?): Int? {
        val word = text?.trim()?.lowercase()?.ifEmpty { null } ?: return null
        word.toLongOrNull()?.let { return it.toClampedInt() }
        return words[word]
    }

    /**
     * A count plus its unit as seconds. A bare number means seconds, which is
     * what "hold 5" means on a physio sheet.
     */
    internal fun seconds(value: String?, unit: String?): Int? {
        val count = number(value) ?: return null
        val isMinutes = unit?.trim()?.lowercase()?.startsWith("m") == true
        return if (isMinutes) (count * 60L).toClampedInt() else count
    }

    // MARK: Regex helpers

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /**
     * The whole match and its captures. Patterns with alternatives leave the
     * unused branch's groups empty, so these are the first *non-empty* ones.
     */
    private class Captures(val whole: String, private val groups: List<String>) {
        val first: String? get() = groups.getOrNull(0)
        val second: String? get() = groups.getOrNull(1)
        val third: String? get() = groups.getOrNull(2)
    }

    private fun firstMatch(text: String, pattern: Regex): Captures? = pattern.find(text)?.let {
        Captures(it.value, it.groupValues.drop(1).filter(String::isNotEmpty))
    }
}

internal fun Long.toClampedInt(): Int =
    coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
