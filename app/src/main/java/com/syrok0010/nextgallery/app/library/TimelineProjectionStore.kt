package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.feature.timeline.TimelineUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

/** Adapts execution publications to the photo screen. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TimelineProjectionStore(store: MediaLibraryStore, scope: CoroutineScope) {
    val state = store.state
        .distinctUntilChanged { a, b ->
            a.timeline === b.timeline && a.library.timeline === b.library.timeline
        }.mapLatest { input ->
            TimelineUiState(TimelineSnapshotProjection.projectSlots(input.timeline, input.library))
        }.flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, TimelineUiState())
}
