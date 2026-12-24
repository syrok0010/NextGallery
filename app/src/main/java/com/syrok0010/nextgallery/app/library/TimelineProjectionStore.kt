package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.timeline.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

/** Adapts execution publications to the photo screen. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TimelineProjectionStore(store: MediaLibraryStore, scope: CoroutineScope) {
    private val projected = store.state
        .distinctUntilChanged { a, b ->
            a.timeline === b.timeline && a.library.timeline === b.library.timeline
        }.mapLatest { input ->
            val slots = TimelineSnapshotProjection.project(input.timeline, input.library)?.slots.orEmpty()
            Triple(input.timeline, input.library.timeline, slots)
        }.flowOn(Dispatchers.Default)

    val state = combine(store.state, projected) { current, (timeline, positions, slots) ->
        if (current.timeline !== timeline || current.library.timeline !== positions) return@combine null
        val failed = current.failedDayIds
        TimelineUiState(
            slots,
            current.loadingDayIds,
            failed,
            failed.takeIf { it.isNotEmpty() }?.let {
                uiText(R.string.error_load_timeline_batch_failed)
            },
        )
    }.filterNotNull()
        .stateIn(scope, SharingStarted.Eagerly, TimelineUiState())
}
