package com.syrok0010.nextgallery.feature.upload

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.core.content.getSystemService
import androidx.work.WorkManager
import androidx.work.await

/** Chooses the executor without creating a second source of queued upload jobs. */
internal object UploadScheduler {
    const val JOB_ID = 186

    suspend fun scheduleBackground(context: Context, delayMillis: Long = 0L) =
        UploadWorker.schedule(context, delayMillis = delayMillis)

    suspend fun scheduleManual(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            UploadWorker.schedule(context)
            return
        }
        WorkManager.getInstance(context).cancelUniqueWork(UploadWorker.WORK_NAME).await()
        val scheduler = checkNotNull(context.getSystemService<JobScheduler>())
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo
            .Builder(
                JOB_ID,
                ComponentName(context, UploadJobService::class.java),
            ).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setUserInitiated(true)
            .build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
            // A visible state can disappear between the check and schedule(). The journal remains
            // authoritative, so a regular worker is a safe fallback.
            UploadWorker.schedule(context, now = true)
        }
    }

    suspend fun restartManual(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            UploadWorker.schedule(context, now = true)
        } else {
            scheduleManual(context)
        }
    }
}
