package com.syrok0010.nextgallery.app.ui

import com.syrok0010.nextgallery.core.operation.OperationState

internal sealed interface Operation {
    /** Stable across moves between sections. */
    val key: String
    val state: OperationState

    /** In 0..1, or null when progress is unknown. */
    val progress: Float?
}
