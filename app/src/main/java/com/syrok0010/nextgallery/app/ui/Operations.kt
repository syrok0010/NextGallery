package com.syrok0010.nextgallery.app.ui

import com.syrok0010.nextgallery.app.library.indexingDetails
import com.syrok0010.nextgallery.app.library.indexingProgress
import com.syrok0010.nextgallery.app.library.indexingTitle
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.feature.albums.AlbumAdditionState
import com.syrok0010.nextgallery.feature.albums.AlbumRemovalState
import com.syrok0010.nextgallery.feature.albums.albumAdditionMessage
import com.syrok0010.nextgallery.feature.albums.albumRemovalMessage
import com.syrok0010.nextgallery.feature.albums.operationState
import com.syrok0010.nextgallery.feature.deletion.DeletionHistory
import com.syrok0010.nextgallery.feature.deletion.DeletionItem
import com.syrok0010.nextgallery.feature.deletion.DeletionStage
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletion
import com.syrok0010.nextgallery.feature.download.MediaDownloadSource
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal data class IndexingOperation(val status: LocalLibraryStatus) : Operation {
    override val key = "indexing"
    override val state = OperationState.Active
    override val progress = status.indexingProgress()
    val title = status.indexingTitle()
    val details = status.indexingDetails()
}

internal data class AlbumOperation(
    val kind: OperationKind,
    override val state: OperationState,
    val lines: List<UiText>,
) : Operation {
    override val key = "album:$kind"
    override val progress: Float? = null
    val title = lines.first()
    val details = lines.drop(1)
}

internal data class DeletionOperation(val jobId: String, val item: DeletionItem) : Operation {
    override val key = "delete:$jobId:${item.target.identity.mediaId.value}"
    override val progress: Float? = null
    override val state get() = when (item.stage) {
        DeletionStage.Waiting -> OperationState.Waiting
        DeletionStage.Deleting -> OperationState.Active
        DeletionStage.Failed -> OperationState.Attention
        DeletionStage.Done -> OperationState.Done
    }
}

/** Detailed rows are collected only while the operations screen is visible. */
internal class Operations(
    val uploads: UploadQueue,
    val downloads: MediaDownloadSource,
    val deletions: DeletionHistory,
    val verification: PhoneDeletion,
    library: MediaLibraryIndex,
    permissions: LocalMediaPermissionCoordinator,
    indexing: Flow<LocalLibraryStatus?>,
    additions: Flow<AlbumAdditionState>,
    removals: Flow<AlbumRemovalState>,
) {
    private val libraryWork = combine(additions, removals, indexing) { add, remove, scan ->
        listOfNotNull(
            albumAdditionMessage(
                add,
            )?.let { AlbumOperation(OperationKind.AddToAlbum, add.operationState, it) },
            albumRemovalMessage(remove)?.let {
                AlbumOperation(OperationKind.RemoveFromAlbum, remove.operationState, it)
            },
            scan?.let(::IndexingOperation),
        )
    }

    private val outgoing = uploads.entries.map { files -> files.map { it.asTransferOperation() } }
    private val incoming = combine(
        downloads.entries,
        downloads.activity,
        library.changes,
        permissions.mode,
    ) { jobs, activity, catalog, mode ->
        jobs.map {
            it.asTransferOperation(
                activity,
                catalog.byId,
                mode == LocalMediaPermissionMode.Full,
            )
        }
    }

    private val deleted = deletions.state.map { state ->
        state.jobs.flatMap { job ->
            job.items.mapNotNull { if (it.dismissed) null else DeletionOperation(job.id, it) }
        }
    }

    // Confirmation publishes the job before the pending batch disappears. Keep one row per file.
    private val deletionRows = combine(
        verification.copyOperations(library.changes.map { it.byId }),
        deleted,
    ) { copies, jobs -> (copies + jobs).distinctBy { it.key } }

    val rows: Flow<List<Operation>> = combine(
        libraryWork,
        deletionRows,
        outgoing,
        incoming,
    ) { work, jobs, sent, received ->
        work + jobs + sent + received
    }.flowOn(Dispatchers.Default)
}
