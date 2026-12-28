package com.pauselet.pauselet.delivery

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.pauselet.pauselet.NoteResponse
import com.pauselet.pauselet.PauseletApp

/** An alarm went off: something may be due, or has rung for long enough. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val model = PauseletApp.model(context)
        when (intent.action) {
            Intents.ACTION_WAKE -> model.wake()
            Intents.ACTION_RING_LIMIT -> Intents.reminderId(intent)?.let(model::ringLimitReached)
        }
    }
}

/** A button on a notification, or a swipe that cleared it. */
class ResponseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intents.ACTION_CLEAR) {
            Intents.tag(intent)?.let { Notifier(context).cancel(it) }
            return
        }
        val id = Intents.reminderId(intent) ?: return
        val response = when (intent.action) {
            Intents.ACTION_COMPLETE -> NoteResponse.COMPLETE
            Intents.ACTION_SNOOZE -> NoteResponse.SNOOZE
            Intents.ACTION_DISMISS -> NoteResponse.DISMISS
            else -> return
        }
        PauseletApp.model(context).respond(id, response)
    }
}

/**
 * Moments when Android has dropped the alarms, or when the ones it holds no
 * longer mean what they did.
 */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> PauseletApp.model(context).wakeAfterRestart()
            Intent.ACTION_TIMEZONE_CHANGED -> PauseletApp.model(context).wakeAfterDowntime()
            Intent.ACTION_TIME_CHANGED ->
                PauseletApp.model(context).clockMoved(by = ClockWatch(context).movement())

            Intent.ACTION_MY_PACKAGE_REPLACED,
            android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            -> PauseletApp.model(context).wake()
        }
    }
}

/**
 * A tap on a reminder's notification: it counts as Done, as on the iPhone, and
 * opens the app. Has no screen of its own.
 */
class OpenReminderActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Intents.reminderId(intent)?.let {
            PauseletApp.model(this).respond(it, NoteResponse.COMPLETE)
        }
        startActivity(Intents.mainScreen(this))
        finish()
    }
}
