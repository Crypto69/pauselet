package com.pauselet.pauselet

import android.app.Application
import android.content.Context
import android.os.Build
import com.pauselet.core.AIImportController
import com.pauselet.core.AppData
import com.pauselet.core.DefaultReminders
import com.pauselet.core.FileDataStore
import com.pauselet.core.InMemoryDataStore
import com.pauselet.core.RatingPrompter
import com.pauselet.core.ReminderEngine
import com.pauselet.pauselet.coach.SpeechCoach
import com.pauselet.pauselet.delivery.AndroidPlatform
import com.pauselet.pauselet.delivery.Backstop
import com.pauselet.pauselet.delivery.ClockWatch
import com.pauselet.pauselet.delivery.UnlockReceiver
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Builds the app's one [AppModel], the first time something needs it: a screen,
 * an alarm, or a button on a notification. Not in `onCreate`, because the
 * process may be started before the phone's first unlock, when the user's data
 * cannot be read yet.
 */
class PauseletApp : Application() {
    override fun onCreate() {
        super.onCreate()
        UnlockReceiver.register(this)
    }

    val speech: SpeechCoach by lazy { SpeechCoach(this) }

    val model: AppModel by lazy {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // An unwritable disk keeps the app usable for the session.
        val store = if (filesDir.canWrite()) {
            FileDataStore(File(filesDir, FileDataStore.FILE_NAME))
        } else {
            InMemoryDataStore(AppData(reminders = DefaultReminders.starterSet()))
        }
        Backstop.schedule(this)
        ClockWatch(this).start()
        AppModel(
            engine = ReminderEngine(store),
            platform = AndroidPlatform(this),
            speech = { settings ->
                speech.takeIf { settings.voiceCoachEnabled }?.also {
                    it.voiceIdentifier = settings.voiceCoachVoiceIdentifier
                    it.rate = settings.voiceCoachRate
                }
            },
            ai = AIImportController(KeystoreSecretStore(this), scope),
            rating = RatingPrompter(
                mode = RatingPrompter.mode(isFromPlay, BuildConfig.RATING_OVERRIDE),
                version = BuildConfig.VERSION_NAME,
                store = PreferencesRatingStore(this),
                scope = scope,
            ),
            scope = scope,
        )
    }

    /** Only a copy Google Play installed may ask for a rating there. */
    private val isFromPlay: Boolean
        get() {
            val installer = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    packageManager.getInstallSourceInfo(packageName).installingPackageName
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.getInstallerPackageName(packageName)
                }
            }.getOrNull()
            return installer == "com.android.vending"
        }

    companion object {
        fun of(context: Context): PauseletApp = context.applicationContext as PauseletApp

        fun model(context: Context): AppModel = of(context).model
    }
}
