package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.operation.OperationSummary
import com.syrok0010.nextgallery.core.ui.uiText
import java.util.UUID
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Android 16 rejects larger MediaStore mutation requests outright. */
internal const val MAX_MEDIASTORE_REQUEST = 2000

internal enum class PhoneDeletionMode { Trash, Permanent }

@Serializable
internal data class PendingDeletion(
    val current: List<DeletionTarget>,
    val remaining: List<DeletionTarget> = emptyList(),
    val mode: PhoneDeletionMode = PhoneDeletionMode.Trash,
    val origin: String = "",
    val step: DeletionStep = current.firstStep(),
    val needsContinue: Boolean = current.any { it.requiresVerification },
    // A fast cancel + restart with the same files must restart the effect as well.
    val requestId: String = UUID.randomUUID().toString(),
    // Evidence only lives through the current session. A restored request must verify again.
    @Transient val verified: Map<DeletionTarget, CopyVersion> = emptyMap(),
) {
    // Reporting a file must never change the key of the effect running this batch.
    @Transient val checks = MutableStateFlow(persistentHashMapOf<DeletionTarget, CopyCheck>())

    fun report(check: CopyCheck) {
        checks.update { it.put(check.target, check) }
    }
}

internal enum class DeletionStep { OfferAccess, WaitingForSettings, Verify, AwaitConfirmation, RequestDeletion, WaitingForDeletion }

private fun List<DeletionTarget>.firstStep() =
    if (any { it.requiresVerification }) DeletionStep.Verify else DeletionStep.RequestDeletion

/** One session owns the queue. Screens only observe confirmations while they are mounted. */
internal class PhoneDeletion(
    private val scope: CoroutineScope,
    private val enqueueReplacement: suspend (CopyIssue) -> Boolean,
    private val onConfirmed: (PhoneDeletionMode, List<DeletionTarget>, String) -> Unit,
) : OperationStatusSource {
    private val pending = MutableStateFlow<PendingDeletion?>(null)
    val state = pending.asStateFlow()
    private val problems = MutableStateFlow<List<CopyIssue>>(emptyList())
    val issues = problems.asStateFlow()
    private val listeners = mutableMapOf<String, (List<DeletionTarget>) -> Unit>()
    private var continued = false

    override val operations = combine(state, issues) { batch, errors ->
        buildList {
            if (batch?.step == DeletionStep.Verify) {
                add(OperationSummary(OperationKind.VerifyCopies, uiText(R.string.delete_verifying), state = OperationState.Active))
            }
            if (batch?.step == DeletionStep.AwaitConfirmation) {
                val title = when (batch.mode) {
                    PhoneDeletionMode.Permanent -> R.string.copy_permanent_pending
                    PhoneDeletionMode.Trash -> R.string.copy_confirmation_pending
                }
                add(OperationSummary(OperationKind.VerifyCopies, uiText(title, batch.current.phoneCount), state = OperationState.Attention))
            }
            if (errors.isNotEmpty()) {
                add(OperationSummary(OperationKind.CopyIssues, uiText(R.string.copy_attention, errors.size), state = OperationState.Attention))
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    // Closing a status popup must not discard choices the user has yet to make.
    override fun consumeSucceeded() = Unit
    override fun consumeAll() = Unit

    fun observe(origin: String, onApplied: (List<DeletionTarget>) -> Unit): () -> Unit {
        listeners[origin] = onApplied
        return { listeners.remove(origin) }
    }

    fun restore(batch: PendingDeletion) {
        if (pending.value != null) return
        pending.value = if (batch.step == DeletionStep.RequestDeletion) batch.copy(step = batch.current.firstStep()) else batch
    }

    fun start(
        targets: List<DeletionTarget>,
        mode: PhoneDeletionMode = PhoneDeletionMode.Trash,
        origin: String = "",
        offerAccess: () -> Boolean,
    ): Boolean {
        if (pending.value != null || targets.isEmpty()) return false
        if (targets.none { it.phoneSource != null }) {
            confirm(mode, origin, targets)
            return true
        }
        val selected = targets.mediaIds.toSet()
        problems.value = problems.value.filterNot { it.target.identity.mediaId in selected }
        val batch = prepareBatch(targets, mode, origin)
        pending.value = if (offerAccess()) batch.copy(step = DeletionStep.OfferAccess) else batch
        return true
    }

    private fun prepareBatch(targets: List<DeletionTarget>, mode: PhoneDeletionMode, origin: String): PendingDeletion {
        var phones = 0
        for ((index, target) in targets.withIndex()) {
            if (target.phoneSource == null) continue
            if (phones == MAX_MEDIASTORE_REQUEST) {
                return PendingDeletion(targets.subList(0, index), targets.subList(index, targets.size), mode, origin)
            }
            phones++
        }
        return PendingDeletion(targets, mode = mode, origin = origin)
    }

    fun openSettings() {
        val batch = pending.value ?: return
        if (batch.step == DeletionStep.OfferAccess) pending.value = batch.copy(step = DeletionStep.WaitingForSettings)
    }

    fun continueAfterAccess() {
        val batch = pending.value ?: return
        if (batch.step == DeletionStep.OfferAccess || batch.step == DeletionStep.WaitingForSettings) {
            pending.value = batch.copy(step = batch.current.firstStep())
        }
    }

    fun exclude(batch: PendingDeletion, target: DeletionTarget) {
        if (pending.value !== batch || batch.step !in listOf(DeletionStep.Verify, DeletionStep.AwaitConfirmation)) return
        val current = batch.current - target
        val remaining = batch.remaining - target
        if (current.phoneCount == 0) {
            finishBatch(batch.copy(current = current))
            return
        }
        // A new effect can reuse earlier matches only after revalidating their versions.
        val matches = batch.checks.value.values.filterIsInstance<CopyCheck.Match>().associate { it.target to it.version }
        pending.value = batch.copy(current = current, remaining = remaining, verified = (batch.verified + matches) - target)
    }

    fun onVerificationResult(batch: PendingDeletion, result: VerificationResult) {
        if (pending.value !== batch || batch.step != DeletionStep.Verify) return
        val attempted = batch.current.mediaIds.toSet()
        val previous = problems.value.filterNot { it.target.identity.mediaId in attempted }
        when (result) {
            VerificationResult.Unavailable -> {
                problems.value = previous + batch.current.filter { it.requiresVerification }.map { CopyIssue(it, CopyProblem.Offline) }
                cancel()
            }
            is VerificationResult.Completed -> {
                problems.value = previous + result.issues
                val checked = batch.copy(current = result.targets, step = DeletionStep.RequestDeletion, verified = result.verified)
                if (checked.current.phoneCount == 0) finishBatch(checked) else pending.value = checked
            }
        }
    }

    /** Permission to show Android's prompt is transient and scoped to the visible Operations screen. */
    fun continueDeletion() {
        val batch = pending.value ?: return
        if (batch.step != DeletionStep.AwaitConfirmation) return
        continued = true
        pending.value = batch.copy(step = batch.current.firstStep())
    }

    fun leaveOperations() { continued = false }

    fun requestDeletion(
        batch: PendingDeletion,
        foreground: Boolean = true,
        canManage: Boolean = true,
        launch: (List<DeletionTarget>) -> Unit,
    ) {
        if (pending.value !== batch || batch.step != DeletionStep.RequestDeletion) return
        val promptAllowed = continued
        continued = false
        if (!foreground || (batch.needsContinue && !canManage && !promptAllowed)) {
            pending.value = batch.copy(step = DeletionStep.AwaitConfirmation)
            return
        }
        pending.value = batch.copy(step = DeletionStep.WaitingForDeletion)
        launch(batch.current)
    }

    fun onDeletionResult(confirmed: Boolean) {
        val batch = pending.value ?: return
        if (batch.step != DeletionStep.WaitingForDeletion) return
        if (!confirmed) return cancel()
        finishBatch(batch)
    }

    private fun confirm(mode: PhoneDeletionMode, origin: String, targets: List<DeletionTarget>, id: String = UUID.randomUUID().toString()) {
        onConfirmed(mode, targets, id)
        listeners[origin]?.invoke(targets)
        val ids = targets.mediaIds.toSet()
        problems.value = problems.value.filterNot { it.target.identity.mediaId in ids }
    }

    private fun finishBatch(batch: PendingDeletion) {
        continued = false
        if (batch.current.isNotEmpty()) confirm(batch.mode, batch.origin, batch.current, batch.requestId)
        pending.value = batch.remaining.takeIf { it.isNotEmpty() }?.let { prepareBatch(it, batch.mode, batch.origin) }
    }

    fun cancel() {
        continued = false
        pending.value = null
    }

    fun skipAll() {
        problems.value = emptyList()
    }

    fun skip(issue: CopyIssue) {
        val batch = pending.value
        if (batch?.checks?.value?.get(issue.target) == CopyCheck.Failed(issue)) exclude(batch, issue.target)
        problems.value = problems.value - issue
    }

    fun replace(issue: CopyIssue) {
        if (pending.value != null || !issue.canReplace || issue !in problems.value) return
        // Consume once before submitting. The upload journal owns progress and retries.
        skip(issue)
        scope.launch {
            if (!enqueueReplacement(issue)) {
                problems.value += CopyIssue(issue.target, CopyProblem.ReplacementFailed)
            }
        }
    }
}
