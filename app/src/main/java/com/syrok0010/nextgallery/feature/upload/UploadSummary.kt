package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.transfer.TransferActivity
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.pluralText
import com.syrok0010.nextgallery.core.ui.uiText

/** Results the user has not looked at yet. */
internal data class UploadResult(
    val files: Int,
    val uploaded: Int,
    val existing: Int = 0,
    val cancelled: Int = 0,
    val conflicts: Int = 0,
    val problems: List<UiText> = emptyList(),
) {
    val failed: Boolean get() = problems.isNotEmpty() || conflicts > 0
}

internal fun uploadActivity(
    rows: List<UploadJob>,
    pass: Set<String>,
    progress: TransferProgress?,
): TransferActivity? {
    val active = rows.filter { it.active }
    if (active.isEmpty()) return null
    val total = maxOf(pass.size, active.size)
    val verifyingJob = active.firstOrNull {
        it.state == TransferState.Verifying && it.executor != null
    }
    val runningJob = if (verifyingJob == null) {
        progress?.let { p ->
            active.firstOrNull { it.id == p.id && it.state == TransferState.Running }
        }
    } else {
        null
    }
    val current = verifyingJob ?: runningJob
    val matchingProgress = progress?.takeIf { runningJob != null }
    return TransferActivity(
        processed = (total - active.size).coerceAtLeast(0),
        total = total,
        activeMediaIds = active.map { MediaId(it.selection.mediaId) }.distinct(),
        currentMediaId = current?.selection?.mediaId?.let(::MediaId),
        currentProgress = matchingProgress,
        saving = matchingProgress?.saving == true,
        verifying = verifyingJob != null,
    )
}

internal fun uploadResult(rows: List<UploadJob>): UploadResult? {
    val shown = rows.filter { !it.seen && it.hasResult }
    if (shown.isEmpty()) return null
    return UploadResult(
        files = shown.size,
        uploaded = shown.count { it.state == TransferState.Accepted },
        existing = shown.count {
            it.state == TransferState.Accepted && it.receipt?.created == false
        },
        cancelled = shown.count { it.state == TransferState.Cancelled },
        conflicts = shown.count { it.state == TransferState.Conflict },
        problems = shown.filter { it.hasAttention }.map { it.problemText() }.distinct(),
    )
}

/** Title and lines shared by the status pill and the result notification. */
internal fun UploadResult.title(): UiText =
    if (failed) {
        uiText(
            R.string.upload_count,
            uploaded,
            files,
        )
    } else {
        uiText(R.string.upload_done, uploaded, files)
    }

internal fun UploadResult.details(): List<UiText> =
    buildList {
        addAll(problems)
        if (existing > 0) add(uiText(R.string.upload_existing_count, existing))
        if (cancelled > 0) add(uiText(R.string.upload_cancelled_count, cancelled))
        if (conflicts > 0) add(pluralText(R.plurals.upload_name_taken, conflicts, conflicts))
    }

internal fun uploadOperationSnapshots(
    activity: TransferActivity?,
    result: UploadResult?,
): List<OperationStatusSnapshot> =
    buildList {
        activity?.let { running ->
            add(
                running.toOperationSnapshot(
                    kind = OperationKind.Upload,
                    title = uiText(R.string.upload_progress, running.currentItem, running.total),
                ),
            )
        }
        result?.let { done ->
            add(
                OperationStatusSnapshot(
                    kind = OperationKind.Upload,
                    title = done.title(),
                    details = done.details(),
                    failed = done.failed,
                ),
            )
        }
    }
