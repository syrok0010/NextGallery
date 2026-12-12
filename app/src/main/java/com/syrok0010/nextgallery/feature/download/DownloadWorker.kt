package com.syrok0010.nextgallery.feature.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Runs queued downloads of [MediaDownloadRepository] as one unique WorkManager job with a dataSync
 * foreground notification so large downloads continue in the background and survive process death.
 */
internal class DownloadWorker(
    context: Context,
    params: WorkerParameters,
    private val repository: MediaDownloadRepository?,
) : CoroutineWorker(context, params) {
    private val notifications = DownloadNotifications(context)

    override suspend fun doWork(): Result =
        try {
            if (run()) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("DownloadWorker", "Download pass failed, retrying", error)
            Result.retry()
        }

    private suspend fun run(): Boolean {
        val repository = repository ?: return false
        notifications.createChannel()
        val foreground = try {
            setForeground(getForegroundInfo())
            true
        } catch (_: IllegalStateException) {
            // Android refuses a foreground service from the background; WorkManager still runs
            // the pass within its background execution window.
            false
        }
        val retry = coroutineScope {
            val progress = launch { if (foreground) publishProgress(repository) }
            repository.drain().also { progress.cancel() }
        }
        repository.unseenResult()?.let(notifications::showResult)
        return retry
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(
            DownloadNotifications.PROGRESS_ID,
            notifications.progress(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )

    private suspend fun publishProgress(repository: MediaDownloadRepository) {
        repository.activity.filterNotNull().collect { activity ->
            notifications.showProgress(activity)
            delay(500L)
        }
    }

    companion object {
        private const val WORK_NAME = "downloads"

        suspend fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                ).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(
                    WORK_NAME,
                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                    request,
                ).await()
        }
    }
}
