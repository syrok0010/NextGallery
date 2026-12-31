package com.syrok0010.nextgallery.feature.deletion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** Android 16 rejects larger MediaStore mutation requests outright. */
internal const val MAX_MEDIASTORE_REQUEST = 2000

/** Only a pending operation is saved. Waiting for Android must never launch a second request. */
@Serializable
internal data class PendingDeletion(
    val current: List<DeletionTarget>,
    val remaining: List<DeletionTarget> = emptyList(),
    val step: DeletionStep = DeletionStep.RequestDeletion,
)

internal enum class DeletionStep { OfferAccess, WaitingForSettings, RequestDeletion, WaitingForDeletion }

/** One operation at a time. Only confirmed batches reach the caller. */
internal class PhoneDeletion(
    restored: PendingDeletion? = null,
    private val onConfirmed: (List<DeletionTarget>) -> Unit,
) {
    private val pending = MutableStateFlow(restored)
    val state = pending.asStateFlow()

    fun start(targets: List<DeletionTarget>, offerAccess: () -> Boolean) {
        if (pending.value != null || targets.isEmpty()) return
        if (targets.none { it.phoneSource != null }) return onConfirmed(targets)
        val batch = prepareBatch(targets)
        pending.value = if (offerAccess()) batch.copy(step = DeletionStep.OfferAccess) else batch
    }

    /** Split before the next phone copy. Cloud-only targets keep their place without using a slot. */
    private fun prepareBatch(targets: List<DeletionTarget>): PendingDeletion {
        var phones = 0
        for ((index, target) in targets.withIndex()) {
            if (target.phoneSource == null) continue
            if (phones == MAX_MEDIASTORE_REQUEST) {
                return PendingDeletion(targets.subList(0, index), targets.subList(index, targets.size))
            }
            phones++
        }
        return PendingDeletion(targets)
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
            pending.value = batch.copy(step = DeletionStep.RequestDeletion)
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
        onConfirmed(batch.current)
        pending.value = if (batch.remaining.isEmpty()) null else prepareBatch(batch.remaining)
    }

    fun cancel() {
        pending.value = null
    }
}
