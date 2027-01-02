package com.syrok0010.nextgallery.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.albums.AddToAlbumSheet
import com.syrok0010.nextgallery.feature.albums.AlbumAdditionPreparation
import com.syrok0010.nextgallery.feature.albums.AlbumLocation
import com.syrok0010.nextgallery.feature.albums.Albums
import com.syrok0010.nextgallery.feature.collection.MediaSelection
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.ViewerAction
import com.syrok0010.nextgallery.feature.collection.forViewer
import com.syrok0010.nextgallery.feature.deletion.CloudTrashStatus
import com.syrok0010.nextgallery.feature.deletion.DeleteSelectionDialog
import com.syrok0010.nextgallery.feature.deletion.DeletionPreparation
import com.syrok0010.nextgallery.feature.deletion.DeletionTarget
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.NextcloudTrashBin
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletionMode
import com.syrok0010.nextgallery.feature.deletion.mediaIds
import com.syrok0010.nextgallery.feature.deletion.rememberPhoneDeletionAction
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
    val viewerActions: (MediaItem) -> List<ViewerAction>,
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
    deletions: MediaDeletionRepository = koinInject(),
    trashBin: NextcloudTrashBin = koinInject(),
): MediaActions {
    val scope = rememberCoroutineScope()
    val askForNotifications = rememberUploadNotificationRequest()
    var albumRequest by remember { mutableStateOf<PendingAlbumAddition?>(null) }
    var deleteRequest by remember { mutableStateOf<DeletionPreparation?>(null) }
    var removeRequest by remember { mutableStateOf<PendingAlbumRemoval?>(null) }
    // Asked on every dialog, so the answer is fresh when the user decides.
    val cloudTrash by produceState(CloudTrashStatus.Checking, deleteRequest) {
        value = CloudTrashStatus.Checking
        if (deleteRequest?.plan?.hasCloudCopies == true) value = trashBin.status()
    }
    val delete = rememberDeleteAction(selection, deletions::delete)
    val transfers = rememberTransferActions(context, askForNotifications)
    val addToAlbumIcon = painterResource(R.drawable.ic_albums)
    val addToAlbumLabel = stringResource(R.string.album_add_action)
    val removeFromAlbumIcon = painterResource(R.drawable.ic_album_remove)
    val removeFromAlbumLabel = stringResource(R.string.album_remove_short)
    val deleteIcon = rememberVectorPainter(Icons.Default.Delete)
    val deleteLabel = stringResource(R.string.delete_action)
    val actions = remember(
        context,
        transfers,
        addToAlbumIcon,
        addToAlbumLabel,
        removeFromAlbumIcon,
        removeFromAlbumLabel,
        deleteIcon,
        deleteLabel,
        albums,
        deletions,
    ) {
        buildMediaActions(
            context = context,
            transfers = transfers,
            addToAlbum = SelectionAction(
                icon = addToAlbumIcon,
                label = addToAlbumLabel,
            ) { items, onDone ->
                albums.prepareAddition(items.map { it.mediaId })?.let {
                    albumRequest = PendingAlbumAddition(it, onDone)
                }
            },
            removeFromAlbum = SelectionAction(
                icon = removeFromAlbumIcon,
                label = removeFromAlbumLabel,
                isPrimary = true,
            ) { items, onDone ->
                items
                    .map { it.mediaId }
                    .takeIf { it.isNotEmpty() }
                    ?.let { removeRequest = PendingAlbumRemoval(it, onDone) }
            },
            delete = SelectionAction(
                icon = deleteIcon,
                label = deleteLabel,
                isDestructive = true,
            ) { items, _ ->
                deletions.prepare(items.map { it.mediaId })?.let { deleteRequest = it }
            },
        )
    }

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

@Composable
internal fun rememberDeleteAction(
    selection: MediaSelection,
    onConfirmed: (List<DeletionTarget>) -> Unit,
): (List<DeletionTarget>) -> Unit =
    rememberPhoneDeletionAction(PhoneDeletionMode.Trash) { targets ->
        onConfirmed(targets)
        selection.removeAndExitIfEmpty(targets.mediaIds.toSet())
    }

internal fun buildMediaActions(
    context: MediaActionContext,
    transfers: TransferActions,
    addToAlbum: SelectionAction,
    removeFromAlbum: SelectionAction,
    delete: SelectionAction,
): MediaActions {
    val album = context as? MediaActionContext.RemoteAlbum
    val readOnly = album?.canModify == false
    val remove = removeFromAlbum.takeIf { album?.canModify == true }
    val selection = when (context) {
        MediaActionContext.Timeline -> listOfNotNull(
            delete,
            addToAlbum,
            transfers.download,
            transfers.upload,
        )

        is MediaActionContext.RemoteAlbum -> if (readOnly) {
            listOfNotNull(transfers.download)
        } else {
            listOfNotNull(remove, addToAlbum, transfers.download, delete)
        }

        is MediaActionContext.PhoneFolder -> listOfNotNull(addToAlbum, transfers.upload, delete)
    }
    return MediaActions(selection) { item ->
        if (readOnly) {
            listOfNotNull(transfers.forViewer(item))
        } else {
            listOfNotNull(
                remove?.forViewer(item),
                addToAlbum.forViewer(item),
                transfers.forViewer(item),
                delete.forViewer(item),
            )
        }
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
