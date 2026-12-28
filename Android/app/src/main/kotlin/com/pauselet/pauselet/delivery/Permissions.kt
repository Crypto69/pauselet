package com.pauselet.pauselet.delivery

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit

/** What the phone currently lets Pauselet do, and where each is changed. */
data class Permissions(
    val notifications: Notifications,
    val exactAlarms: Boolean,
    val fullScreen: Boolean,
    /** False when the user (or the phone's maker) has put the app under restriction. */
    val background: Boolean,
) {
    enum class Notifications { ALLOWED, DENIED, NOT_ASKED }

    companion object {
        private const val KEY_ASKED = "askedForNotifications"

        fun read(context: Context): Permissions {
            val manager = context.getSystemService(NotificationManager::class.java)
            return Permissions(
                notifications = when {
                    manager.areNotificationsEnabled() -> Notifications.ALLOWED
                    canAskForNotifications(context) -> Notifications.NOT_ASKED
                    else -> Notifications.DENIED
                },
                exactAlarms = Alarms(context).canBeExact,
                fullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                    manager.canUseFullScreenIntent(),
                background = Build.VERSION.SDK_INT < Build.VERSION_CODES.P ||
                    !context.getSystemService(ActivityManager::class.java).isBackgroundRestricted,
            )
        }

        /** Whether the phone's own question can still be put to the user. */
        fun canAskForNotifications(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED && !memory(context).getBoolean(KEY_ASKED, false)

        fun rememberAsked(context: Context) =
            memory(context).edit { putBoolean(KEY_ASKED, true) }

        private fun memory(context: Context) =
            context.getSharedPreferences("permissions", Context.MODE_PRIVATE)

        fun notificationSettings(context: Context): Intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

        fun exactAlarmSettings(context: Context): Intent =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri(context))
            } else {
                appSettings(context)
            }

        fun fullScreenSettings(context: Context): Intent =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, uri(context))
            } else {
                appSettings(context)
            }

        /** The app's own page, which is where every maker keeps its battery limits. */
        fun appSettings(context: Context): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri(context))

        private fun uri(context: Context) = Uri.fromParts("package", context.packageName, null)
    }
}
