package com.syrok0010.nextgallery.app.ui

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.transfer.TransferActivity
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.download.DownloadJobEntity
import com.syrok0010.nextgallery.feature.download.DownloadJobState
import com.syrok0010.nextgallery.feature.download.DownloadProblem
import com.syrok0010.nextgallery.feature.upload.UploadEntry
import com.syrok0010.nextgallery.feature.upload.UploadPhase

internal enum class TransferDirection(val icon: Int, val label: Int) {
    ToCloud(R.drawable.ic_cloud_upload, R.string.transfer_to_cloud),
    ToPhone(R.drawable.ic_download, R.string.transfer_to_phone),
}

internal sealed interface TransferPhase {
    data object Waiting : TransferPhase
    data object Active : TransferPhase
    data object Done : TransferPhase
    data object Existing : TransferPhase
    data object Cancelled : TransferPhase

    sealed class Error(val message: UiText, val retryLabel: Int?) : TransferPhase {
        data object NameConflict : Error(uiText(R.string.uploads_conflict), null)

        data class Upload(val problem: UiText) : Error(problem, R.string.transfer_retry)

        data class FollowUp(val problem: UiText) : Error(problem, R.string.uploads_retry_actions)

        data class Download(val problem: DownloadProblem, val hasAccess: Boolean) : Error(
            if (hasAccess) problem.message() else uiText(R.string.download_error_access),
            R.string.transfer_retry.takeIf { hasAccess },
        )
    }
}

private fun DownloadProblem.message() = uiText(
    when (this) {
        DownloadProblem.Access -> R.string.download_error_access
        DownloadProblem.Network -> R.string.download_error_network
        DownloadProblem.Remote -> R.string.download_error_remote
        DownloadProblem.Storage -> R.string.download_error_storage
        DownloadProblem.Link -> R.string.download_error_link
        DownloadProblem.Other -> R.string.download_error_other
    },
)

internal data class TransferOperation(
    val id: String,
    val direction: TransferDirection,
    val name: String,
    val phase: TransferPhase,
    val local: MediaAssetRef.LocalContent? = null,
    val item: MediaItem? = null,
    val bytes: Long? = null,
    val totalBytes: Long? = null,
    val saving: Boolean = false,
    val verifying: Boolean = false,
    val replacement: Boolean = false,
    val cancellable: Boolean = false,
) : Operation {
    override val key = "$direction:$id"
    override val state get() = when (phase) {
        TransferPhase.Waiting -> OperationState.Waiting
        TransferPhase.Active -> OperationState.Active
        // A conflict has no retry or cancellation left.
        TransferPhase.Error.NameConflict -> OperationState.Done
        is TransferPhase.Error -> OperationState.Attention
        else -> OperationState.Done
    }
    override val progress: Float?
        get() = if (bytes == null || totalBytes == null || saving || verifying) null
        else bytes.toFloat() / totalBytes.coerceAtLeast(1L)
}

internal fun UploadEntry.asTransferOperation() = TransferOperation(
    id = id,
    direction = TransferDirection.ToCloud,
    name = selection.displayName,
    local = selection.local,
    phase = when (phase) {
        UploadPhase.Waiting -> TransferPhase.Waiting
        UploadPhase.Uploading -> TransferPhase.Active
        UploadPhase.Uploaded, UploadPhase.Existing -> when {
            problem != null -> TransferPhase.Error.FollowUp(problem)
            phase == UploadPhase.Existing -> TransferPhase.Existing
            else -> TransferPhase.Done
        }
        UploadPhase.NameConflict -> TransferPhase.Error.NameConflict
        UploadPhase.NeedsAttention -> TransferPhase.Error.Upload(requireNotNull(problem))
        UploadPhase.Cancelled -> TransferPhase.Cancelled
    },
    bytes = sentBytes,
    totalBytes = totalBytes ?: selection.local.sizeBytes,
    saving = saving,
    verifying = verifying,
    replacement = selection.replacement != null,
    cancellable = cancellable,
)

internal fun DownloadJobEntity.asTransferOperation(
    activity: TransferActivity?,
    catalog: Map<MediaId, MediaItem>,
    hasAccess: Boolean,
): TransferOperation {
    val media = MediaId(mediaId)
    val current = activity?.currentProgress?.takeIf { active && activity.currentMediaId == media }
    val failed = state == DownloadJobState.Failed
    return TransferOperation(
        id = id,
        direction = TransferDirection.ToPhone,
        name = displayName,
        item = catalog[media],
        phase = when (state) {
            DownloadJobState.Queued -> if (current == null) TransferPhase.Waiting else TransferPhase.Active
            DownloadJobState.Done -> TransferPhase.Done
            DownloadJobState.Failed -> TransferPhase.Error.Download(problem ?: DownloadProblem.Other, hasAccess)
            DownloadJobState.Cancelled -> TransferPhase.Cancelled
        },
        bytes = current?.sentBytes,
        totalBytes = current?.totalBytes,
        cancellable = active || failed,
    )
}
