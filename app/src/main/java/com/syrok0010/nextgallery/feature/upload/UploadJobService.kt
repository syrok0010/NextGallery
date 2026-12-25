package com.syrok0010.nextgallery.feature.upload

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.core.transfer.executeTransferPass
import com.syrok0010.nextgallery.di.AuthenticatedGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

/** Executes a visible-app upload as an Android 14+ user-initiated data transfer job. */
internal class UploadJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null
    private var queue: UploadQueue? = null
    private var params: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        this.params = params
        val koin = GlobalContext.get()
        val authenticated = koin.get<AuthenticatedGraph>().startIfSignedIn(koin.get<SessionStore>())
        val scope = authenticated ?: return finish(params)
        val queue = scope.get<UploadQueue>()
        val notifications = uploadNotifications(this)
        notifications.createChannel()
        setNotification(
            params,
            notifications.jobNotificationId(),
            notifications.progress(),
            JOB_END_NOTIFICATION_POLICY_REMOVE,
        )
        this.queue = queue
        running = serviceScope.launch {
            try {
                val transfer = UploadTransfer(
                    contentResolver,
                    scope.get<NextcloudTransport>(),
                    scope.get<MemoriesApiClient>(),
                    queue,
                )
                val pass = executeTransferPass(
                    tag = "UploadJobService",
                    notifications = notifications,
                    activity = queue.activity,
                    drain = { queue.drainResult(transfer::upload) },
                    result = { queue.unseenResult()?.let { it.title() to it.details() } },
                    prepare = { true },
                )
                if (pass.retry) {
                    UploadScheduler.scheduleBackground(
                        applicationContext,
                        pass.retryAfterMillis ?: 0L,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                jobFinished(params, false)
                running = null
                this@UploadJobService.queue = null
                this@UploadJobService.params = null
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val job = running ?: return false
        running = null
        val queue = queue
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            params.stopReason == JobParameters.STOP_REASON_USER
        ) {
            serviceScope.launch {
                queue?.stopByUser()
                job.cancel()
            }
        } else {
            job.cancel()
            serviceScope.launch {
                UploadScheduler.scheduleBackground(applicationContext)
            }
        }
        return false
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun finish(params: JobParameters): Boolean {
        jobFinished(params, false)
        return false
    }
}
