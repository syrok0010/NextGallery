package com.syrok0010.nextgallery.core.operation

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.ui.UiText
import kotlinx.coroutines.flow.StateFlow

/** The operation kinds that can be shown in the library status surface. */
internal enum class OperationKind {
    Upload,
    Download,
    AddToAlbum,
    RemoveFromAlbum,
    Delete,
    VerifyCopies,
    CopyIssues,
    LocalIndexing,
}

internal enum class OperationState { Attention, Active, Waiting, Done }

internal data class OperationMediaActivity(val mediaId: MediaId, val progress: Float? = null)

/** Compact state for the status pill, media tiles and logout. */
internal data class OperationSummary(
    val kind: OperationKind,
    val title: UiText,
    val state: OperationState,
    val details: List<UiText> = emptyList(),
    val progress: Float? = null,
    val blocksLogout: Boolean = true,
    val media: List<OperationMediaActivity> = emptyList(),
)

/** A source owns its state machine; the app status surface only aggregates its snapshots. */
internal interface OperationStatusSource {
    val operations: StateFlow<List<OperationSummary>>

    fun consumeSucceeded()

    fun consumeAll()
}
