package com.pauselet.pauselet.delivery

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.pauselet.pauselet.MainActivity
import com.pauselet.pauselet.TakeoverActivity
import java.util.UUID

/**
 * Every `PendingIntent` the app hands to Android, so that the identity rules
 * live in one place: Android tells two apart by action and data, not by
 * extras, and treats equal ones as the same.
 */
object Intents {
    const val ACTION_WAKE = "com.pauselet.pauselet.WAKE"
    const val ACTION_RING_LIMIT = "com.pauselet.pauselet.RING_LIMIT"
    const val ACTION_COMPLETE = "com.pauselet.pauselet.COMPLETE"
    const val ACTION_SNOOZE = "com.pauselet.pauselet.SNOOZE"
    const val ACTION_DISMISS = "com.pauselet.pauselet.DISMISS"
    const val ACTION_CLEAR = "com.pauselet.pauselet.CLEAR"
    const val ACTION_OPEN = "com.pauselet.pauselet.OPEN"

    private const val EXTRA_BY_PERSON = "byPerson"

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private fun data(kind: String, value: String): Uri =
        Uri.Builder().scheme("pauselet").authority(kind).appendPath(value).build()

    fun reminderId(intent: Intent?): UUID? = intent?.data?.lastPathSegment
        ?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    /** The notification a [ACTION_CLEAR] button belongs to. */
    fun tag(intent: Intent): String? = intent.data?.lastPathSegment

    fun openedByPerson(intent: Intent): Boolean = intent.getBooleanExtra(EXTRA_BY_PERSON, false)

    /** One wake-up alarm, by [slot]. */
    fun wake(context: Context, slot: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, AlarmReceiver::class.java).setAction(ACTION_WAKE).setData(data("wake", slot)),
        FLAGS,
    )

    fun ringLimit(context: Context, reminderId: UUID): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, AlarmReceiver::class.java).setAction(ACTION_RING_LIMIT)
            .setData(data("ring", reminderId.toString())),
        FLAGS,
    )

    /** A button on a notification, or a swipe that clears it. */
    fun respond(context: Context, action: String, id: String): PendingIntent =
        PendingIntent.getBroadcast(
            context, 0,
            Intent(context, ResponseReceiver::class.java).setAction(action)
                .setData(data("reminder", id)),
            FLAGS,
        )

    /** Opens the app: the clock shown beside a pending alarm, a preview, a warning. */
    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, mainScreen(context), FLAGS,
    )

    fun mainScreen(context: Context): Intent = Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** A tap on a reminder's notification: done, and show me the app. */
    fun completeAndOpen(context: Context, reminderId: UUID): PendingIntent =
        PendingIntent.getActivity(
            context, 0,
            Intent(context, OpenReminderActivity::class.java).setAction(ACTION_OPEN)
                .setData(data("reminder", reminderId.toString()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            FLAGS,
        )

    /**
     * Opens the takeover for a reminder. The phone uses the one marked not
     * [byPerson] when an alarm rings on the lock screen; a tap uses the other.
     */
    fun takeover(context: Context, reminderId: UUID, byPerson: Boolean): PendingIntent =
        PendingIntent.getActivity(
            context, 0,
            takeoverScreen(context)
                .setAction(if (byPerson) ACTION_OPEN else ACTION_WAKE)
                .setData(data("reminder", reminderId.toString()))
                .putExtra(EXTRA_BY_PERSON, byPerson),
            FLAGS,
        )

    /** Shows whatever takeover the model has up. */
    fun takeoverScreen(context: Context): Intent = Intent(context, TakeoverActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
}
