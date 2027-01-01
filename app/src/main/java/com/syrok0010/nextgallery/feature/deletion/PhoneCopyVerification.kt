package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.network.dav.DavFile
import com.syrok0010.nextgallery.core.phone.PhoneVersion

internal val DeletionTarget.requiresVerification: Boolean
    get() = scope == DeletionScope.PhoneOnly && identity.fileId != null

internal enum class CopyProblem { Redacted, Different, Unreadable, Unverified }

internal data class CopyVersion(val phone: PhoneVersion, val cloud: DavFile)

internal data class CopyIssue(
    val target: DeletionTarget,
    val problem: CopyProblem,
    val version: CopyVersion? = null,
)

internal sealed interface VerificationResult {
    data class Completed(
        val targets: List<DeletionTarget>,
        val issues: List<CopyIssue> = emptyList(),
        val verified: Map<DeletionTarget, CopyVersion> = emptyMap(),
    ) : VerificationResult

    /** Stop the queue. No part of this batch could be confirmed safely. */
    data object Unavailable : VerificationResult
}

internal fun interface PhoneCopyVerification {
    suspend fun verify(
        targets: List<DeletionTarget>,
        verified: Map<DeletionTarget, CopyVersion>,
        onProgress: (Int) -> Unit,
    ): VerificationResult

    suspend fun verify(targets: List<DeletionTarget>, onProgress: (Int) -> Unit) =
        verify(targets, emptyMap(), onProgress)
}
