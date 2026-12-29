package com.pauselet.pauselet.delivery

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import java.time.Instant
import java.util.UUID

/** Arms [WakePlan]s with Android's alarm service. */
class Alarms(private val context: Context) {
    private val manager = context.getSystemService(AlarmManager::class.java)

    val canBeExact: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()

    fun arm(plan: WakePlan) {
        for (slot in 0 until WakePlan.DEPTH) {
            set(Intents.wake(context, "urgent-$slot"), plan.urgent.getOrNull(slot), isUrgent = true)
            set(Intents.wake(context, "gentle-$slot"), plan.gentle.getOrNull(slot), isUrgent = false)
        }
    }

    fun armRingLimit(reminderId: UUID, at: Instant?) =
        set(Intents.ringLimit(context, reminderId), at, isUrgent = false)

    private fun set(intent: PendingIntent, at: Instant?, isUrgent: Boolean) {
        if (at == null) {
            manager.cancel(intent)
            return
        }
        val millis = at.toEpochMilli()
        try {
            when {
                // Not allowed to be punctual: the best Android then offers.
                !canBeExact ->
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, intent)
                // The one kind that battery saving never holds back.
                isUrgent -> manager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(millis, Intents.openApp(context)), intent,
                )
                else -> manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, intent)
            }
        } catch (_: SecurityException) {
            // The permission was withdrawn between the question and the call.
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, intent)
        }
    }
}
