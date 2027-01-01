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
    LocalIndexing,
}

internal data class OperationMediaActivity(val mediaId: MediaId, val progress: Float? = null)

/** One summary for the status pill. The screen can display it directly or show its individual files. */
internal data class OperationSummary(
    val kind: OperationKind,
    val title: UiText,
    override val state: OperationState,
    val details: List<UiText> = emptyList(),
    override val progress: Float? = null,
    val blocksLogout: Boolean = true,
    val media: List<OperationMediaActivity> = emptyList(),
) : Operation {
    override val key = "summary:$kind"
}

/** A source owns its state machine; the app status surface only aggregates its snapshots. */
internal interface OperationStatusSource {
    val operations: StateFlow<List<OperationSummary>>

    fun consumeSucceeded()

    fun consumeAll()
}
