package com.syrok0010.nextgallery.feature.deletion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** Android 16 rejects larger MediaStore mutation requests outright. */
internal const val MAX_MEDIASTORE_REQUEST = 2000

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

private fun List<CopyIssue>.summary() = SkippedCopies(
    total = size,
    redacted = count { it.problem == CopyProblem.Redacted },
    different = count { it.problem == CopyProblem.Different },
    unreadable = count { it.problem == CopyProblem.Unreadable },
)

/** Only a pending operation is saved. Waiting for Android must never launch a second request. */
@Serializable
internal data class PendingDeletion(
    val current: List<DeletionTarget>,
    val remaining: List<DeletionTarget> = emptyList(),
    val skipped: SkippedCopies = SkippedCopies(),
    val step: DeletionStep = current.firstStep(),
)

internal enum class DeletionStep { OfferAccess, WaitingForSettings, Verify, RequestDeletion, WaitingForDeletion }

private fun List<DeletionTarget>.firstStep() =
    if (any { it.requiresVerification }) DeletionStep.Verify else DeletionStep.RequestDeletion

internal sealed interface DeletionNotice {
    data object VerificationUnavailable : DeletionNotice
    data class Skipped(val copies: SkippedCopies) : DeletionNotice
}

/** One operation at a time. Only confirmed batches reach the caller. */
internal class PhoneDeletion(
    restored: PendingDeletion? = null,
    private val onNotice: (DeletionNotice) -> Unit,
    private val onConfirmed: (List<DeletionTarget>) -> Unit,
) {
    // A check can go stale while the process is gone. Repeat it only before launch.
    private val pending = MutableStateFlow(
        if (restored?.step == DeletionStep.RequestDeletion) {
            restored.copy(step = restored.current.firstStep())
        } else {
            restored
        },
    )
    val state = pending.asStateFlow()

    fun start(targets: List<DeletionTarget>, offerAccess: () -> Boolean) {
        if (pending.value != null || targets.isEmpty()) return
        if (targets.none { it.phoneSource != null }) return onConfirmed(targets)
        val batch = prepareBatch(targets)
        pending.value = if (offerAccess()) batch.copy(step = DeletionStep.OfferAccess) else batch
    }

    /** Split before the next phone copy. Cloud-only targets keep their place without using a slot. */
    private fun prepareBatch(targets: List<DeletionTarget>, skipped: SkippedCopies = SkippedCopies()): PendingDeletion {
        var phones = 0
        for ((index, target) in targets.withIndex()) {
            if (target.phoneSource == null) continue
            if (phones == MAX_MEDIASTORE_REQUEST) {
                return PendingDeletion(targets.subList(0, index), targets.subList(index, targets.size), skipped)
            }
            phones++
        }
        return PendingDeletion(targets, skipped = skipped)
    }

    fun openSettings() {
        val batch = pending.value ?: return
        if (batch.step == DeletionStep.OfferAccess) {
            pending.value = batch.copy(step = DeletionStep.WaitingForSettings)
        }
    }

    /** Access is optional. Returning from Settings and declining the offer both resume deletion. */
    fun continueAfterAccess() {
        val batch = pending.value ?: return
        if (batch.step == DeletionStep.OfferAccess || batch.step == DeletionStep.WaitingForSettings) {
            pending.value = batch.copy(step = batch.current.firstStep())
        }
    }

    fun onVerificationResult(batch: PendingDeletion, result: VerificationResult) {
        if (pending.value !== batch || batch.step != DeletionStep.Verify) return
        when (result) {
            VerificationResult.Unavailable -> {
                cancel()
                onNotice(DeletionNotice.VerificationUnavailable)
            }

            is VerificationResult.Completed -> {
                val checked = batch.copy(
                    current = result.targets,
                    skipped = batch.skipped + result.issues.summary(),
                    step = DeletionStep.RequestDeletion,
                )
                if (checked.current.phoneCount == 0) finishBatch(checked) else pending.value = checked
            }
        }
    }

    fun requestDeletion(batch: PendingDeletion, launch: (List<DeletionTarget>) -> Unit) {
        if (pending.value !== batch || batch.step != DeletionStep.RequestDeletion) return
        pending.value = batch.copy(step = DeletionStep.WaitingForDeletion)
        launch(batch.current)
    }

    fun onDeletionResult(confirmed: Boolean) {
        val batch = pending.value ?: return
        if (batch.step != DeletionStep.WaitingForDeletion) return
        if (!confirmed) return cancel()
        finishBatch(batch)
    }

    private fun finishBatch(batch: PendingDeletion) {
        if (batch.current.isNotEmpty()) onConfirmed(batch.current)
        if (batch.remaining.isNotEmpty()) {
            pending.value = prepareBatch(batch.remaining, batch.skipped)
            return
        }
        pending.value = null
        if (batch.skipped.total > 0) onNotice(DeletionNotice.Skipped(batch.skipped))
    }

    fun cancel() {
        pending.value = null
    }
}
