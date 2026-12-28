package com.pauselet.pauselet.coach

import java.util.Locale

/** The phone's voices worth offering, best first. */
object VoiceCatalog {
    /** A voice as the phone's speech engine lists it. */
    data class Installed(
        val id: String,
        val locale: Locale,
        /** Android's scale: 300 is normal, 400 high, 500 very high. */
        val quality: Int,
        val needsNetwork: Boolean = false,
        val isDownloaded: Boolean = true,
    )

    data class Voice(
        /** The engine's own identifier, the value stored in settings. */
        val id: String,
        /** "English (Australia) 2 · Enhanced". */
        val label: String,
    )

    /**
     * English voices only (the cues are English, so a voice in another
     * language would mangle them), ordered so the first is the one to use by
     * default: better quality first, since a good voice in a neighbouring
     * accent beats a tinny one in your own; then the user's own region.
     *
     * Voices that speak from a server are left out: the names of someone's
     * exercises must not leave the phone.
     */
    fun offered(installed: List<Installed>, homeRegion: String): List<Voice> {
        val sorted = installed
            .filter { it.locale.language == "en" && !it.needsNetwork && it.isDownloaded }
            .sortedWith(
                compareByDescending<Installed> { it.quality }
                    .thenByDescending { it.locale.country == homeRegion }
                    .thenBy { it.locale.toLanguageTag() }
                    .thenBy { it.id },
            )
        // Android voices have codes, not names, so two in one accent are told
        // apart by number.
        val sameLabel = sorted.groupBy(::name)
        return sorted.map { voice ->
            val twins = sameLabel.getValue(name(voice))
            val number = if (twins.size > 1) " ${twins.indexOf(voice) + 1}" else ""
            Voice(voice.id, "${name(voice)}$number · ${qualityName(voice.quality)}")
        }
    }

    /** The stored voice if this phone still has it, otherwise the best one. */
    fun resolve(identifier: String?, offered: List<Voice>): Voice? =
        offered.firstOrNull { it.id == identifier } ?: offered.firstOrNull()

    private fun name(voice: Installed) = voice.locale.getDisplayName(Locale.ENGLISH)

    fun qualityName(quality: Int): String = when {
        quality >= 500 -> "Premium"
        quality >= 400 -> "Enhanced"
        else -> "Standard"
    }

    /**
     * `Settings.voiceCoachRate` is a percentage with 50 as normal; Android
     * counts 1.0 as normal. The ends are clamped to where speech is still
     * speech rather than a drawl or a blur.
     */
    fun speechRate(percent: Int): Float = percent.coerceIn(20, 80) / 50f
}
