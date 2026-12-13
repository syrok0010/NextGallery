package com.syrok0010.nextgallery.core.transfer

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.await
import com.syrok0010.nextgallery.core.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Runs one WorkManager transfer pass with a dataSync foreground notification, throttled progress
 * updates, and a terminal result notification. Any unexpected failure retries with backoff so
 * appended runs are not failed along with it.
 */
internal suspend fun CoroutineWorker.runTransferPass(
    tag: String,
    notifications: TransferNotifications,
    activity: Flow<TransferActivity?>,
    drain: suspend () -> Boolean,
    result: suspend () -> Pair<UiText, List<UiText>>?,
): ListenableWorker.Result =
    try {
        notifications.createChannel()
        val foreground = try {
            setForeground(notifications.foregroundInfo())
            true
        } catch (_: IllegalStateException) {
            // Android refuses a foreground service from the background; WorkManager still runs
            // the pass within its background execution window.
            false
        }
        val retry = coroutineScope {
            val progress = launch {
                if (foreground) {
                    // Android drops bursts of notification updates; the delay leaves room for the result.
                    activity.filterNotNull().collect { active ->
                        notifications.showProgress(active)
                        delay(500L)
                    }
                }
            }
            drain().also { progress.cancel() }
        }
        result()?.let { (title, details) -> notifications.showResult(title, details) }
        if (retry) ListenableWorker.Result.retry() else ListenableWorker.Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(tag, "Transfer pass failed, retrying", error)
        ListenableWorker.Result.retry()
    }

/**
 * Schedules a unique network-constrained expedited transfer worker. By default a new run is
 * appended rather than replacing an active transfer; [replace] cuts short a worker in backoff.
 */
internal suspend inline fun <reified W : ListenableWorker> scheduleTransferWork(
    context: Context,
    workName: String,
    replace: Boolean = false,
) {
    val request = OneTimeWorkRequestBuilder<W>()
        .setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
        ).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .build()
    WorkManager
        .getInstance(context)
        .enqueueUniqueWork(
            workName,
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        ).await()
}
