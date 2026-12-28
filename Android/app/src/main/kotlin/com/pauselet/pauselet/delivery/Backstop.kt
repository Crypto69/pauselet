package com.pauselet.pauselet.delivery

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pauselet.pauselet.PauseletApp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Once an hour or so, checks that nothing was missed and arms the alarms
 * again. Alarms are the way reminders arrive; this is for the phone that
 * quietly dropped them.
 */
class Backstop(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = withContext(Dispatchers.Main) {
        PauseletApp.model(applicationContext).wake()
        Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "backstop", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<Backstop>(1, TimeUnit.HOURS).build(),
            )
        }
    }
}
