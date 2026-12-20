package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Indexing state of the single device-wide MediaStore scan published alongside [MediaLibraryIndex.state]. */
internal data class LocalLibraryStatus(
    val hasAccess: Boolean = false,
    val loading: Boolean = false,
    val initial: Boolean = false,
    val progress: LocalMediaIndexProgress? = null,
    val failed: Boolean = false,
)

/** Session lookup published from the same projection as the timeline. */
internal class MediaLibraryIndex : OperationStatusSource {
    private val mutableState = MutableStateFlow<Map<MediaId, MediaItem>>(emptyMap())
    private val mutableLocalStatus = MutableStateFlow(LocalLibraryStatus())
    private val mutableOperations = MutableStateFlow<List<OperationStatusSnapshot>>(emptyList())
    val state = mutableState.asStateFlow()
    val localStatus = mutableLocalStatus.asStateFlow()
    override val operations = mutableOperations.asStateFlow()

    operator fun get(mediaId: MediaId): MediaItem? = state.value[mediaId]

    fun findByRemoteFileId(fileId: Long): MediaItem? =
        state.value.values.firstOrNull { it.remoteFileId == fileId }

    internal fun publish(items: Map<MediaId, MediaItem>) {
        mutableState.value = items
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
        mutableState.value = emptyMap()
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
