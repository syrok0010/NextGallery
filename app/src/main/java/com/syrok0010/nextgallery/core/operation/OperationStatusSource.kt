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

/** Presentation-neutral data published by one long-lived operation. */
internal data class OperationStatusSnapshot(
    val kind: OperationKind,
    val title: UiText,
    val details: List<UiText> = emptyList(),
    val running: Boolean = false,
    val progress: Float? = null,
    val failed: Boolean = false,
    /** Whether an in-flight snapshot blocks logging out from the app menu. */
    val blocksLogout: Boolean = true,
    val media: List<OperationMediaActivity> = emptyList(),
)

/** A source owns its state machine; the app status surface only aggregates its snapshots. */
internal interface OperationStatusSource {
    val operations: StateFlow<List<OperationStatusSnapshot>>

    fun consumeSucceeded()

    fun consumeAll()
}
