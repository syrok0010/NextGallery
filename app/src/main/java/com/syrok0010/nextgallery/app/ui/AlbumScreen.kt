package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.feature.albums.*
import com.syrok0010.nextgallery.feature.collection.MediaCollectionScreen
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.collection.toMediaSlots
import com.syrok0010.nextgallery.feature.deletion.CloudTrashStatus
import com.syrok0010.nextgallery.feature.deletion.DeleteSelectionDialog
import com.syrok0010.nextgallery.feature.deletion.DeletionPreparation
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.NextcloudTrashBin
import com.syrok0010.nextgallery.feature.deletion.rememberDeleteAction
import com.syrok0010.nextgallery.feature.download.MediaDownloadRepository
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import com.syrok0010.nextgallery.feature.upload.rememberUploadNotificationRequest
import com.syrok0010.nextgallery.router.NextGalleryRoute
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
internal fun AlbumScreen(
    album: NextGalleryRoute.Album,
    viewModel: AlbumContentsViewModel = koinViewModel { parametersOf(album.location) },
    uploads: UploadQueue = koinInject(),
    downloads: MediaDownloadRepository = koinInject(),
    deletions: MediaDeletionRepository = koinInject(),
    trashBin: NextcloudTrashBin = koinInject(),
) {
    val contents by viewModel.state.collectAsStateWithLifecycle()
    val slots = remember(contents.items) { contents.items.toMediaSlots() }
    val operations = rememberOperationStatus()
    val tileActivity = remember(operations) { operations::tileActivity }
    val scope = rememberCoroutineScope()
    val askForNotifications = rememberUploadNotificationRequest()
    val selection = rememberMediaSelection()
    val supported = viewModel.supportsActions
    val canRemove = viewModel.canModify
    var albumRequest by remember { mutableStateOf<PendingAlbumAddition?>(null) }
    var deleteRequest by remember { mutableStateOf<DeletionPreparation?>(null) }
    var removeRequest by remember { mutableStateOf<PendingAlbumRemoval?>(null) }
    val removing by viewModel.removing.collectAsStateWithLifecycle()
    val departedIds by viewModel.departedIds.collectAsStateWithLifecycle()
    // Asked on every dialog, so the answer is fresh when the user decides.
    val cloudTrash by produceState(CloudTrashStatus.Checking, deleteRequest) {
        value = CloudTrashStatus.Checking
        if (deleteRequest?.plan?.hasCloudCopies == true) value = trashBin.status()
    }
    val delete = rememberDeleteAction(deletions::delete, onStarted = selection::clear)
    LaunchedEffect(departedIds) { selection.remove(departedIds) }
    val actionFactory = rememberMediaActionFactory(
        downloads = downloads,
        uploads = uploads,
        onUploadAccepted = { scope.launch { askForNotifications() } },
    )
    val isRemoteAlbum = album.location is AlbumLocation.Remote
    val isPhoneFolder = album.location is AlbumLocation.Folder
    val removeAction = actionFactory.removeFromAlbum { items, onDone ->
        items
            .map { it.mediaId }
            .takeIf { it.isNotEmpty() }
            ?.let { removeRequest = PendingAlbumRemoval(it, onDone) }
    }
    val albumAction = actionFactory.addToAlbum { items, onDone ->
        viewModel.prepareAddition(items.map { it.mediaId })?.let {
            albumRequest = PendingAlbumAddition(it, onDone)
        }
    }
    val deleteAction = actionFactory.delete { items, _ ->
        deleteRequest = deletions.prepare(items.map { it.mediaId })
    }
    val selectionActions = buildList {
        if (supported) {
            if (canRemove) add(removeAction)
            add(albumAction)
            addAll(
                actionFactory.selectionCopyActions(
                    allowDownload = isRemoteAlbum,
                    allowUpload = isPhoneFolder,
                ),
            )
            add(deleteAction)
        } else if (isRemoteAlbum) {
            addAll(actionFactory.selectionCopyActions(allowDownload = true, allowUpload = false))
        }
    }
    val viewerActions = buildList {
        if (supported) {
            if (canRemove) add(removeAction)
            add(albumAction)
            addAll(
                actionFactory.viewerCopyActions(
                    allowDownload = isRemoteAlbum,
                    allowUpload = isPhoneFolder,
                ),
            )
            add(deleteAction)
        } else if (isRemoteAlbum) {
            addAll(actionFactory.viewerCopyActions(allowDownload = true, allowUpload = false))
        }
    }
    MediaCollectionScreen(
        slots = slots,
        emptyContent = { AlbumContentsStatus(contents, viewModel::refresh) },
        tileActivity = tileActivity,
        selection = selection.takeIf { selectionActions.isNotEmpty() },
        selectionActions = selectionActions,
        viewerActions = viewerActions,
        // Members that left the album after a full refresh: the viewer stops holding them.
        deletedMediaIds = departedIds,
        viewerStatus = { visible ->
            if (operations.active) {
                OperationStatusPill(
                    operations,
                    visible = visible,
                    fillWidth = false,
                )
            }
        },
    ) { viewerVisible, content ->
        LibraryScreenScaffold(
            TopLevelDestination.Albums,
            viewerVisible = viewerVisible,
            onRefresh = viewModel::refresh,
            isSubscreen = true,
            title = album.title,
            operations = operations,
        ) {
            Column(Modifier.fillMaxSize()) {
                if (contents.items.isNotEmpty() && (contents.loading || contents.failed)) {
                    AlbumContentsStatus(contents, viewModel::refresh)
                }
                Box(Modifier.weight(1f)) { content() }
            }
        }
    }
    removeRequest?.let { pending ->
        AlertDialog(
            onDismissRequest = { removeRequest = null },
            title = {
                Text(
                    stringResource(R.string.album_remove_title, album.title, pending.mediaIds.size),
                )
            },
            text = {
                Text(
                    stringResource(
                        if (removing) R.string.album_remove_busy else R.string.album_remove_note,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !removing,
                    onClick = {
                        if (viewModel.removeMembers(album.title, pending.mediaIds)) {
                            removeRequest = null
                            pending.onDone()
                        }
                    },
                ) { Text(stringResource(R.string.album_remove_action)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { removeRequest = null },
                ) { Text(stringResource(R.string.album_add_cancel)) }
            },
        )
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
    albumRequest?.let { pending ->
        AddToAlbumSheet(
            addition = pending.addition,
            excludedLocation = album.location,
            onDismiss = { albumRequest = null },
            onPick = { target ->
                if (viewModel.addToAlbum(target, pending.addition)) {
                    albumRequest = null
                    pending.onDone()
                    if (pending.addition.hasUploads) scope.launch { askForNotifications() }
                }
            },
        )
    }
}

private data class PendingAlbumAddition(
    val addition: AlbumAdditionPreparation,
    val onDone: () -> Unit,
)

private data class PendingAlbumRemoval(val mediaIds: List<MediaId>, val onDone: () -> Unit)
