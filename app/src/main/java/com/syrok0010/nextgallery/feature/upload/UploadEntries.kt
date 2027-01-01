package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.TransferProgress

import com.syrok0010.nextgallery.core.ui.UiText

internal enum class UploadPhase { Waiting, Uploading, Uploaded, Existing, NameConflict, NeedsAttention, Cancelled }

/** One file on the uploads screen. */
internal data class UploadEntry(
    val id: String,
    val selection: UploadSelection,
    val phase: UploadPhase,
    val percent: Int? = null,
    val sentBytes: Long? = null,
    val totalBytes: Long? = null,
    /** Every byte is sent and the server has not answered yet. */
    val saving: Boolean = false,
    val verifying: Boolean = false,
    /** Set while the file needs the user, also after upload when a follow-up failed. */
    val problem: UiText? = null,
    /** Unfinished work blocks logout, so the user can always cancel it. */
    val cancellable: Boolean = false,
    /** Retry the failed transfer or just the remaining steps if already uploaded. */
    val retryable: Boolean = false,
)

internal fun uploadEntries(rows: List<UploadJob>, progress: TransferProgress?): List<UploadEntry> =
    rows.map { row ->
        val phase = when (row.state) {
            TransferState.Pending, TransferState.Uncertain -> UploadPhase.Waiting
            TransferState.Running -> UploadPhase.Uploading
            TransferState.Accepted -> when {
                row.steps[FollowUp.Verify] == StepState.Pending -> if (row.waiting) UploadPhase.Waiting else UploadPhase.Uploading
                row.steps[FollowUp.Verify] == StepState.Suppressed -> UploadPhase.Cancelled
                row.receipt?.created == true -> UploadPhase.Uploaded
                else -> UploadPhase.Existing
            }
            TransferState.Conflict -> UploadPhase.NameConflict
            TransferState.Attention -> UploadPhase.NeedsAttention
            TransferState.Cancelled -> UploadPhase.Cancelled
        }
        val current = progress?.takeIf { it.id == row.id && row.state == TransferState.Running }
        UploadEntry(
            id = row.id,
            selection = row.selection,
            phase = phase,
            percent = current?.percent,
            sentBytes = current?.sentBytes,
            totalBytes = current?.totalBytes?.takeIf { it >= 0L },
            saving = current?.saving == true,
            verifying = row.steps[FollowUp.Verify] == StepState.Pending,
            problem = row.takeIf { it.hasAttention }?.problemText(),
            cancellable = row.unfinished,
            retryable = row.hasAttention && row.unfinished,
        )
    }
