package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationMediaActivity
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText

internal data class DownloadActivity(
    val processed: Int,
    val total: Int,
    val activeMediaIds: List<MediaId>,
    val current: TransferProgress?,
) {
    init {
        require(total > 0) { "DownloadActivity requires at least one item" }
    }

    val currentMediaId: MediaId?
        get() = current?.id?.let(::MediaId)

    val overallProgress: Float
        get() = ((processed + (current?.fraction ?: 0f)) / total).coerceIn(0f, 1f)

    val percent: Int
        get() = (overallProgress * 100f).toInt().coerceIn(0, 100)
}

internal data class DownloadResult(val downloaded: Int, val failed: Int) {
    val hasErrors: Boolean get() = failed > 0
}

internal fun downloadActivity(
    jobs: List<DownloadJobEntity>,
    passIds: Set<String>,
    transfer: TransferProgress?,
): DownloadActivity? {
    val active = jobs.filter { it.active }
    if (active.isEmpty()) return null
    val inPass = jobs.filter { it.id in passIds || it.active }
    val processed = inPass.count { !it.active }
    val matchingTransfer = transfer?.takeIf { progress ->
        active.any { it.mediaId == progress.id }
    }
    return DownloadActivity(
        processed = processed,
        total = inPass.size,
        activeMediaIds = active.map { MediaId(it.mediaId) },
        current = matchingTransfer,
    )
}

internal fun downloadResult(jobs: List<DownloadJobEntity>): DownloadResult? {
    val unseen = jobs.filter { !it.active && !it.seen }
    if (unseen.isEmpty()) return null
    val downloaded = unseen.count { it.state == DownloadJobState.Done }
    val failed = unseen.count { it.state == DownloadJobState.Failed }
    return DownloadResult(downloaded, failed).takeIf { it.downloaded > 0 || it.failed > 0 }
}

internal fun downloadOperationSnapshots(
    activity: DownloadActivity?,
    result: DownloadResult?,
): List<OperationStatusSnapshot> =
    buildList {
        activity?.let { running ->
            add(
                OperationStatusSnapshot(
                    kind = OperationKind.Download,
                    title = uiText(R.string.download_progress, running.processed, running.total),
                    running = true,
                    progress = running.overallProgress,
                    media = running.activeMediaIds.map { id ->
                        val itemProgress = if (id == running.currentMediaId) {
                            running.current?.fraction
                        } else {
                            null
                        }
                        OperationMediaActivity(id, itemProgress)
                    },
                ),
            )
        }
        result?.let { done ->
            add(
                OperationStatusSnapshot(
                    kind = OperationKind.Download,
                    title = if (done.hasErrors) {
                        uiText(R.string.download_done_with_errors)
                    } else {
                        uiText(R.string.download_done, done.downloaded)
                    },
                    details = if (done.hasErrors) mediaDownloadDetails(done) else emptyList(),
                    failed = done.hasErrors,
                ),
            )
        }
    }

internal fun mediaDownloadDetails(result: DownloadResult): List<UiText> =
    buildList {
        if (result.downloaded > 0) add(uiText(R.string.download_done, result.downloaded))
        if (result.failed > 0) add(uiText(R.string.download_done_failed, result.failed))
    }
