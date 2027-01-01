package com.syrok0010.nextgallery.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.core.operation.Operation
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.feature.download.MediaDownloadSource
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.upload.UploadQueue

/** Collect the detailed rows only while the screen is visible. The pill keeps its compact summaries. */
@Composable
internal fun OperationStatus.rows(
    uploads: UploadQueue,
    downloads: MediaDownloadSource,
    library: MediaLibraryIndex,
    permissions: LocalMediaPermissionCoordinator,
): List<Operation> {
    val jobs by downloads.entries.collectAsStateWithLifecycle()
    val activity by downloads.activity.collectAsStateWithLifecycle()
    val catalog by library.changes.collectAsStateWithLifecycle(library.current)
    val mode by permissions.mode.collectAsStateWithLifecycle()
    val incoming = remember(jobs, activity, catalog, mode) {
        jobs.map { it.asTransfer(activity, catalog.byId, mode == LocalMediaPermissionMode.Full) }
    }
    val outgoing by uploads.entries.collectAsStateWithLifecycle()
    val sent = remember(outgoing) { outgoing.map { it.asTransfer() } }
    return buildList {
        summaries.filterNotTo(this) { it.kind.isTransfer || it.kind == OperationKind.Delete }
        addAll(sent)
        addAll(incoming)
    }
}
