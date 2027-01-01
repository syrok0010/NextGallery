package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.operation.OperationSummary
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

@OptIn(ExperimentalCoroutinesApi::class)
internal class LocalIndexingOperations(
    localStatus: StateFlow<LocalLibraryStatus>,
    scope: CoroutineScope,
) : OperationStatusSource {
    override val operations = localStatus
        .map { it.operationVisibility() }
        .distinctUntilChanged()
        .transformLatest { visibility ->
            if (visibility != Visibility.Immediate) emit(emptyList<OperationSummary>())
            if (visibility == Visibility.Hidden) return@transformLatest
            if (visibility == Visibility.Delayed) delay(REINDEX_PILL_DELAY_MILLIS)
            emitAll(localStatus.map { it.toOperationSummaries() })
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override fun consumeSucceeded() {}

    override fun consumeAll() {}
}

private enum class Visibility { Hidden, Immediate, Delayed }

private fun LocalLibraryStatus.operationVisibility(): Visibility =
    when {
        !hasAccess || !loading -> Visibility.Hidden
        initial -> Visibility.Immediate
        else -> Visibility.Delayed
    }

private const val REINDEX_PILL_DELAY_MILLIS = 600L

private fun LocalLibraryStatus.toOperationSummaries(): List<OperationSummary> {
    if (!hasAccess || !loading) return emptyList()
    val indexed = progress?.indexedCount ?: 0
    val total = progress?.totalCount ?: 0
    val fraction = if (total > 0) (indexed.toFloat() / total).coerceIn(0f, 1f) else null
    val title = if (progress != null) {
        uiText(R.string.local_indexing_initial_progress, indexed, total)
    } else {
        uiText(R.string.local_indexing_reindexing)
    }
    val details = if (initial) {
        listOf(
            uiText(R.string.local_indexing_one_time_note),
        )
    } else {
        emptyList()
    }
    return listOf(
        OperationSummary(
            kind = OperationKind.LocalIndexing,
            title = title,
            details = details,
            state = OperationState.Active,
            progress = fraction,
            blocksLogout = false,
        ),
    )
}
