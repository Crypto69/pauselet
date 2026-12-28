package com.pauselet.pauselet.delivery

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Bundle
import android.provider.Settings.System as SystemSettings
import com.pauselet.pauselet.R
import java.util.UUID

/** Turns [Note]s into Android notifications. */
class Notifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun post(note: Note) {
        createChannel(note.channel)
        manager.notify(note.tag, ID, build(note))
    }

    fun cancel(tag: String) = manager.cancel(tag, ID)

    fun shown(): List<ShownNote> = manager.activeNotifications.mapNotNull { shown ->
        val extras = shown.notification.extras
        val kind = Note.Kind.entries.firstOrNull { it.name == extras.getString(EXTRA_KIND) }
            ?: return@mapNotNull null
        val id = extras.getString(EXTRA_REMINDER)
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ShownNote(shown.tag ?: return@mapNotNull null, kind, id)
    }

    private fun build(note: Note): Notification {
        val builder = Notification.Builder(context, note.channel.id)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(note.title)
            .setAutoCancel(true)
            .setShowWhen(true)
            .addExtras(
                Bundle().apply {
                    putString(EXTRA_KIND, note.kind.name)
                    note.reminderId?.let { putString(EXTRA_REMINDER, it.toString()) }
                },
            )
        if (note.body.isNotEmpty()) {
            builder.setContentText(note.body)
                .setStyle(Notification.BigTextStyle().bigText(note.body))
        }
        // Without this Android may fold several reminders into one line, and a
        // folded reminder is a missed one.
        builder.setGroup(note.tag)
        builder.setCategory(
            if (note.opensTakeover) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER,
        )
        note.expiresAt?.let {
            builder.setTimeoutAfter(maxOf(1L, it.toEpochMilli() - System.currentTimeMillis()))
        }
        for (button in note.buttons) builder.addAction(action(button, note))
        addDestinations(builder, note)

        val notification = builder.build()
        if (note.kind == Note.Kind.RINGING) {
            // Android itself repeats the sound until the notification goes:
            // no service to keep alive, and it rings on even if the phone ends
            // Pauselet's process.
            notification.flags = notification.flags or Notification.FLAG_INSISTENT
        }
        return notification
    }

    private fun addDestinations(builder: Notification.Builder, note: Note) {
        val id = note.reminderId
        when (note.kind) {
            Note.Kind.REMINDER -> if (id != null) {
                builder.setContentIntent(Intents.completeAndOpen(context, id))
                builder.setDeleteIntent(
                    Intents.respond(context, Intents.ACTION_DISMISS, id.toString()),
                )
            }
            Note.Kind.RINGING, Note.Kind.WAITING -> if (id != null) {
                // Opening it is not answering it, so the tap does not clear it;
                // the model does, once the takeover is really up.
                builder.setAutoCancel(false)
                builder.setContentIntent(Intents.takeover(context, id, byPerson = true))
                builder.setDeleteIntent(
                    Intents.respond(context, Intents.ACTION_DISMISS, id.toString()),
                )
                if (note.kind == Note.Kind.RINGING) {
                    builder.setFullScreenIntent(
                        Intents.takeover(context, id, byPerson = false), true,
                    )
                }
            }
            Note.Kind.WARNING, Note.Kind.PREVIEW ->
                builder.setContentIntent(Intents.openApp(context))
        }
    }

    private fun action(button: Note.Button, note: Note): Notification.Action {
        val id = note.reminderId
        val intent = when {
            // Clearing is all a warning's button or a preview's ever does.
            button == Note.Button.GOT_IT || id == null ->
                Intents.respond(context, Intents.ACTION_CLEAR, note.tag)
            button == Note.Button.DONE ->
                Intents.respond(context, Intents.ACTION_COMPLETE, id.toString())
            else -> Intents.respond(context, Intents.ACTION_SNOOZE, id.toString())
        }
        return Notification.Action.Builder(null, button.title, intent).build()
    }

    private fun createChannel(channel: Channel) {
        if (manager.getNotificationChannel(channel.id) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                channel.id, channel.title,
                if (channel.isIntrusive) {
                    NotificationManager.IMPORTANCE_HIGH
                } else {
                    NotificationManager.IMPORTANCE_LOW
                },
            ).apply {
                description = channel.kind.description
                enableVibration(channel.vibrates)
                setSound(soundUri(channel.sound), attributes(channel))
                // The user decides what the lock screen shows of each kind; by
                // default a reminder is there to be read at a glance.
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    private fun soundUri(sound: ChannelSound): Uri? = when (sound) {
        ChannelSound.None -> null
        ChannelSound.SystemDefault -> SystemSettings.DEFAULT_NOTIFICATION_URI
        is ChannelSound.Bundled -> bundledSound(context, sound.name)
    }

    private fun attributes(channel: Channel): AudioAttributes = AudioAttributes.Builder()
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .setUsage(
            if (channel.usesAlarmVolume) {
                AudioAttributes.USAGE_ALARM
            } else {
                AudioAttributes.USAGE_NOTIFICATION
            },
        )
        .build()

    companion object {
        /** The tag alone tells notifications apart. */
        private const val ID = 1
        private const val EXTRA_KIND = "pauselet.kind"
        private const val EXTRA_REMINDER = "pauselet.reminder"

        /**
         * By name rather than by number: a channel keeps this address for as
         * long as the app is installed, and resource numbers change with every
         * build.
         */
        fun bundledSound(context: Context, name: String): Uri = Uri.Builder()
            .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(context.packageName)
            .appendPath("raw").appendPath(name.lowercase())
            .build()
    }
}
