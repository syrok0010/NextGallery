package com.syrok0010.nextgallery.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.library.MediaLibraryCoordinator
import com.syrok0010.nextgallery.app.library.TimelineProjectionStore
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.feature.albums.AddToAlbumSheet
import com.syrok0010.nextgallery.feature.albums.AlbumAdditionPreparation
import com.syrok0010.nextgallery.feature.albums.Albums
import com.syrok0010.nextgallery.feature.collection.MediaCollectionScreen
import com.syrok0010.nextgallery.feature.collection.MediaViewportLoadingMode
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.deletion.CloudTrashStatus
import com.syrok0010.nextgallery.feature.deletion.DeleteSelectionDialog
import com.syrok0010.nextgallery.feature.deletion.DeletionPreparation
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.NextcloudTrashBin
import com.syrok0010.nextgallery.feature.deletion.rememberDeleteAction
import com.syrok0010.nextgallery.feature.download.MediaDownloadRepository
import com.syrok0010.nextgallery.feature.timeline.daysForSlots
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import com.syrok0010.nextgallery.feature.upload.rememberUploadNotificationRequest
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun PhotosScreen(
    onViewerVisibilityChanged: (Boolean) -> Unit,
    onSelectionModeChanged: (Boolean) -> Unit = {},
    timeline: TimelineProjectionStore = koinInject(),
    coordinator: MediaLibraryCoordinator = koinInject(),
    albums: Albums = koinInject(),
    uploads: UploadQueue = koinInject(),
    downloads: MediaDownloadRepository = koinInject(),
    deletions: MediaDeletionRepository = koinInject(),
    trashBin: NextcloudTrashBin = koinInject(),
) {
    val state by timeline.state.collectAsStateWithLifecycle()
    val operations = rememberOperationStatus()
    val tileActivity = remember(operations) { operations::tileActivity }
    val scope = rememberCoroutineScope()
    val askForNotifications = rememberUploadNotificationRequest()
    var albumRequest by remember {
        mutableStateOf<Pair<AlbumAdditionPreparation, () -> Unit>?>(
            null,
        )
    }
    var deleteRequest by remember { mutableStateOf<DeletionPreparation?>(null) }
    // Asked on every dialog, so the answer is fresh when the user decides.
    val cloudTrash by produceState(CloudTrashStatus.Checking, deleteRequest) {
        value = CloudTrashStatus.Checking
        if (deleteRequest?.plan?.hasCloudCopies == true) value = trashBin.status()
    }
    val selection = rememberMediaSelection()
    val delete = rememberDeleteAction(deletions::delete, onStarted = selection::clear)
    // The last objects the user asked to delete: the viewer stops holding its current object once
    // it leaves the library. One that keeps a copy stays in the library, so it is never released.
    var deletedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val deletedMediaIds = remember(deletedIds) { deletedIds.mapTo(HashSet(), ::MediaId) }
    val actionFactory = rememberMediaActionFactory(
        downloads = downloads,
        uploads = uploads,
        onUploadAccepted = { scope.launch { askForNotifications() } },
    )
    val deleteAction = actionFactory.delete { items, _ ->
        deletedIds = items.map { it.mediaId.value }
        deletions.prepare(items.map { it.mediaId })?.let { deleteRequest = it }
    }
    val albumAction = actionFactory.addToAlbum { items, onDone ->
        albums.prepareAddition(items.map { it.mediaId })?.let { albumRequest = it to onDone }
    }
    MediaCollectionScreen(
        slots = state.snapshot?.slots.orEmpty(),
        emptyContent = { Text(stringResource(R.string.timeline_empty)) },
        onViewportObservation = {
            coordinator.requestDays(
                state.snapshot
                    ?.daysForSlots(
                        it.firstVisibleSlotIndex..it.lastVisibleSlotIndex,
                    ).orEmpty(),
                it.loadingMode == MediaViewportLoadingMode.Debounced,
            )
        },
        onViewerRange = {
            coordinator.requestDays(state.snapshot?.daysForSlots(it).orEmpty())
        },
        onViewerVisibilityChanged = onViewerVisibilityChanged,
        onSelectionModeChanged = onSelectionModeChanged,
        selection = selection,
        selectionActions = listOf(deleteAction, albumAction) + actionFactory.selectionCopyActions(),
        viewerActions = listOf(albumAction) + actionFactory.viewerCopyActions() + deleteAction,
        viewerStatus = { visible ->
            if (operations.active) {
                OperationStatusPill(
                    operations,
                    visible = visible,
                    fillWidth = false,
                )
            }
        },
        deletedMediaIds = deletedMediaIds,
        tileActivity = tileActivity,
    ) { viewerVisible, content ->
        LibraryScreenScaffold(
            TopLevelDestination.Photos,
            onRefresh = coordinator::refreshAll,
            viewerVisible = viewerVisible,
            operations = operations,
        ) {
            content()
        }
    }
    deleteRequest?.let { preparation ->
        DeleteSelectionDialog(
            plan = preparation.plan,
            cloudTrash = cloudTrash,
            onDismiss = { deleteRequest = null },
            onConfirm = { scope ->
                deleteRequest = null
                delete(preparation.confirm(scope, cloudAllowed = cloudTrash.allowsCloud))
            },
        )
    }
    albumRequest?.let { (addition, onDone) ->
        AddToAlbumSheet(
            addition = addition,
            onDismiss = { albumRequest = null },
            onPick = { target ->
                // A rejected request keeps the sheet and the selection; the sheet explains why.
                if (albums.add(target, addition)) {
                    albumRequest = null
                    onDone()
                    // Phone-only items are uploaded into the album.
                    if (addition.hasUploads) scope.launch { askForNotifications() }
                }
            },
        )
    }
}
