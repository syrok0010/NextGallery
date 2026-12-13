package com.syrok0010.nextgallery.feature.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.core.content.getSystemService
import com.syrok0010.nextgallery.AppLinks
import com.syrok0010.nextgallery.MainActivity
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.asString

/** Progress and result notifications of [DownloadWorker]. */
internal class DownloadNotifications(private val context: Context) {
    private val manager: NotificationManager = checkNotNull(context.getSystemService())

    fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.download_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    fun progress(activity: DownloadActivity? = null): Notification {
        val message = if (activity == null) {
            context.getString(R.string.download_preparing)
        } else {
            context.getString(
                R.string.download_progress,
                (activity.processed + 1).coerceAtMost(activity.total),
                activity.total,
            )
        }
        val percent = activity?.percent
        return Notification
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentIntent(appIntent())
            .setContentTitle(message)
            .setContentText(activity?.let(::transferText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent ?: 0, percent == null)
            .build()
    }

    fun showProgress(activity: DownloadActivity) = manager.notify(PROGRESS_ID, progress(activity))

    fun showResult(result: DownloadResult) {
        val title = if (result.hasErrors) {
            context.getString(R.string.download_done_with_errors)
        } else {
            context.getString(R.string.download_done, result.downloaded)
        }
        val lines = if (result.hasErrors) {
            mediaDownloadDetails(result).map { it.asString(context) }
        } else {
            emptyList()
        }
        val notification = Notification
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentIntent(appIntent())
            .setContentTitle(title)
            .apply {
                if (lines.isNotEmpty()) {
                    setContentText(lines.joinToString(" · "))
                    setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
                }
            }.setOnlyAlertOnce(true)
            .build()
        manager.notify(RESULT_ID, notification)
    }

    private fun transferText(activity: DownloadActivity): String? {
        val progress = activity.current ?: return null
        val copiedSize = Formatter.formatShortFileSize(context, progress.sentBytes)
        val total = progress.totalBytes ?: return copiedSize
        return context.getString(
            R.string.uploads_sent,
            copiedSize,
            Formatter.formatShortFileSize(context, total),
        )
    }

    private fun appIntent(): PendingIntent =
        PendingIntent.getActivity(
            context,
            129,
            Intent(Intent.ACTION_VIEW, AppLinks.Transfers, context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        private const val CHANNEL_ID = "cloud-download"
        const val PROGRESS_ID = 44
        private const val RESULT_ID = 45
    }
}
