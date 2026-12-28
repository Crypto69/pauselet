package com.pauselet.core

import java.io.Serializable
import java.util.UUID

/**
 * One item in an exercise reminder's list: what to do, how many sets of how
 * many repetitions, and optionally how long each rep is held and how long to
 * rest.
 *
 * A reminder carrying at least one of these is an "exercise reminder". It is
 * always delivered as the critical, full-screen takeover, which lists the
 * exercises with Start and Cancel on each. What has been done is working
 * memory for that session; nothing about it is stored.
 *
 * Every exercise can be coached set by set and rep by rep
 * ([ExerciseTimeline]). One with a hold time counts each rep down; one without
 * is paced at a fixed tempo instead.
 *
 * `Serializable` only so that Android can keep a half-typed list while it
 * reclaims the app's memory; the data file has its own codec.
 */
data class Exercise(
    /** Stable identity for the editor's rows and the takeover's coach rows. */
    val id: UUID = UUID.randomUUID(),
    val name: String,
    /**
     * Multi-line free text. Stored with "\n" line endings only, so the same
     * exercise serializes identically whichever platform typed it.
     */
    val instructions: String = "",
    val sets: Int = 1,
    val reps: Int = 10,
    /**
     * Seconds each rep is held. 0 means the rep is not held: the coach paces
     * it at [ExerciseTimeline.REP_SECONDS] rather than counting a hold.
     */
    val holdSeconds: Int = 0,
    /** Seconds of rest after every rep except the last of a set. 0 = none. */
    val restBetweenRepsSeconds: Int = 0,
    /** Seconds of rest after every set except the last. 0 = none. */
    val restBetweenSetsSeconds: Int = 0,
) : Serializable {
    /** True when each rep is held for a time. */
    val hasHold: Boolean get() = holdSeconds > 0

    /** "3 × 10", or "3 × 10 · hold 5 s" when the reps are held. */
    val summary: String
        get() = if (hasHold) "$sets × $reps · hold $holdSeconds s" else "$sets × $reps"

    /** A name to show, at least one set of at least one rep, and no negative timing. */
    val isValid: Boolean
        get() = name.isNotBlank() && sets >= 1 && reps >= 1 && holdSeconds >= 0 &&
            restBetweenRepsSeconds >= 0 && restBetweenSetsSeconds >= 0

    companion object {
        /** Editor bounds for the timing fields; one place so every editor agrees. */
        val holdRange = 0..300
        val restRange = 0..600

        /**
         * Bounds for the counts. A pasted or model-supplied "99999999999
         * reps" must not become a timeline with that many phases.
         */
        val setsRange = 1..20
        val repsRange = 1..100

        /**
         * "3 exercises · 9 sets" for list rows, where the full list will not
         * fit; `null` for an empty list.
         */
        fun summary(exercises: List<Exercise>): String? {
            if (exercises.isEmpty()) return null
            // Counts are clamped by `normalized`, but a hand-edited file is not.
            val sets = exercises.sumOf { it.sets.coerceIn(setsRange) }
            val exerciseWord = if (exercises.size == 1) "exercise" else "exercises"
            val setWord = if (sets == 1) "set" else "sets"
            return "${exercises.size} $exerciseWord · $sets $setWord"
        }

        /**
         * What the editor stores: names and instructions trimmed, Windows line
         * endings folded to "\n", timings clamped into their editor ranges,
         * rows that cannot be performed dropped, and an empty result collapsed
         * to `null` so an ordinary reminder never carries an empty `exercises`
         * array on disk.
         */
        fun normalized(exercises: List<Exercise>): List<Exercise>? = exercises
            .map {
                it.copy(
                    name = it.name.trim(),
                    instructions = it.instructions
                        .replace("\r\n", "\n")
                        .replace("\r", "\n")
                        .trim(),
                    // Only the top is clamped: a row with no sets or reps is
                    // not performable and is dropped below rather than
                    // promoted to one.
                    sets = minOf(it.sets, setsRange.last),
                    reps = minOf(it.reps, repsRange.last),
                    holdSeconds = it.holdSeconds.coerceIn(holdRange),
                    restBetweenRepsSeconds = it.restBetweenRepsSeconds.coerceIn(restRange),
                    restBetweenSetsSeconds = it.restBetweenSetsSeconds.coerceIn(restRange),
                )
            }
            .filter { it.isValid }
            .ifEmpty { null }
    }
}
