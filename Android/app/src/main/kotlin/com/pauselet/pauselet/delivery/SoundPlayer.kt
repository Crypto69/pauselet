package com.pauselet.pauselet.delivery

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

/** Plays the bundled chimes while the app is on screen. */
class SoundPlayer(private val context: Context) {
    private var player: MediaPlayer? = null

    fun play(name: String, route: SoundRoute) {
        release()
        val usage = when (route) {
            SoundRoute.POLITE -> AudioAttributes.USAGE_NOTIFICATION_EVENT
            SoundRoute.COACH -> AudioAttributes.USAGE_MEDIA
            SoundRoute.PIERCING -> AudioAttributes.USAGE_ALARM
        }
        val fresh = MediaPlayer()
        try {
            fresh.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            fresh.setDataSource(context, Notifier.bundledSound(context, name))
            fresh.setOnCompletionListener { if (player === it) release() else it.release() }
            fresh.prepare()
            fresh.start()
            player = fresh
        } catch (_: Exception) {
            // A chime is never worth an interrupted reminder.
            fresh.release()
        }
    }

    private fun release() {
        player?.release()
        player = null
    }
}
