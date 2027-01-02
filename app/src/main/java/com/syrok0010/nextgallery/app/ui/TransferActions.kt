package com.syrok0010.nextgallery.app.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.media.hasRemoteCopy
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.transfer.EnqueueResult
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.ViewerAction
import com.syrok0010.nextgallery.feature.collection.forViewer
import com.syrok0010.nextgallery.feature.download.MediaDownloadRepository
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal class TransferActions(
    context: MediaActionContext,
    permissionMode: LocalMediaPermissionMode?,
    upload: SelectionAction,
    download: SelectionAction,
    private val uploading: ViewerAction,
    private val downloading: ViewerAction,
    private val everywhere: ViewerAction,
    private val activeUploadIds: Set<MediaId>,
    private val activeDownloadIds: Set<MediaId>,
) {
    val upload = upload.takeUnless { context is MediaActionContext.RemoteAlbum }
    val download = download.takeIf {
        context !is MediaActionContext.PhoneFolder && permissionMode == LocalMediaPermissionMode.Full
    }

    fun forViewer(item: MediaItem): ViewerAction? = when {
        item.hasLocalCopy && item.hasRemoteCopy -> everywhere
        canUpload(item) && upload != null ->
            if (item.mediaId in activeUploadIds) uploading else upload.forViewer(item)
        canDownload(item) && download != null ->
            if (item.mediaId in activeDownloadIds) downloading else download.forViewer(item)
        else -> null
    }
}

@Composable
internal fun rememberTransferActions(
    context: MediaActionContext,
    askForNotifications: suspend () -> Unit,
    uploads: UploadQueue = koinInject(),
    permissions: LocalMediaPermissionCoordinator = koinInject(),
    downloads: MediaDownloadRepository = koinInject(),
): TransferActions {
    val scope = rememberCoroutineScope()
    val androidContext = LocalContext.current
    val permissionMode by permissions.mode.collectAsStateWithLifecycle()
    val downloadActivity by downloads.activity.collectAsStateWithLifecycle()
    val activeDownloadIds = remember(downloadActivity) {
        downloadActivity?.activeMediaIds?.toSet().orEmpty()
    }
    val uploadOps by uploads.operations.collectAsStateWithLifecycle()
    val activeUploadIds = remember(uploadOps) {
        uploadOps
            .filter { it.state == OperationState.Active }
            .flatMapTo(HashSet()) { snap -> snap.media.map { it.mediaId } }
    }

    val downloadIcon = painterResource(R.drawable.ic_download)
    val downloadingLabel = stringResource(R.string.media_activity_download)
    val uploadIcon = painterResource(R.drawable.ic_cloud_upload)
    val uploadingLabel = stringResource(R.string.media_activity_upload)
    val everywhereIcon = painterResource(R.drawable.ic_cloud_done)
    val everywhereLabel = stringResource(R.string.viewer_everywhere)
    val download = transferSelectionAction(
        icon = downloadIcon,
        label = stringResource(R.string.download_action),
        canTransfer = ::canDownload,
        rejectedMessage = R.string.download_enqueue_rejected,
        scope = scope,
        androidContext = androidContext,
        askForNotifications = askForNotifications,
        submit = downloads::submit,
    )
    val upload = transferSelectionAction(
        icon = uploadIcon,
        label = stringResource(R.string.upload_action),
        isPrimary = true,
        canTransfer = ::canUpload,
        rejectedMessage = R.string.upload_enqueue_rejected,
        scope = scope,
        androidContext = androidContext,
        askForNotifications = askForNotifications,
        submit = uploads::submit,
    )

    return TransferActions(
        context, permissionMode, upload, download,
        uploading = ViewerAction(uploadIcon, uploadingLabel),
        downloading = ViewerAction(downloadIcon, downloadingLabel),
        everywhere = ViewerAction(everywhereIcon, everywhereLabel),
        activeUploadIds = activeUploadIds,
        activeDownloadIds = activeDownloadIds,
    )
}

private fun transferSelectionAction(
    icon: Painter,
    label: String,
    isPrimary: Boolean = false,
    canTransfer: (MediaItem) -> Boolean,
    rejectedMessage: Int,
    scope: CoroutineScope,
    androidContext: Context,
    askForNotifications: suspend () -> Unit,
    submit: suspend (Collection<MediaId>) -> EnqueueResult,
): SelectionAction =
    SelectionAction(
        icon = icon,
        label = label,
        isPrimary = isPrimary,
        visibleFor = { items -> items.any(canTransfer) },
    ) { items, onDone ->
        // A queue that could not be saved keeps the selection, so the user can try again.
        scope.launch {
            when (submit(items.map { it.mediaId })) {
                is EnqueueResult.Accepted -> {
                    onDone()
                    askForNotifications()
                }

                EnqueueResult.NothingToTransfer -> onDone()

                EnqueueResult.Rejected ->
                    Toast.makeText(androidContext, rejectedMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

internal fun canDownload(item: MediaItem): Boolean = item.hasRemoteCopy && !item.hasLocalCopy

internal fun canUpload(item: MediaItem): Boolean = item.hasLocalCopy && !item.hasRemoteCopy
