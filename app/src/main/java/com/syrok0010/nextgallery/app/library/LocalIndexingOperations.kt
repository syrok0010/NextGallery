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
    val visible = localStatus
        .map { it.operationVisibility() }
        .distinctUntilChanged()
        .transformLatest { visibility ->
            if (visibility != Visibility.Immediate) emit(null)
            if (visibility == Visibility.Hidden) return@transformLatest
            if (visibility == Visibility.Delayed) delay(REINDEX_PILL_DELAY_MILLIS)
            emitAll(localStatus.map { it.takeIf { status -> status.hasAccess && status.loading } })
        }.stateIn(scope, SharingStarted.Eagerly, null)

    override val operations = visible
        .map { status ->
            listOfNotNull(
                status?.let {
                    OperationSummary(
                        kind = OperationKind.LocalIndexing,
                        title = it.indexingTitle(),
                        details = it.indexingDetails(),
                        state = OperationState.Active,
                        progress = it.indexingProgress(),
                        blocksLogout = false,
                    )
                },
            )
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

internal fun LocalLibraryStatus.indexingProgress(): Float? {
    val counts = progress ?: return null
    if (counts.totalCount <= 0) return null
    return (counts.indexedCount.toFloat() / counts.totalCount).coerceIn(0f, 1f)
}

internal fun LocalLibraryStatus.indexingTitle() =
    progress?.let {
        uiText(R.string.local_indexing_initial_progress, it.indexedCount, it.totalCount)
    } ?: uiText(R.string.local_indexing_reindexing)

internal fun LocalLibraryStatus.indexingDetails() =
    if (initial) listOf(uiText(R.string.local_indexing_one_time_note)) else emptyList()
