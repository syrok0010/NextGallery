package com.syrok0010.nextgallery.app.ui

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.download.DownloadActivity
import com.syrok0010.nextgallery.feature.download.DownloadJobEntity
import com.syrok0010.nextgallery.feature.download.DownloadJobState
import com.syrok0010.nextgallery.feature.download.DownloadProblem
import com.syrok0010.nextgallery.feature.upload.UploadEntry
import com.syrok0010.nextgallery.feature.upload.UploadPhase

internal enum class TransferDirection(val icon: Int, val label: Int) {
    ToCloud(R.drawable.ic_cloud_upload, R.string.transfer_to_cloud),
    ToPhone(R.drawable.ic_download, R.string.transfer_to_phone),
}

internal enum class TransferPhase { Waiting, Active, Done, Existing, NameConflict, NeedsAttention, Cancelled }

internal data class TransferEntry(
    val id: String,
    val direction: TransferDirection,
    val name: String,
    val phase: TransferPhase,
    val local: MediaAssetRef.LocalContent? = null,
    val item: MediaItem? = null,
    val bytes: Long? = null,
    val totalBytes: Long? = null,
    val saving: Boolean = false,
    val problem: UiText? = null,
    val cancellable: Boolean = false,
    val retryLabel: Int? = null,
) {
    val key = "$direction:$id"
}

internal fun UploadEntry.asTransfer() = TransferEntry(
    id = id,
    direction = TransferDirection.ToCloud,
    name = selection.displayName,
    local = selection.local,
    phase = when (phase) {
        UploadPhase.Waiting -> TransferPhase.Waiting
        UploadPhase.Uploading -> TransferPhase.Active
        UploadPhase.Uploaded -> TransferPhase.Done
        UploadPhase.Existing -> TransferPhase.Existing
        UploadPhase.NameConflict -> TransferPhase.NameConflict
        UploadPhase.NeedsAttention -> TransferPhase.NeedsAttention
        UploadPhase.Cancelled -> TransferPhase.Cancelled
    },
    bytes = sentBytes,
    totalBytes = totalBytes ?: selection.local.sizeBytes,
    saving = saving,
    problem = problem,
    cancellable = cancellable,
    retryLabel = when {
        !retryable -> null
        phase == UploadPhase.NeedsAttention -> R.string.transfer_retry
        else -> R.string.uploads_retry_actions
    },
)

internal fun DownloadJobEntity.asTransfer(
    activity: DownloadActivity?,
    catalog: Map<MediaId, MediaItem>,
    hasAccess: Boolean,
): TransferEntry {
    val media = MediaId(mediaId)
    val current = activity?.takeIf { active && it.currentMediaId == media }
    val failed = state == DownloadJobState.Failed
    return TransferEntry(
        id = id,
        direction = TransferDirection.ToPhone,
        name = displayName,
        item = catalog[media],
        phase = when (state) {
            DownloadJobState.Queued -> if (current == null) TransferPhase.Waiting else TransferPhase.Active
            DownloadJobState.Done -> TransferPhase.Done
            DownloadJobState.Failed -> TransferPhase.NeedsAttention
            DownloadJobState.Cancelled -> TransferPhase.Cancelled
        },
        bytes = current?.copiedBytes,
        totalBytes = current?.totalBytes,
        problem = if (failed) uiText(when (if (hasAccess) problem else DownloadProblem.Access) {
            DownloadProblem.Access -> R.string.download_error_access
            DownloadProblem.Network -> R.string.download_error_network
            DownloadProblem.Remote -> R.string.download_error_remote
            DownloadProblem.Storage -> R.string.download_error_storage
            DownloadProblem.Link -> R.string.download_error_link
            DownloadProblem.Other, null -> R.string.download_error_other
        }) else null,
        cancellable = active || failed,
        retryLabel = R.string.transfer_retry.takeIf { failed && hasAccess },
    )
}
