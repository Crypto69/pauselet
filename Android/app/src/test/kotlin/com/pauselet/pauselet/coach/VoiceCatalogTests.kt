package com.pauselet.pauselet.coach

import com.pauselet.pauselet.coach.VoiceCatalog.Installed
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

/** Which of the phone's voices are offered, in what order, and under what name. */
class VoiceCatalogTests {
    private fun voice(id: String, tag: String = "en-AU", quality: Int = 300) =
        Installed(id, Locale.forLanguageTag(tag), quality)

    private fun offered(vararg installed: Installed) =
        VoiceCatalog.offered(installed.toList(), homeRegion = "AU")

    private fun offeredIds(vararg installed: Installed) = offered(*installed).map { it.id }

    /** The cues are English; a voice in another language would mangle them. */
    @Test
    fun `only English voices are offered`() = assertEquals(
        listOf("english"),
        offeredIds(voice("french", "fr-FR", quality = 500), voice("english")),
    )

    /** The names of someone's exercises must not leave the phone. */
    @Test
    fun `a voice that speaks from a server is left out`() = assertEquals(
        listOf("local"),
        offeredIds(voice("server", quality = 500).copy(needsNetwork = true), voice("local")),
    )

    @Test
    fun `a voice that is not downloaded is left out`() = assertEquals(
        listOf("here"),
        offeredIds(voice("absent", quality = 500).copy(isDownloaded = false), voice("here")),
    )

    @Test
    fun `quality comes before the home accent, and the home accent before the rest`() =
        assertEquals(
            listOf("premium-gb", "enhanced-us", "standard-au", "standard-gb"),
            offeredIds(
                voice("standard-gb", "en-GB"),
                voice("standard-au", "en-AU"),
                voice("enhanced-us", "en-US", quality = 400),
                voice("premium-gb", "en-GB", quality = 500),
            ),
        )

    @Test
    fun `the order does not depend on how the engine lists them`() {
        val voices = listOf(voice("b"), voice("a"), voice("c", "en-GB"), voice("d", "en-US"))

        assertEquals(
            offeredIds(*voices.toTypedArray()), offeredIds(*voices.reversed().toTypedArray()),
        )
    }

    @Test
    fun `a label names the accent and the quality`() = assertEquals(
        listOf("English (Australia) · Premium", "English (United Kingdom) · Standard"),
        offered(voice("a", quality = 500), voice("b", "en-GB")).map { it.label },
    )

    @Test
    fun `voices in one accent are told apart by number`() = assertEquals(
        listOf(
            "English (Australia) 1 · Enhanced",
            "English (Australia) 2 · Standard",
            "English (United Kingdom) · Standard",
        ),
        offered(voice("a"), voice("b", quality = 400), voice("c", "en-GB")).map { it.label },
    )

    @Test
    fun `quality names follow Android's scale`() = assertEquals(
        listOf("Standard", "Standard", "Enhanced", "Premium"),
        listOf(100, 300, 400, 500).map(VoiceCatalog::qualityName),
    )

    @Test
    fun `the stored voice is used while the phone has it, then the best one`() {
        val voices = offered(voice("best", quality = 500), voice("chosen"))
        fun resolved(id: String?) = VoiceCatalog.resolve(id, voices)?.id

        assertEquals("chosen", resolved("chosen"))
        assertEquals("best", resolved("uninstalled"))
        assertEquals("best", resolved(null))
        assertNull(VoiceCatalog.resolve("chosen", emptyList()))
    }

    @Test
    fun `fifty percent is normal speed and the ends are clamped`() = assertEquals(
        listOf(0.4f, 0.4f, 0.9f, 1f, 1.6f, 1.6f),
        listOf(0, 20, 45, 50, 80, 100).map(VoiceCatalog::speechRate),
    )
}
