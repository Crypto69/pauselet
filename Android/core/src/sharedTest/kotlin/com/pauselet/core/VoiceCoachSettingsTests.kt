package com.pauselet.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The voice coach preferences: absent from older files, and the voice
 * identifier only on disk when one was chosen.
 */
class VoiceCoachSettingsTests {
    @Test
    fun settingsWithoutVoiceCoachKeysDecodeToDefaults() {
        val legacy = """
            {
              "schemaVersion": 1,
              "reminders": [],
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
        """.trimIndent()

        val settings = AppDataJson.decode(legacy.toByteArray()).settings

        assertFalse(settings.voiceCoachEnabled)
        assertNull(settings.voiceCoachVoiceIdentifier)
        assertEquals(45, settings.voiceCoachRate)
    }

    @Test
    fun voiceIdentifierRoundTripsAndIsOmittedWhenNull() {
        val silent = AppDataJson.encode(AppData()).toString(Charsets.UTF_8)
        assertTrue("\"voiceCoachEnabled\" : false" in silent)
        assertTrue("\"voiceCoachRate\" : 45" in silent)
        assertFalse("voiceCoachVoiceIdentifier" in silent)

        val voice = "com.apple.voice.premium.en-AU.Zoe"
        val chosen = Settings(voiceCoachEnabled = true, voiceCoachVoiceIdentifier = voice)
        val data = AppDataJson.encode(AppData(settings = chosen))
        assertTrue("\"voiceCoachVoiceIdentifier\" : \"$voice\"" in data.toString(Charsets.UTF_8))
        assertEquals(chosen, AppDataJson.decode(data).settings)
    }
}
