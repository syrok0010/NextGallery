package com.syrok0010.nextgallery.core.transfer

/** Outcome of submitting media items to a transfer queue. */
internal sealed interface EnqueueResult {
    data class Accepted(val count: Int) : EnqueueResult

    data object NothingToTransfer : EnqueueResult

    data object Rejected : EnqueueResult
}
