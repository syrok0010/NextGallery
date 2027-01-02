package com.syrok0010.nextgallery.feature.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.transfer.TransferNotificationConfig
import com.syrok0010.nextgallery.core.transfer.TransferNotificationIntent
import com.syrok0010.nextgallery.core.transfer.TransferNotifications
import com.syrok0010.nextgallery.core.transfer.defaultTransferNotificationIntent
import com.syrok0010.nextgallery.core.transfer.runTransferPass
import com.syrok0010.nextgallery.core.transfer.scheduleTransferWork

/**
 * Runs queued downloads of [MediaDownloadRepository] as one unique WorkManager job with a dataSync
 * foreground notification so large downloads continue in the background and survive process death.
 */
internal class DownloadWorker(
    context: Context,
    params: WorkerParameters,
    private val repository: MediaDownloadRepository?,
    contentIntent: TransferNotificationIntent = defaultTransferNotificationIntent,
) : CoroutineWorker(context, params) {
    private val notifications = downloadNotifications(context, contentIntent)

    override suspend fun doWork(): Result {
        val repository = repository ?: return Result.success()
        return runTransferPass(
            tag = "DownloadWorker",
            notifications = notifications,
            activity = repository.activity,
            drain = repository::drain,
            result = { repository.unseenResult()?.let { it.title() to it.details() } },
        )
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = notifications.foregroundInfo()

    companion object {
        private const val WORK_NAME = "downloads"

        suspend fun schedule(context: Context) =
            scheduleTransferWork<DownloadWorker>(context, WORK_NAME)
    }
}

internal fun downloadNotifications(
    context: Context,
    contentIntent: TransferNotificationIntent = defaultTransferNotificationIntent,
): TransferNotifications =
    TransferNotifications(
        context,
        TransferNotificationConfig(
            channelId = "cloud-download",
            channelNameRes = R.string.download_channel,
            smallIconRes = R.drawable.ic_download,
            progressId = 44,
            resultId = 45,
            intentRequestCode = 129,
            preparingRes = R.string.download_preparing,
            progressTitleRes = R.string.download_progress,
        ),
        contentIntent,
    )
