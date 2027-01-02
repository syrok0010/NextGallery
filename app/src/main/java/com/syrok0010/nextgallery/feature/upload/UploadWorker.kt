package com.syrok0010.nextgallery.feature.upload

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
 * Runs the jobs of [UploadQueue] as one unique work. It knows nothing about why a file is uploaded:
 * the journal decides which steps remain after the transfer. A job that failed temporarily makes
 * the whole work retry with backoff, for as long as the user does not cancel it.
 */
internal class UploadWorker(
    context: Context,
    params: WorkerParameters,
    internal val queue: UploadQueue?,
    private val transfer: UploadTransfer?,
    contentIntent: TransferNotificationIntent = defaultTransferNotificationIntent,
) : CoroutineWorker(context, params) {
    private val notifications = uploadNotifications(context, contentIntent)

    override suspend fun doWork(): Result {
        val queue = queue ?: return Result.success()
        val transfer = transfer ?: return Result.success()
        return runTransferPass(
            tag = "UploadWorker",
            notifications = notifications,
            activity = queue.activity,
            drain = { queue.drain(transfer.newPass()::upload) },
            result = { queue.unseenResult()?.let { it.title() to it.details() } },
        )
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = notifications.foregroundInfo()

    companion object {
        private const val WORK_NAME = "uploads"

        /**
         * Makes sure a worker takes the waiting jobs. A run is appended to the existing one rather
         * than replacing it: a running transfer would restart and a worker in backoff would retry
         * at once. The appended run drains whatever the current one has missed.
         *
         * [now] replaces the work instead, for exactly that early retry: the user asks for it
         * while a worker waits out its backoff and none is transferring.
         */
        suspend fun schedule(context: Context, now: Boolean = false) =
            scheduleTransferWork<UploadWorker>(context, WORK_NAME, replace = now)
    }
}

internal fun uploadNotifications(
    context: Context,
    contentIntent: TransferNotificationIntent = defaultTransferNotificationIntent,
): TransferNotifications =
    TransferNotifications(
        context,
        TransferNotificationConfig(
            channelId = "cloud-upload",
            channelNameRes = R.string.upload_channel,
            smallIconRes = R.drawable.ic_cloud,
            progressId = 42,
            resultId = 43,
            intentRequestCode = 128,
            preparingRes = R.string.upload_preparing,
            progressTitleRes = R.string.upload_progress,
        ),
        contentIntent,
    )
