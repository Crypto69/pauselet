package com.pauselet.core

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Covers the two things that decide whether music works: turning whatever the
 * user pasted into a URI, and deciding which playlist a reminder plays.
 */
class MusicTests {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    // MARK: - Link normalization

    /**
     * Every form a user can plausibly paste must land on the same URI. The
     * share link is what the Spotify UI actually puts on the clipboard, so it
     * is the important one.
     */
    @Test
    fun everyPlaylistInputFormNormalizesToTheSameUri() {
        val inputs = listOf(
            "spotify:playlist:37i9dQZF1DX4sWSpwq3LiO",
            "https://open.spotify.com/playlist/37i9dQZF1DX4sWSpwq3LiO",
            "https://open.spotify.com/playlist/37i9dQZF1DX4sWSpwq3LiO?si=abc123",
            "  https://open.spotify.com/playlist/37i9dQZF1DX4sWSpwq3LiO?si=x&pt=y  ",
        )
        for (input in inputs) {
            assertEquals(
                "spotify:playlist:37i9dQZF1DX4sWSpwq3LiO", SpotifyUri.normalize(input),
                "failed to normalize: $input",
            )
        }
    }

    /** Spotify's localized share links carry a path segment before the kind. */
    @Test
    fun localizedShareLinkNormalizes() {
        assertEquals(
            "spotify:playlist:37i9dQZF1DX4sWSpwq3LiO",
            SpotifyUri.normalize(
                "https://open.spotify.com/intl-de/playlist/37i9dQZF1DX4sWSpwq3LiO",
            ),
        )
    }

    /**
     * Albums and tracks are worth accepting: "play this one calming album" is
     * a reasonable thing to want from a relaxation reminder.
     */
    @Test
    fun albumsAndTracksAreAccepted() {
        assertEquals(
            "spotify:album:1DFixLWuPkv3KT3TnV35m3",
            SpotifyUri.normalize("https://open.spotify.com/album/1DFixLWuPkv3KT3TnV35m3"),
        )
        assertEquals(
            "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
            SpotifyUri.normalize("spotify:track:4cOdK2wGLETKBW3PvgPWqT"),
        )
    }

    @Test
    fun garbageInputIsRejected() {
        for (input in listOf("", "   ", "hello", "https://example.com/playlist/abc", "spotify:")) {
            assertNull(SpotifyUri.normalize(input), "should reject: $input")
        }
    }

    /**
     * On the Mac the validator is the last line of defence before a string is
     * interpolated into AppleScript source, so anything carrying script syntax
     * must fail it even if it also contains something URI-shaped.
     */
    @Test
    fun validationRejectsAnythingCarryingScriptSyntax() {
        val hostile = listOf(
            """spotify:playlist:abc" & (do shell script "echo pwned") & """ + "\"",
            "spotify:playlist:abc\"\nend tell\ntell application \"Finder\"",
            "spotify:playlist:abc def",
            "spotify:playlist:",
            "not a uri",
        )
        for (input in hostile) {
            assertFalse(SpotifyUri.isValid(input), "should be invalid: $input")
        }
    }

    /**
     * A quoted payload must not survive normalization either: the ID charset
     * stops at the quote, so what comes back is a clean URI.
     */
    @Test
    fun normalizationStripsTrailingScriptPayload() {
        val normalized = SpotifyUri.normalize(
            """spotify:playlist:abc123" & (do shell script "echo pwned")""",
        )
        assertEquals("spotify:playlist:abc123", normalized)
        assertTrue(SpotifyUri.isValid(normalized.orEmpty()))
    }

    @Test
    fun validUrisPassValidation() {
        assertTrue(SpotifyUri.isValid("spotify:playlist:37i9dQZF1DX4sWSpwq3LiO"))
        assertTrue(SpotifyUri.isValid("spotify:album:1DFixLWuPkv3KT3TnV35m3"))
        // Share-link IDs can carry - and _.
        assertTrue(SpotifyUri.isValid("spotify:playlist:ab-cd_ef"))
    }

    // MARK: - Choosing what plays

    private fun reminder(title: String, music: MusicChoice = MusicChoice.None) =
        Reminder(title = title, schedule = Schedule.Interval(60), music = music)

    @Test
    fun reminderWithNoMusicPlaysNothing() {
        val settings = Settings(defaultPlaylistUri = "spotify:playlist:abc")
        // Built without naming the music at all: silence is the default.
        val reminder = Reminder(title = "Water", schedule = Schedule.Interval(60))
        assertNull(settings.playlistUri(reminder))
    }

    @Test
    fun defaultChoiceFollowsTheSettingsPlaylist() {
        val settings = Settings(defaultPlaylistUri = "spotify:playlist:abc")
        assertEquals(
            "spotify:playlist:abc",
            settings.playlistUri(reminder("Tilt", MusicChoice.DefaultPlaylist)),
        )
    }

    /**
     * Opting into the default before setting one must be silent rather than an
     * error: the user simply has not finished setting up yet.
     */
    @Test
    fun defaultChoiceWithNoDefaultConfiguredPlaysNothing() {
        val settings = Settings(defaultPlaylistUri = null)
        assertNull(settings.playlistUri(reminder("Tilt", MusicChoice.DefaultPlaylist)))
    }

    /**
     * The per-reminder playlist is the point of the feature: different music
     * for different reminders.
     */
    @Test
    fun perReminderPlaylistOverridesTheDefault() {
        val settings = Settings(defaultPlaylistUri = "spotify:playlist:global")
        assertEquals(
            "spotify:playlist:calm",
            settings.playlistUri(reminder("Tilt", MusicChoice.Playlist("spotify:playlist:calm"))),
        )
    }

    /**
     * The master switch has to beat every per-reminder choice, or "silence
     * everything for this meeting" would not work.
     */
    @Test
    fun masterSwitchSilencesEveryReminder() {
        val settings =
            Settings(defaultPlaylistUri = "spotify:playlist:global", musicEnabled = false)
        val usesDefault = reminder("A", MusicChoice.DefaultPlaylist)
        val usesOwn = reminder("B", MusicChoice.Playlist("spotify:playlist:calm"))
        assertNull(settings.playlistUri(usesDefault))
        assertNull(settings.playlistUri(usesOwn))
    }

    // MARK: - Backwards compatibility

    /**
     * Adding these fields must not make an existing install fail to decode.
     * [ReminderEngine] reacts to a decode failure by falling back to the
     * starter set, which would silently wipe every reminder the user has.
     */
    @Test
    fun dataWrittenBeforeMusicExistedStillDecodes() {
        val legacy = """
            {
              "schemaVersion": 1,
              "reminders": [{
                "id": "9E1B4A2C-1F3D-4B5E-8A7C-0D2E3F4A5B6C",
                "title": "Tilt Back",
                "message": "Tilt your chair back.",
                "schedule": { "interval": { "minutes": 60 } },
                "priority": "critical",
                "isEnabled": true,
                "symbolName": "figure.seated.side",
                "createdAt": 1700000000
              }],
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

        val data = AppDataJson.decode(legacy.toByteArray())

        assertEquals(1, data.reminders.size)
        assertEquals("Tilt Back", data.reminders[0].title)
        // Absent music must read as "no music", not as a decode failure.
        assertEquals(MusicChoice.None, data.reminders[0].music)
        assertNull(data.settings.defaultPlaylistUri)
        // The master switch defaults on, so adding a playlist later is enough
        // to make music work without hunting for a second toggle.
        assertTrue(data.settings.musicEnabled)
    }

    /** A reminder carrying music must survive a full save/load cycle. */
    @Test
    fun musicChoiceRoundTripsThroughTheStore() {
        val store = FileDataStore(File(temporaryFolder.root, "data.json"))
        val original = AppData(
            reminders = listOf(
                reminder("Tilt", MusicChoice.Playlist("spotify:playlist:calm")),
                reminder("Water", MusicChoice.DefaultPlaylist),
            ),
            settings = Settings(
                defaultPlaylistUri = "spotify:playlist:global",
                musicEnabled = true,
                musicVolume = 42,
            ),
        )

        store.save(original)
        val loaded = store.load()

        assertEquals(MusicChoice.Playlist("spotify:playlist:calm"), loaded.reminders[0].music)
        assertEquals(MusicChoice.DefaultPlaylist, loaded.reminders[1].music)
        assertEquals("spotify:playlist:global", loaded.settings.defaultPlaylistUri)
        assertEquals(42, loaded.settings.musicVolume)
    }
}
