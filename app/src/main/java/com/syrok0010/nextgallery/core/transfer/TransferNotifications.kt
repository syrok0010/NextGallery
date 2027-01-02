package com.syrok0010.nextgallery.core.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.getSystemService
import androidx.work.ForegroundInfo
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.asString

internal fun interface TransferNotificationIntent {
    fun create(context: Context): Intent
}

internal val defaultTransferNotificationIntent = TransferNotificationIntent { context ->
    context.packageManager.getLaunchIntentForPackage(
        context.packageName,
    ) ?: Intent(Intent.ACTION_MAIN)
}

internal data class TransferNotificationConfig(
    val channelId: String,
    @param:StringRes val channelNameRes: Int,
    @param:DrawableRes val smallIconRes: Int,
    val progressId: Int,
    val resultId: Int,
    val intentRequestCode: Int,
    @param:StringRes val preparingRes: Int,
    @param:StringRes val progressTitleRes: Int,
)

/** Progress and result notifications for a transfer worker; both open the transfers screen. */
internal class TransferNotifications(
    private val context: Context,
    private val config: TransferNotificationConfig,
    private val contentIntent: TransferNotificationIntent = defaultTransferNotificationIntent,
) {
    private val manager: NotificationManager = checkNotNull(context.getSystemService())

    fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(
                config.channelId,
                context.getString(config.channelNameRes),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    /** No activity means preparation; unknown size or server assembly shows a spinning bar. */
    fun progress(activity: TransferActivity? = null): Notification {
        val message = if (activity == null) {
            context.getString(config.preparingRes)
        } else {
            context.getString(config.progressTitleRes, activity.currentItem, activity.total)
        }
        val percent = activity?.percent
        return Notification
            .Builder(context, config.channelId)
            .setSmallIcon(config.smallIconRes)
            .setContentIntent(transfersIntent())
            .setContentTitle(message)
            .setContentText(activity?.let(::transferText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent ?: 0, percent == null)
            .build()
    }

    fun foregroundInfo(): ForegroundInfo =
        ForegroundInfo(
            config.progressId,
            progress(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )

    fun showProgress(activity: TransferActivity) =
        manager.notify(config.progressId, progress(activity))

    fun showResult(title: UiText, details: List<UiText>) {
        val lines = details.map { it.asString(context) }
        val notification = Notification
            .Builder(context, config.channelId)
            .setSmallIcon(config.smallIconRes)
            .setContentIntent(transfersIntent())
            .setContentTitle(title.asString(context))
            .apply {
                if (lines.isNotEmpty()) {
                    setContentText(lines.joinToString(" · "))
                    setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
                }
            }.setOnlyAlertOnce(true)
            .build()
        manager.notify(config.resultId, notification)
    }

    private fun transferText(activity: TransferActivity): String? {
        if (activity.verifying) return context.getString(R.string.upload_verifying)
        if (activity.saving) return context.getString(R.string.uploads_saving)
        val sent = activity.sentBytes ?: return null
        val sentSize = Formatter.formatShortFileSize(context, sent)
        val total = activity.totalBytes ?: return sentSize
        return context.getString(
            R.string.uploads_sent,
            sentSize,
            Formatter.formatShortFileSize(context, total),
        )
    }

    private fun transfersIntent(): PendingIntent =
        PendingIntent.getActivity(
            context,
            config.intentRequestCode,
            contentIntent.create(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
