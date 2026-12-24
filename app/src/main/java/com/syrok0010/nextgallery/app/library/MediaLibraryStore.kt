package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.timeline.CloudTimeline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class MediaLibraryState(
    val library: CanonicalMediaLibrary = CanonicalMediaLibrary(),
    val timeline: CloudTimeline? = null,
    val loadingDayIds: Set<Int> = emptySet(),
    val failedDayIds: Set<Int> = emptySet(),
)

/** Lookups and the timeline read one publication. Day loading alone does not invalidate lookups. */
internal class MediaLibraryStore :
    MediaLibraryIndex,
    OperationStatusSource {
    private val mutableState = MutableStateFlow(MediaLibraryState())
    private val mutableLocalStatus = MutableStateFlow(LocalLibraryStatus())
    private val mutableOperations = MutableStateFlow<List<OperationStatusSnapshot>>(emptyList())
    val state = mutableState.asStateFlow()
    override val current get() = state.value.library
    override val changes = state.map { it.library }.distinctUntilChanged()
    override val structures = changes.distinctUntilChanged { a, b -> a.structure === b.structure }
    override val localStatus = mutableLocalStatus.asStateFlow()
    override val operations = mutableOperations.asStateFlow()

    internal fun publish(publication: MediaLibraryState) {
        mutableState.value = publication
    }

    internal fun publishLocalStatus(status: LocalLibraryStatus) {
        mutableLocalStatus.value = status
    }

    internal fun publishLocalOperation(status: LocalLibraryStatus?) {
        mutableOperations.value = status?.toOperationSnapshots().orEmpty()
    }

    override fun consumeSucceeded() {}

    override fun consumeAll() {}

    internal fun clear() {
        mutableState.value = MediaLibraryState()
        mutableLocalStatus.value = LocalLibraryStatus()
        mutableOperations.value = emptyList()
    }
}

private fun LocalLibraryStatus.toOperationSnapshots(): List<OperationStatusSnapshot> {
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
        OperationStatusSnapshot(
            kind = OperationKind.LocalIndexing,
            title = title,
            details = details,
            running = true,
            progress = fraction,
            blocksLogout = false,
        ),
    )
}
