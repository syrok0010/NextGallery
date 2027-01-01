package com.syrok0010.nextgallery.core.operation

internal interface Operation {
    /** Stable across moves between sections. */
    val key: String
    val state: OperationState

    /** In 0..1, or null when progress is unknown. */
    val progress: Float?
}

internal enum class OperationState { Attention, Active, Waiting, Done }
