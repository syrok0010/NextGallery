package com.syrok0010.nextgallery.app.ui

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.media.hasRemoteCopy
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.SelectionActionDone
import com.syrok0010.nextgallery.feature.download.DownloadEnqueueResult
import com.syrok0010.nextgallery.feature.download.MediaDownloadRepository
import com.syrok0010.nextgallery.feature.upload.EnqueueResult
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Shared factory for media selection and viewer actions so timeline and album screens construct
 * identical labels, icons, visibility predicates, and transfer handlers in one place.
 */
internal class MediaActionFactory(
    private val downloadAction: SelectionAction,
    private val uploadAction: SelectionAction,
    private val everywhereAction: SelectionAction,
    private val deleteIcon: Painter,
    private val deleteLabel: String,
    private val albumIcon: Painter,
    private val albumLabel: String,
    private val removeFromAlbumIcon: Painter,
    private val removeFromAlbumLabel: String,
) {
    /** Transfer actions for multi-select; each button appears only when applicable items exist. */
    fun selectionCopyActions(
        allowDownload: Boolean = true,
        allowUpload: Boolean = true,
    ): List<SelectionAction> =
        buildList {
            if (allowDownload) add(downloadAction)
            if (allowUpload) add(uploadAction)
        }

    /**
     * Single copy-state slot for the viewer: Upload (local-only), Download (cloud-only), or a
     * disabled "Everywhere" indicator when both copies exist.
     */
    fun viewerCopyActions(
        allowDownload: Boolean = true,
        allowUpload: Boolean = true,
    ): List<SelectionAction> =
        buildList {
            if (allowDownload) add(downloadAction)
            if (allowUpload) add(uploadAction)
            add(everywhereAction)
        }

    fun addToAlbum(perform: (items: List<MediaItem>, onDone: () -> Unit) -> Unit): SelectionAction =
        SelectionAction(
            icon = albumIcon,
            label = albumLabel,
            perform = perform,
        )

    fun removeFromAlbum(
        perform: (items: List<MediaItem>, onDone: () -> Unit) -> Unit,
    ): SelectionAction =
        SelectionAction(
            icon = removeFromAlbumIcon,
            label = removeFromAlbumLabel,
            isPrimary = true,
            perform = perform,
        )

    fun delete(perform: (items: List<MediaItem>, onDone: () -> Unit) -> Unit): SelectionAction =
        SelectionAction(
            icon = deleteIcon,
            label = deleteLabel,
            isDestructive = true,
            perform = perform,
        )
}

@Composable
internal fun rememberMediaActionFactory(
    downloads: MediaDownloadRepository = koinInject(),
    uploads: UploadQueue = koinInject(),
    onUploadAccepted: () -> Unit = {},
): MediaActionFactory {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val downloadIcon = painterResource(R.drawable.ic_download)
    val downloadLabel = stringResource(R.string.download_action)
    val uploadIcon = painterResource(R.drawable.ic_cloud_upload)
    val uploadLabel = stringResource(R.string.upload_action)
    val everywhereIcon = painterResource(R.drawable.ic_cloud_done)
    val everywhereLabel = stringResource(R.string.viewer_everywhere)

    val downloadAction = SelectionAction(
        icon = downloadIcon,
        label = downloadLabel,
        visibleFor = { items -> items.any(::canDownload) },
    ) { items, onDone ->
        scope.launch {
            val result = downloads.submit(items.map { it.mediaId })
            onDone()
            if (result is DownloadEnqueueResult.Accepted) onUploadAccepted()
        }
    }
    val uploadAction = SelectionAction(
        icon = uploadIcon,
        label = uploadLabel,
        isPrimary = true,
        visibleFor = { items -> items.any(::canUpload) },
    ) { items, onDone ->
        // A queue that could not be saved keeps the selection, so the user can try again.
        scope.launch {
            when (uploads.submit(items.map { it.mediaId })) {
                is EnqueueResult.Accepted -> {
                    onDone()
                    onUploadAccepted()
                }

                EnqueueResult.NothingToUpload -> onDone()

                EnqueueResult.Rejected ->
                    Toast
                        .makeText(
                            context,
                            R.string.upload_enqueue_rejected,
                            Toast.LENGTH_SHORT,
                        ).show()
            }
        }
    }
    val everywhereAction = SelectionAction(
        icon = everywhereIcon,
        label = everywhereLabel,
        visibleFor = { items -> items.any(::hasBothCopies) },
        done = SelectionActionDone(
            icon = everywhereIcon,
            label = everywhereLabel,
            appliesTo = { true },
        ),
    ) { _, _ -> }

    return MediaActionFactory(
        downloadAction = downloadAction,
        uploadAction = uploadAction,
        everywhereAction = everywhereAction,
        deleteIcon = rememberVectorPainter(Icons.Default.Delete),
        deleteLabel = stringResource(R.string.delete_action),
        albumIcon = painterResource(R.drawable.ic_albums),
        albumLabel = stringResource(R.string.album_add_action),
        removeFromAlbumIcon = painterResource(R.drawable.ic_album_remove),
        removeFromAlbumLabel = stringResource(R.string.album_remove_short),
    )
}

internal fun canDownload(item: MediaItem): Boolean = item.hasRemoteCopy && !item.hasLocalCopy

internal fun canUpload(item: MediaItem): Boolean = item.hasLocalCopy && !item.hasRemoteCopy

internal fun hasBothCopies(item: MediaItem): Boolean = item.hasLocalCopy && item.hasRemoteCopy
