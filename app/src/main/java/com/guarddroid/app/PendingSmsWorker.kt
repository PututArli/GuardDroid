package com.guarddroid.app

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker scheduled whenever an outbound SMS fails while offline /
 * in Airplane Mode. Android's system JobScheduler automatically wakes GuardDroid
 * in the background the moment connectivity returns, even if the app UI is closed.
 */
class PendingSmsWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val pending = PendingSmsQueue.popAll(applicationContext)
        if (pending.isEmpty()) return Result.success()

        val prefs = Prefs(applicationContext)
        var anyFailed = false
        for (item in pending) {
            val cmd = runCatching { Command.valueOf(item.command) }.getOrDefault(Command.LOCATE)
            val prefix = item.prefix.ifBlank { "Laporan tertunda (sinyal kembali):" }
            val ok = LocateService.executeDirect(
                context = applicationContext,
                command = cmd,
                sender = item.replyTo,
                prefix = prefix,
                triggerBody = "",
                prefs = prefs,
            )
            if (!ok) {
                anyFailed = true
                PendingSmsQueue.enqueue(applicationContext, item.replyTo, cmd, prefix, scheduleWorker = false)
            }
        }
        return if (anyFailed) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "PendingSmsWorker"
        private const val UNIQUE_NAME = "guarddroid_pending_sms_flush"

        fun schedule(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<PendingSmsWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    UNIQUE_NAME,
                    ExistingWorkPolicy.REPLACE,
                    req,
                )
                Log.i(TAG, "Scheduled PendingSmsWorker on network restore")
            }.onFailure {
                Log.w(TAG, "Failed to schedule PendingSmsWorker: ${it.message}")
            }
        }
    }
}
