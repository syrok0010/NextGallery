package com.syrok0010.nextgallery.feature.deletion

import kotlinx.serialization.Serializable

internal val DeletionTarget.requiresVerification: Boolean
    get() = scope == DeletionScope.PhoneOnly && identity.fileId != null

@Serializable
internal data class SkippedCopies(
    val total: Int = 0,
    val redacted: Int = 0,
    val different: Int = 0,
    val unreadable: Int = 0,
) {
    operator fun plus(other: SkippedCopies) =
        SkippedCopies(
            total + other.total,
            redacted + other.redacted,
            different + other.different,
            unreadable + other.unreadable,
        )
}

internal sealed interface VerificationResult {
    data class Completed(
        val targets: List<DeletionTarget>,
        val skipped: SkippedCopies = SkippedCopies(),
    ) : VerificationResult

    /** Stop the queue. No part of this batch could be confirmed safely. */
    data object Unavailable : VerificationResult
}

internal fun interface PhoneCopyVerification {
    suspend fun verify(targets: List<DeletionTarget>, onProgress: (Int) -> Unit): VerificationResult
}
