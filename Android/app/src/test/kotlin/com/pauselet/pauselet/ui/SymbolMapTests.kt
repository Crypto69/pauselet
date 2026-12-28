package com.pauselet.pauselet.ui

import com.pauselet.core.AboutContent
import com.pauselet.core.DefaultReminders
import com.pauselet.core.EditorCatalog
import com.pauselet.core.Priority
import com.pauselet.pauselet.R
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Test

/** Every icon the app can store has a drawing of its own. */
class SymbolMapTests {
    private val bell = R.drawable.ic_notifications

    private fun assertDrawn(symbols: List<String>) {
        for (symbol in symbols) {
            assertTrue(symbol in SymbolMap.names, "$symbol is not mapped")
            if (symbol != "bell") {
                assertNotEquals(bell, SymbolMap.drawable(symbol), "$symbol shows a bell")
            }
        }
    }

    @Test
    fun `every icon in the picker is drawn`() = assertDrawn(EditorCatalog.symbols)

    @Test
    fun `every tier is drawn`() = assertDrawn(Priority.entries.map { it.symbolName })

    @Test
    fun `every starter reminder is drawn`() =
        assertDrawn(DefaultReminders.starterSet().map { it.symbolName })

    @Test
    fun `every About link is drawn`() = assertDrawn(AboutContent.links.map { it.symbol })

    @Test
    fun `the exercise icon is drawn`() =
        assertDrawn(listOf(EditorDraft().withType(ReminderType.EXERCISE).symbolName))

    /** Two choices that look alike would be one choice. */
    @Test
    fun `no two icons in the picker look the same`() {
        val drawables = EditorCatalog.symbols.map(SymbolMap::drawable)

        assertEquals(drawables.size, drawables.toSet().size)
    }

    @Test
    fun `an icon from elsewhere falls back to the bell`() {
        assertEquals(bell, SymbolMap.drawable("bell"))
        assertEquals(bell, SymbolMap.drawable("no.such.symbol"))
    }

    /** "drop fill" means nothing to someone who cannot see the icon. */
    @Test
    fun `every icon in the picker has a spoken name`() {
        val names = EditorCatalog.symbols.map(SymbolMap::spokenName)

        assertTrue(names.all { it.first().isUpperCase() && "fill" !in it }, "$names")
        assertEquals(names.size, names.toSet().size)
    }
}
