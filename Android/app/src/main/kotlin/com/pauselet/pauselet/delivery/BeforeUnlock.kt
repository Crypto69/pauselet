package com.pauselet.pauselet.delivery

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.os.UserManager
import com.pauselet.pauselet.PauseletApp
import com.pauselet.pauselet.R
import java.time.Duration
import java.time.Instant

/**
 * Hands over to the app as soon as the phone is unlocked for the first time.
 * Android takes up to half a minute more to say that it has started up, and
 * until then an alarm would ring on without its name or a way to answer it.
 * Heard only by a process that was there before; [SystemReceiver] does the rest.
 */
class UnlockReceiver private constructor() : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.unregisterReceiver(this)
        PauseletApp.model(context).wakeAfterRestart()
    }

    companion object {
        fun register(app: Application) {
            if (app.getSystemService(UserManager::class.java).isUserUnlocked) return
            app.registerReceiver(UnlockReceiver(), IntentFilter(Intent.ACTION_USER_UNLOCKED))
        }
    }
}

/**
 * Keeps Critical alarms ringing after a restart, before the phone is unlocked
 * for the first time. Nothing of the user's can be read yet, so the alarm says
 * only that a reminder is waiting; its name appears once they unlock.
 *
 * Works from [BootStore] alone and never touches the app's model.
 */
class BeforeUnlockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Unlocked in the meantime: the app itself is in charge now.
        if (context.getSystemService(UserManager::class.java).isUserUnlocked) return
        val store = BootStore(context)
        val now = Instant.now()
        when (intent.action) {
            // One may have fallen due while the phone was starting up.
            Intent.ACTION_LOCKED_BOOT_COMPLETED, ACTION_RING -> {
                val from = maxOf(store.lastDelivery ?: Instant.EPOCH, now.minus(grace))
                val due = store.snapshot.due(from, now)
                if (due.isNotEmpty()) {
                    store.recordDelivery(due, now)
                    post(context, due.firstNotNullOfOrNull { it.sound }, isRinging = true)
                    arm(context, ACTION_QUIET, now.plus(ringLimit))
                }
            }
            ACTION_QUIET -> post(context, sound = null, isRinging = false)
            else -> return
        }
        store.snapshot.next(after = now)?.let { arm(context, ACTION_RING, it.fireDate) }
    }

    private fun arm(context: Context, action: String, at: Instant) {
        val pending = PendingIntent.getBroadcast(
            context, 0, Intent(context, BeforeUnlockReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (Alarms(context).canBeExact) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pending)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pending)
        }
    }

    private fun post(context: Context, sound: String?, isRinging: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = Channel(
            Channel.Kind.CRITICAL,
            if (sound == null) ChannelSound.None else ChannelSound.Bundled(sound),
        )
        if (manager.getNotificationChannel(channel.id) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    channel.id, channel.title, NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = channel.kind.description
                    enableVibration(channel.vibrates)
                    setSound(
                        sound?.let { Notifier.bundledSound(context, it) },
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                    )
                },
            )
        }
        val notification = Notification.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle("A Critical reminder is due")
            .setContentText("Unlock your phone to see it.")
            .setCategory(Notification.CATEGORY_ALARM)
            .build()
        if (isRinging) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        // Cancelled first: replacing it in place could let the sound run on.
        manager.cancel(Note.BOOT_TAG, 1)
        manager.notify(Note.BOOT_TAG, 1, notification)
    }

    private companion object {
        const val ACTION_RING = "com.pauselet.pauselet.RING_BEFORE_UNLOCK"
        const val ACTION_QUIET = "com.pauselet.pauselet.QUIET_BEFORE_UNLOCK"
        val ringLimit: Duration = Duration.ofMinutes(Note.RING_LIMIT_MINUTES)

        /** How late an alarm may still be delivered rather than written off. */
        val grace: Duration = Duration.ofMinutes(15)
    }
}
