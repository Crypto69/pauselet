package com.pauselet.core

import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The cross-platform persistence contract: the fixtures were written by the
 * real Mac app's Swift encoder, and this suite proves the Kotlin store reads
 * them and writes them back byte for byte.
 *
 * If one of these tests fails after a change, the change broke file
 * interchange with the other apps: fix the code, not the fixture.
 */
class GoldenFileTests {
    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.classLoader!!.getResourceAsStream(name)) { name }
            .use { it.readBytes() }

    @Test
    fun fullFixtureDecodesToTheExpectedValues() {
        val data = AppDataJson.decode(fixture("golden-full.json"))
        assertEquals(1, data.schemaVersion)
        assertEquals(3, data.reminders.size)
        assertEquals(3, data.events.size)

        val tilt = data.reminders[0]
        assertEquals(UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444"), tilt.id)
        assertEquals("Tilt Back", tilt.title)
        assertEquals(Schedule.Interval(60), tilt.schedule)
        assertEquals(Priority.CRITICAL, tilt.priority)
        assertTrue(tilt.isEnabled)
        assertEquals("figure.seated.side", tilt.symbolName)
        assertEquals(300, tilt.activityDurationSeconds)
        assertEquals("Submarine", tilt.soundName)
        assertNull(tilt.displaySeconds)
        assertEquals(MusicChoice.DefaultPlaylist, tilt.music)
        assertEquals(epoch(1_770_000_000), tilt.lastFiredAt)
        assertEquals(epoch(1_770_000_100), tilt.lastAcknowledgedAt)
        assertNull(tilt.snoozedUntil)
        assertEquals(epoch(1_760_000_000), tilt.createdAt)

        val stretch = data.reminders[1]
        // The escaped "\/" and the non-ASCII characters must both survive.
        assertEquals("Stretch & Range / Motion", stretch.title)
        assertEquals("Run through your physio stretches — café con calma.", stretch.message)
        assertEquals(Schedule.DailyAt(17, 0, 2), stretch.schedule)
        assertFalse(stretch.isEnabled)
        assertEquals(25, stretch.displaySeconds)
        assertEquals(MusicChoice.Playlist("spotify:playlist:37i9dQZF1DX4sWSpwq3LiO"), stretch.music)
        assertEquals(epoch(1_770_000_500), stretch.snoozedUntil)

        val call = data.reminders[2]
        assertEquals(Schedule.WeeklyAt(10, 30, setOf(4)), call.schedule)
        assertEquals(Priority.SUBTLE, call.priority)
        assertEquals(MusicChoice.None, call.music)
        assertEquals("", call.message)

        val settings = data.settings
        assertEquals(QuietHours(true, 21, 30, 6, 45), settings.quietHours)
        assertTrue(settings.isPaused)
        assertEquals(epoch(1_770_001_000), settings.pausedUntil)
        assertEquals(12, settings.snoozeMinutes)
        assertTrue(settings.launchAtLogin)
        assertFalse(settings.showsNextReminderInMenuBar)
        assertEquals("spotify:playlist:37i9dQZF1DX4sWSpwq3LiO", settings.defaultPlaylistUri)
        assertFalse(settings.musicEnabled)
        assertEquals(42, settings.musicVolume)

        assertEquals(ReminderEvent.Outcome.FIRED, data.events[0].outcome)
        assertEquals(ReminderEvent.Outcome.COMPLETED, data.events[1].outcome)
        assertEquals(ReminderEvent.Outcome.MISSED, data.events[2].outcome)
        assertEquals(tilt.id, data.events[0].reminderId)
        assertEquals("Stretch & Range / Motion", data.events[2].reminderTitle)
    }

    private fun assertReencodesIdentically(name: String) {
        val original = fixture(name)
        val reencoded = AppDataJson.encode(AppDataJson.decode(original))
        assertEquals(original.toString(Charsets.UTF_8), reencoded.toString(Charsets.UTF_8))
        assertContentEquals(original, reencoded)
    }

    @Test
    fun fullFixtureReencodesByteIdentically() = assertReencodesIdentically("golden-full.json")

    /**
     * Pins the awkward formatting corners: an empty events array, the empty
     * payload object of `music: none`, and every optional field absent.
     */
    @Test
    fun minimalFixtureReencodesByteIdentically() = assertReencodesIdentically("golden-minimal.json")

    /** A data file resaved by a BOM-writing Windows editor must still load. */
    @Test
    fun bomPrefixedFileStillDecodes() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val data = AppDataJson.decode(bom + fixture("golden-minimal.json"))
        assertEquals("Drink Water", data.reminders[0].title)
    }

    @Test
    fun macFileSurvivesALoadSaveCycleThroughTheStore() {
        val directory = Files.createTempDirectory("PauseletGolden").toFile()
        try {
            val file = File(directory, "data.json")
            file.writeBytes(fixture("golden-full.json"))
            val store = FileDataStore(file)
            store.save(store.load())
            assertContentEquals(fixture("golden-full.json"), file.readBytes())
        } finally {
            directory.deleteRecursively()
        }
    }
}
