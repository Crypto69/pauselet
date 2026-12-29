package com.pauselet.pauselet.ui

import com.pauselet.core.ExerciseImporter
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The contract the import screen is built on: the shared parser turns a
 * physiotherapist's paragraph into the rows it previews, and every row is one
 * the Add button and then the editor will accept.
 */
class ImportContractTests {
    /** The paragraph a physiotherapist actually writes. */
    private val parsed = ExerciseImporter.parse(
        "3 sets of 10 chin tucks, hold 5 seconds, rest 30 seconds between sets. " +
            "Then wall slides 3 x 15.",
    )

    @Test
    fun `the shared parser produces the rows the screen previews`() {
        assertEquals(listOf("Chin tucks", "Wall slides"), parsed.map { it.name })
        val (chinTucks, wallSlides) = parsed
        assertEquals("3 × 10 · hold 5 s", chinTucks.summary)
        assertEquals(30, chinTucks.restBetweenSetsSeconds)
        assertEquals("3 × 15", wallSlides.summary)
        assertTrue(parsed.all { it.isValid }, "Or Add would be disabled on a good parse")
    }

    @Test
    fun `imported rows can be saved as they are`() {
        val draft = EditorDraft(title = "Physio").withType(ReminderType.EXERCISE)
            .withImported(parsed)

        assertTrue(draft.isValid)
        assertEquals(parsed, draft.composed(null).exercises)
    }
}
