package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.operation.OperationSummary
import com.syrok0010.nextgallery.core.transfer.TransferActivity
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText

internal data class DownloadResult(val downloaded: Int, val failed: Int) {
    val hasErrors: Boolean get() = failed > 0
}

internal fun downloadActivity(
    jobs: List<DownloadJobEntity>,
    passIds: Set<String>,
    transfer: TransferProgress?,
): TransferActivity? {
    val active = jobs.filter { it.active }
    if (active.isEmpty()) return null
    val inPass = jobs.filter { it.id in passIds || it.active }
    val processed = inPass.count { !it.active }
    val matchingTransfer = transfer?.takeIf { progress ->
        active.any { it.mediaId == progress.id }
    }
    return TransferActivity(
        processed = processed,
        total = inPass.size,
        activeMediaIds = active.map { MediaId(it.mediaId) },
        currentMediaId = matchingTransfer?.id?.let(::MediaId),
        currentProgress = matchingTransfer,
    )
}

internal fun downloadResult(jobs: List<DownloadJobEntity>): DownloadResult? {
    val unseen = jobs.filter { !it.active && !it.seen }
    if (unseen.isEmpty()) return null
    val downloaded = unseen.count { it.state == DownloadJobState.Done }
    val failed = unseen.count { it.state == DownloadJobState.Failed }
    return DownloadResult(downloaded, failed).takeIf { it.downloaded > 0 || it.failed > 0 }
}

internal fun DownloadResult.title(): UiText =
    if (hasErrors) {
        uiText(
            R.string.download_done_with_errors,
        )
    } else {
        uiText(R.string.download_done, downloaded)
    }

internal fun DownloadResult.details(): List<UiText> =
    if (hasErrors) mediaDownloadDetails(this) else emptyList()

internal fun downloadOperationSummaries(
    activity: TransferActivity?,
    result: DownloadResult?,
): List<OperationSummary> =
    buildList {
        activity?.let { running ->
            add(
                running.toOperationSummary(
                    kind = OperationKind.Download,
                    title = uiText(R.string.download_progress, running.currentItem, running.total),
                ),
            )
        }
        result?.let { done ->
            add(
                OperationSummary(
                    kind = OperationKind.Download,
                    title = done.title(),
                    details = done.details(),
                    state = if (done.hasErrors) OperationState.Attention else OperationState.Done,
                ),
            )
        }
    }

internal fun mediaDownloadDetails(result: DownloadResult): List<UiText> =
    buildList {
        if (result.downloaded > 0) add(uiText(R.string.download_done, result.downloaded))
        if (result.failed > 0) add(uiText(R.string.download_done_failed, result.failed))
    }
