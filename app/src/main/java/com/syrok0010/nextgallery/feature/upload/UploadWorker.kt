package com.syrok0010.nextgallery.feature.upload

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.transfer.TransferNotificationConfig
import com.syrok0010.nextgallery.core.transfer.TransferNotifications
import com.syrok0010.nextgallery.core.transfer.executeTransferPass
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
    private val transport: NextcloudTransport?,
    private val memories: MemoriesApiClient?,
) : CoroutineWorker(context, params) {
    private val notifications = uploadNotifications(context)

    override suspend fun doWork(): Result {
        val queue = queue ?: return Result.success()
        val transport = transport ?: return Result.success()
        val memories = memories ?: return Result.success()
        val transfer =
            UploadTransfer(applicationContext.contentResolver, transport, memories, queue)
        val pass = executeTransferPass(
            tag = "UploadWorker",
            notifications = notifications,
            activity = queue.activity,
            drain = { queue.drainResult(transfer::upload) },
            result = { queue.unseenResult()?.let { it.title() to it.details() } },
            prepare = {
                try {
                    setForeground(notifications.foregroundInfo())
                    true
                } catch (_: IllegalStateException) {
                    false
                }
            },
        )
        return if (pass.retryAfterMillis != null) {
            schedule(context = applicationContext, delayMillis = pass.retryAfterMillis)
            Result.success()
        } else if (pass.retry) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = notifications.foregroundInfo()

    companion object {
        internal const val WORK_NAME = "uploads"

        /**
         * Makes sure a worker takes the waiting jobs. A run is appended to the existing one rather
         * than replacing it: a running transfer would restart and a worker in backoff would retry
         * at once. The appended run drains whatever the current one has missed.
         *
         * [now] replaces the work instead, for exactly that early retry: the user asks for it
         * while a worker waits out its backoff and none is transferring.
         */
        suspend fun schedule(context: Context, now: Boolean = false, delayMillis: Long = 0L) =
            scheduleTransferWork<UploadWorker>(
                context,
                WORK_NAME,
                replace = now,
                initialDelayMillis = delayMillis,
            )
    }
}

internal fun uploadNotifications(context: Context): TransferNotifications =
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
    )
