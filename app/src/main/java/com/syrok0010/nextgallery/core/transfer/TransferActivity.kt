package com.syrok0010.nextgallery.core.transfer

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationMediaActivity
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.ui.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn

/**
 * Active transfer pass shared by the status pill, tile indicators, and foreground notification.
 * [activeMediaIds] lists objects still in the queue; [currentMediaId] and [currentProgress]
 * describe the file currently on the wire.
 */
internal data class TransferActivity(
    val processed: Int,
    val total: Int,
    val activeMediaIds: List<MediaId>,
    val currentMediaId: MediaId? = null,
    val currentProgress: TransferProgress? = null,
    /** [currentMediaId] is sent and the server is storing it: no progress to show until it answers. */
    val saving: Boolean = false,
    /** [currentMediaId] is stored and its SHA-256 is being verified before acceptance. */
    val verifying: Boolean = false,
) {
    init {
        require(total > 0) { "TransferActivity requires at least one item" }
    }

    val currentItem: Int
        get() = (processed + 1).coerceAtMost(total)

    val overallProgress: Float
        get() {
            val currentFraction = if (verifying) 1f else currentProgress?.fraction ?: 0f
            return ((processed + currentFraction) / total).coerceIn(0f, 1f)
        }

    /** Percentage of the file currently on the wire, or null while saving/verifying or when size is unknown. */
    val percent: Int?
        get() = currentProgress?.takeUnless { saving || verifying }?.percent

    val sentBytes: Long?
        get() = currentProgress?.sentBytes

    val totalBytes: Long?
        get() = currentProgress?.totalBytes?.takeIf { it >= 0L }

    fun toOperationSnapshot(kind: OperationKind, title: UiText): OperationStatusSnapshot =
        OperationStatusSnapshot(
            kind = kind,
            title = title,
            running = true,
            progress = overallProgress,
            media = activeMediaIds.map { id ->
                val itemProgress = if (id == currentMediaId) {
                    currentProgress?.takeUnless { saving || verifying }?.fraction
                } else {
                    0f
                }
                OperationMediaActivity(id, itemProgress)
            },
        )
}

/**
 * Tracks job ids belonging to the current pass: a job queued while others run joins the pass,
 * and the pass resets only once no active job remains.
 */
internal fun <T> Flow<List<T>>.trackTransferPass(
    id: (T) -> String,
    active: (T) -> Boolean,
): Flow<Pair<List<T>, Set<String>>> =
    runningFold(emptyList<T>() to emptySet<String>()) { (_, ids), jobs ->
        val activeIds = jobs.filter(active).mapTo(HashSet(), id)
        jobs to if (activeIds.isEmpty()) emptySet() else ids + activeIds
    }

/**
 * Samples high-frequency byte updates before projecting UI state; journal outcomes are not
 * sampled so short transfers still publish their terminal state.
 */
@OptIn(FlowPreview::class)
internal fun Flow<TransferProgress?>.sampleTransferProgress(
    scope: CoroutineScope,
): StateFlow<TransferProgress?> = sample(100L).stateIn(scope, SharingStarted.Eagerly, null)
