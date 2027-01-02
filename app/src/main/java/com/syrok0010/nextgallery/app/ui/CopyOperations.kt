package com.syrok0010.nextgallery.app.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.feature.deletion.CopyCheck
import com.syrok0010.nextgallery.feature.deletion.CopyIssue
import com.syrok0010.nextgallery.feature.deletion.CopyProblem
import com.syrok0010.nextgallery.feature.deletion.DeletionStep
import com.syrok0010.nextgallery.feature.deletion.DeletionTarget
import com.syrok0010.nextgallery.feature.deletion.PendingDeletion
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletion
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletionMode
import com.syrok0010.nextgallery.feature.deletion.phoneCount
import com.syrok0010.nextgallery.feature.deletion.requiresVerification

internal sealed interface CopyOperation : Operation {
    override val progress: Float? get() = null

    data class File(
        val batch: PendingDeletion,
        val target: DeletionTarget,
        val name: String,
        val checking: Boolean,
        val matched: Boolean,
    ) : CopyOperation {
        override val key = "delete:${batch.requestId}:${target.identity.mediaId.value}"
        override val state = if (checking || (matched && batch.step == DeletionStep.Verify)) OperationState.Active else OperationState.Waiting
    }

    data class Approval(val batch: PendingDeletion) : CopyOperation {
        override val key = "approve:${batch.requestId}"
        override val state = OperationState.Attention
    }

    data class Problem(
        val issue: CopyIssue,
        val name: String,
        val offerSkipAll: Boolean,
        val replacementEnabled: Boolean,
    ) : CopyOperation {
        override val key = "issue:${issue.target.identity.mediaId.value}"
        override val state = OperationState.Attention
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun PhoneDeletion.copyOperations(
    catalog: Flow<Map<MediaId, MediaItem>>,
): Flow<List<CopyOperation>> = state.flatMapLatest { batch ->
    val checks: Flow<Map<DeletionTarget, CopyCheck>> = batch?.checks ?: flowOf(emptyMap())
    combine(checks, issues, catalog) { progress, errors, items ->
        copyRows(batch, progress, errors, items)
    }
}

private fun copyRows(
    batch: PendingDeletion?,
    checks: Map<DeletionTarget, CopyCheck>,
    errors: List<CopyIssue>,
    catalog: Map<MediaId, MediaItem>,
): List<CopyOperation> = buildList {
    if (batch != null) {
        val verifying = batch.step == DeletionStep.Verify
        val active = if (verifying) {
            checks.values.firstOrNull { it is CopyCheck.Checking }?.target
                ?: batch.current.firstOrNull { it.requiresVerification && it !in checks && it !in batch.verified }
                ?: batch.current.firstOrNull { it.requiresVerification && checks[it] !is CopyCheck.Failed }
        } else null
        for (target in batch.current + batch.remaining) {
            val id = target.identity.mediaId
            val check = checks[target]
            if (check is CopyCheck.Failed) {
                add(CopyOperation.Problem(check.issue, catalog.name(check.issue), offerSkipAll = false, replacementEnabled = false))
            } else {
                val file = CopyOperation.File(
                    batch, target, catalog[id]?.displayName ?: id.value,
                    target == active, check is CopyCheck.Match || target in batch.verified,
                )
                if (file.checking) add(0, file) else add(file)
            }
        }
    }
    errors.forEach { issue ->
        add(CopyOperation.Problem(
            issue, catalog.name(issue),
            offerSkipAll = errors.size > 1 && issue == errors.last(),
            replacementEnabled = batch == null && issue.canReplace,
        ))
    }
    if (batch?.step == DeletionStep.AwaitConfirmation) add(CopyOperation.Approval(batch))
}

private fun Map<MediaId, MediaItem>.name(issue: CopyIssue): String {
    val id = issue.target.identity.mediaId
    return this[id]?.displayName ?: issue.version?.cloud?.path?.name ?: id.value
}

@Composable
internal fun CopyOperationCard(row: CopyOperation, deletion: PhoneDeletion, modifier: Modifier) {
    when (row) {
        is CopyOperation.File -> {
            val label = when {
                row.checking -> R.string.delete_verifying
                row.matched -> R.string.copy_verified
                row.batch.step == DeletionStep.WaitingForDeletion -> R.string.copy_waiting
                else -> R.string.deletion_queued
            }
            ActivityCard(modifier) {
                OperationRow(row.state, OperationKind.VerifyCopies, row.name, listOf(stringResource(label)), showProgress = row.checking)
                FlowRow {
                    if (row.checking) TextButton(onClick = deletion::cancel) { Text(stringResource(android.R.string.cancel)) }
                    if (row.batch.step == DeletionStep.Verify || row.batch.step == DeletionStep.AwaitConfirmation) {
                        TextButton(onClick = { deletion.exclude(row.batch, row.target) }) { Text(stringResource(R.string.copy_exclude)) }
                    }
                }
            }
        }
        is CopyOperation.Approval -> {
            val title = if (row.batch.mode == PhoneDeletionMode.Permanent) R.string.copy_permanent_pending else R.string.copy_confirmation_pending
            ActivityCard(modifier) {
                OperationRow(row.state, OperationKind.VerifyCopies, stringResource(title, row.batch.current.phoneCount))
                FlowRow {
                    FilledTonalButton(onClick = deletion::continueDeletion) { Text(stringResource(R.string.copy_continue)) }
                    TextButton(onClick = deletion::cancel) { Text(stringResource(android.R.string.cancel)) }
                }
            }
        }
        is CopyOperation.Problem -> CopyProblemCard(row, deletion, modifier)
    }
}

@Composable
private fun CopyProblemCard(row: CopyOperation.Problem, deletion: PhoneDeletion, modifier: Modifier) {
    val issue = row.issue
    var confirm by remember(issue) { mutableStateOf(false) }
    val reason = when (issue.problem) {
        CopyProblem.Redacted -> R.string.delete_verification_redacted
        CopyProblem.Different -> R.string.delete_verification_different
        CopyProblem.Unreadable -> R.string.delete_verification_original_unavailable
        CopyProblem.Unverified -> R.string.delete_verification_skipped
        CopyProblem.Offline -> R.string.delete_verification_unavailable
        CopyProblem.ReplacementFailed -> R.string.copy_replace_failed
    }
    ActivityCard(modifier) {
        OperationRow(row.state, OperationKind.CopyIssues, row.name, listOf(stringResource(reason)))
        FlowRow {
            if (issue.canReplace) {
                FilledTonalButton(enabled = row.replacementEnabled, onClick = { confirm = true }) {
                    Text(stringResource(R.string.copy_replace))
                }
            }
            TextButton(onClick = { deletion.skip(issue) }) { Text(stringResource(R.string.copy_skip)) }
            if (row.offerSkipAll) TextButton(onClick = deletion::skipAll) { Text(stringResource(R.string.copy_skip_all)) }
        }
    }
    if (confirm && row.replacementEnabled) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.copy_replace_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.copy_replace_message,
                        row.name,
                        checkNotNull(issue.version).cloud.path.segments.joinToString("/"),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    deletion.replace(issue)
                }) { Text(stringResource(R.string.copy_replace)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirm = false },
                ) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
