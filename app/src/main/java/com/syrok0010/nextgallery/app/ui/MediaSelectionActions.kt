package com.syrok0010.nextgallery.app.ui

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.media.hasRemoteCopy
import com.syrok0010.nextgallery.feature.albums.AddToAlbumSheet
import com.syrok0010.nextgallery.feature.albums.AlbumAdditionPreparation
import com.syrok0010.nextgallery.feature.albums.AlbumLocation
import com.syrok0010.nextgallery.feature.albums.Albums
import com.syrok0010.nextgallery.feature.collection.MediaSelection
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.SelectionActionDone
import com.syrok0010.nextgallery.feature.deletion.CloudTrashStatus
import com.syrok0010.nextgallery.feature.deletion.DeleteSelectionDialog
import com.syrok0010.nextgallery.feature.deletion.DeletionPreparation
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.NextcloudTrashBin
import com.syrok0010.nextgallery.feature.deletion.rememberDeleteAction
import com.syrok0010.nextgallery.feature.download.DownloadEnqueueResult
import com.syrok0010.nextgallery.feature.download.MediaDownloadRepository
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.upload.EnqueueResult
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import com.syrok0010.nextgallery.feature.upload.rememberUploadNotificationRequest
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal sealed interface MediaActionContext {
    data object Timeline : MediaActionContext

    data class RemoteAlbum(
        val location: AlbumLocation.Remote,
        val title: String,
        val canModify: Boolean,
        val removing: Boolean,
        val onRemove: (List<MediaId>) -> Boolean,
    ) : MediaActionContext

    data class PhoneFolder(val location: AlbumLocation.Folder) : MediaActionContext
}

internal data class MediaActions(
    val selectionActions: List<SelectionAction>,
    val viewerActions: List<SelectionAction>,
    val deletedMediaIds: Set<MediaId>,
)

/**
 * Owns media collection actions and their confirmation dialogs/sheets for the given [context].
 * Screens only pass [context] and [selection], and wire the returned actions into
 * `MediaCollectionScreen`.
 */
@Composable
internal fun rememberMediaActions(
    context: MediaActionContext,
    selection: MediaSelection,
    albums: Albums = koinInject(),
    uploads: UploadQueue = koinInject(),
    permissions: LocalMediaPermissionCoordinator = koinInject(),
    downloads: MediaDownloadRepository = koinInject(),
    deletions: MediaDeletionRepository = koinInject(),
    trashBin: NextcloudTrashBin = koinInject(),
): MediaActions {
    val scope = rememberCoroutineScope()
    val androidContext = LocalContext.current
    val askForNotifications = rememberUploadNotificationRequest()
    var albumRequest by remember { mutableStateOf<PendingAlbumAddition?>(null) }
    var deleteRequest by remember { mutableStateOf<DeletionPreparation?>(null) }
    var removeRequest by remember { mutableStateOf<PendingAlbumRemoval?>(null) }
    // The last objects the user asked to delete: the viewer stops holding its current object once
    // it leaves the library. One that keeps a copy stays in the library, so it is never released.
    var deletedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val deletedMediaIds = remember(deletedIds) { deletedIds.mapTo(HashSet(), ::MediaId) }
    // Asked on every dialog, so the answer is fresh when the user decides.
    val cloudTrash by produceState(CloudTrashStatus.Checking, deleteRequest) {
        value = CloudTrashStatus.Checking
        if (deleteRequest?.plan?.hasCloudCopies == true) value = trashBin.status()
    }
    val delete = rememberDeleteAction(deletions::delete, onStarted = selection::clear)
    val permissionMode by permissions.mode.collectAsStateWithLifecycle()
    val downloadActivity by downloads.activity.collectAsStateWithLifecycle()
    val activeDownloadIds = remember(downloadActivity) {
        downloadActivity?.activeMediaIds?.toSet().orEmpty()
    }
    val uploadOps by uploads.operations.collectAsStateWithLifecycle()
    val activeUploadIds = remember(uploadOps) {
        uploadOps
            .filter { it.running }
            .flatMapTo(HashSet()) { snap -> snap.media.map { it.mediaId } }
    }

    val downloadIcon = painterResource(R.drawable.ic_download)
    val downloadingLabel = stringResource(R.string.media_activity_download)
    val uploadIcon = painterResource(R.drawable.ic_cloud_upload)
    val uploadingLabel = stringResource(R.string.media_activity_upload)
    val everywhereIcon = painterResource(R.drawable.ic_cloud_done)
    val everywhereLabel = stringResource(R.string.viewer_everywhere)
    val actions = buildMediaActions(
        context = context,
        permissionMode = permissionMode,
        downloadAction = SelectionAction(
            icon = downloadIcon,
            label = stringResource(R.string.download_action),
            visibleFor = { items -> items.any(::canDownload) },
            done = SelectionActionDone(
                icon = downloadIcon,
                label = downloadingLabel,
                appliesTo = { it.mediaId in activeDownloadIds },
            ),
        ) { items, onDone ->
            scope.launch {
                when (downloads.submit(items.map { it.mediaId })) {
                    is DownloadEnqueueResult.Accepted -> {
                        onDone()
                        askForNotifications()
                    }

                    DownloadEnqueueResult.NothingToDownload -> onDone()

                    DownloadEnqueueResult.Rejected ->
                        Toast
                            .makeText(
                                androidContext,
                                R.string.download_enqueue_rejected,
                                Toast.LENGTH_SHORT,
                            ).show()
                }
            }
        },
        upload = SelectionAction(
            icon = uploadIcon,
            label = stringResource(R.string.upload_action),
            isPrimary = true,
            visibleFor = { items -> items.any(::canUpload) },
            done = SelectionActionDone(
                icon = uploadIcon,
                label = uploadingLabel,
                appliesTo = { it.mediaId in activeUploadIds },
            ),
        ) { items, onDone ->
            // A queue that could not be saved keeps the selection, so the user can try again.
            scope.launch {
                when (uploads.submit(items.map { it.mediaId })) {
                    is EnqueueResult.Accepted -> {
                        onDone()
                        askForNotifications()
                    }

                    EnqueueResult.NothingToUpload -> onDone()

                    EnqueueResult.Rejected ->
                        Toast
                            .makeText(
                                androidContext,
                                R.string.upload_enqueue_rejected,
                                Toast.LENGTH_SHORT,
                            ).show()
                }
            }
        },
        everywhere = SelectionAction(
            icon = everywhereIcon,
            label = everywhereLabel,
            visibleFor = { items -> items.any(::hasBothCopies) },
            done = SelectionActionDone(
                icon = everywhereIcon,
                label = everywhereLabel,
                appliesTo = { true },
            ),
        ) { _, _ -> },
        addToAlbum = SelectionAction(
            icon = painterResource(R.drawable.ic_albums),
            label = stringResource(R.string.album_add_action),
        ) { items, onDone ->
            albums.prepareAddition(items.map { it.mediaId })?.let {
                albumRequest = PendingAlbumAddition(it, onDone)
            }
        },
        removeFromAlbum = SelectionAction(
            icon = painterResource(R.drawable.ic_album_remove),
            label = stringResource(R.string.album_remove_short),
            isPrimary = true,
        ) { items, onDone ->
            items
                .map { it.mediaId }
                .takeIf { it.isNotEmpty() }
                ?.let { removeRequest = PendingAlbumRemoval(it, onDone) }
        },
        delete = SelectionAction(
            icon = rememberVectorPainter(Icons.Default.Delete),
            label = stringResource(R.string.delete_action),
            isDestructive = true,
        ) { items, _ ->
            deletedIds = items.map { it.mediaId.value }
            deletions.prepare(items.map { it.mediaId })?.let { deleteRequest = it }
        },
        deletedMediaIds = deletedMediaIds,
    )

    if (context is MediaActionContext.RemoteAlbum) {
        removeRequest?.let { pending ->
            AlertDialog(
                onDismissRequest = { removeRequest = null },
                title = {
                    Text(
                        stringResource(
                            R.string.album_remove_title,
                            context.title,
                            pending.mediaIds.size,
                        ),
                    )
                },
                text = {
                    Text(
                        stringResource(
                            if (context.removing) {
                                R.string.album_remove_busy
                            } else {
                                R.string.album_remove_note
                            },
                        ),
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = !context.removing,
                        onClick = {
                            if (context.onRemove(pending.mediaIds)) {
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
    }
    deleteRequest?.let { preparation ->
        DeleteSelectionDialog(
            plan = preparation.plan,
            cloudTrash = cloudTrash,
            onDismiss = { deleteRequest = null },
            onConfirm = { scopeChoice ->
                deleteRequest = null
                delete(preparation.confirm(scopeChoice, cloudAllowed = cloudTrash.allowsCloud))
            },
        )
    }
    albumRequest?.let { pending ->
        AddToAlbumSheet(
            addition = pending.addition,
            excludedLocation = context.albumLocation,
            onDismiss = { albumRequest = null },
            onPick = { target ->
                // A rejected request keeps the sheet and the selection; the sheet explains why.
                if (albums.add(target, pending.addition)) {
                    albumRequest = null
                    pending.onDone()
                    // Phone-only items are uploaded into the album.
                    if (pending.addition.hasUploads) scope.launch { askForNotifications() }
                }
            },
        )
    }

    return actions
}

internal fun buildMediaActions(
    context: MediaActionContext,
    permissionMode: LocalMediaPermissionMode?,
    downloadAction: SelectionAction,
    upload: SelectionAction,
    everywhere: SelectionAction,
    addToAlbum: SelectionAction,
    removeFromAlbum: SelectionAction,
    delete: SelectionAction,
    deletedMediaIds: Set<MediaId> = emptySet(),
): MediaActions {
    val download = downloadAction.takeIf { permissionMode == LocalMediaPermissionMode.Full }
    return when (context) {
        MediaActionContext.Timeline -> MediaActions(
            selectionActions = listOfNotNull(delete, addToAlbum, download, upload),
            viewerActions = listOfNotNull(addToAlbum, download, upload, everywhere, delete),
            deletedMediaIds = deletedMediaIds,
        )

        is MediaActionContext.RemoteAlbum -> if (context.canModify) {
            MediaActions(
                selectionActions = listOfNotNull(removeFromAlbum, addToAlbum, download, delete),
                viewerActions = listOfNotNull(
                    removeFromAlbum,
                    addToAlbum,
                    download,
                    everywhere,
                    delete,
                ),
                deletedMediaIds = deletedMediaIds,
            )
        } else {
            MediaActions(
                selectionActions = listOfNotNull(download),
                viewerActions = listOfNotNull(download, everywhere),
                deletedMediaIds = deletedMediaIds,
            )
        }

        is MediaActionContext.PhoneFolder -> MediaActions(
            selectionActions = listOf(addToAlbum, upload, delete),
            viewerActions = listOf(addToAlbum, upload, everywhere, delete),
            deletedMediaIds = deletedMediaIds,
        )
    }
}

private val MediaActionContext.albumLocation: AlbumLocation?
    get() = when (this) {
        MediaActionContext.Timeline -> null
        is MediaActionContext.RemoteAlbum -> location
        is MediaActionContext.PhoneFolder -> location
    }

private data class PendingAlbumAddition(
    val addition: AlbumAdditionPreparation,
    val onDone: () -> Unit,
)

private data class PendingAlbumRemoval(val mediaIds: List<MediaId>, val onDone: () -> Unit)

internal fun canDownload(item: MediaItem): Boolean = item.hasRemoteCopy && !item.hasLocalCopy

internal fun canUpload(item: MediaItem): Boolean = item.hasLocalCopy && !item.hasRemoteCopy

internal fun hasBothCopies(item: MediaItem): Boolean = item.hasLocalCopy && item.hasRemoteCopy
