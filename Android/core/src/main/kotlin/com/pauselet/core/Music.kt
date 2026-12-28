package com.pauselet.core

/**
 * What music, if any, a reminder starts when it fires.
 *
 * Music plays on the Mac only. The choice is still modelled here so a data
 * file that has one keeps it when it passes through an Android phone.
 */
sealed interface MusicChoice {
    /** Fire silently. The default for every reminder. */
    data object None : MusicChoice

    /** Play whatever playlist is set in Preferences. */
    data object DefaultPlaylist : MusicChoice

    /** Play this specific playlist, ignoring the Preferences default. */
    data class Playlist(val uri: String) : MusicChoice

    /**
     * The playlist to actually play, resolved against the global settings.
     * `null` means "play nothing": either the reminder opted out, or it asked
     * for the default and no default is configured.
     */
    fun resolvedUri(defaultPlaylistUri: String?): String? = when (this) {
        None -> null
        DefaultPlaylist -> defaultPlaylistUri?.ifEmpty { null }
        is Playlist -> uri.ifEmpty { null }
    }

    /** Whether music is switched on at all. */
    val isEnabled: Boolean get() = this != None
}

/** Parsing and validation for Spotify playlist references. */
object SpotifyUri {
    private const val ID_PATTERN = "[A-Za-z0-9_-]+"

    /**
     * The kinds of thing the Mac app is willing to play. Artists are
     * deliberately absent: an artist URI is not a playback context.
     */
    private val kinds = listOf("playlist", "album", "track")

    /**
     * Accepts a `spotify:playlist:ID` URI or an
     * `https://open.spotify.com/playlist/ID?si=...` share link (including the
     * localized `/intl-de/playlist/ID` form) and returns the canonical URI,
     * or `null` for anything it does not recognise.
     */
    fun normalize(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        for (kind in kinds) {
            val patterns = listOf(
                "spotify:$kind:($ID_PATTERN)",
                "spotify\\.com/(?:[A-Za-z0-9-]+/)?$kind/($ID_PATTERN)",
            )
            for (pattern in patterns) {
                val match = Regex(pattern, RegexOption.IGNORE_CASE).find(trimmed) ?: continue
                return "spotify:$kind:${match.groupValues[1]}"
            }
        }
        return null
    }

    /** Whether [uri] is exactly a canonical URI. */
    fun isValid(uri: String): Boolean =
        Regex("spotify:(?:${kinds.joinToString("|")}):$ID_PATTERN").matches(uri)

    /** A short human label for a URI. */
    fun describe(uri: String): String {
        val parts = uri.split(":")
        if (parts.size != 3) return uri
        return "${parts[1].lowercase().replaceFirstChar { it.uppercaseChar() }} · ${parts[2]}"
    }
}
