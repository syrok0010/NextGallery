package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.feature.deletion.PhoneDeletion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.syrok0010.nextgallery.app.ui.OperationStatus
import com.syrok0010.nextgallery.app.ui.Operations
import com.syrok0010.nextgallery.app.ui.OperationsScreen
import com.syrok0010.nextgallery.app.ui.rememberOperationStatus
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.feature.albums.AlbumAdditionState
import com.syrok0010.nextgallery.feature.albums.AlbumRemovalState
import com.syrok0010.nextgallery.feature.deletion.DeletionHistory
import com.syrok0010.nextgallery.feature.deletion.DeletionState
import com.syrok0010.nextgallery.feature.download.MediaDownloadSource
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.router.AppNavigator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.koin.compose.koinInject

internal class TestDeletionHistory(initial: DeletionState = DeletionState()) : DeletionHistory {
    override val state = MutableStateFlow(initial)
    val dismissed = mutableListOf<Pair<String, MediaId>>()
    override fun clearFinished() = Unit
    override fun dismissFailure(id: String, mediaId: MediaId) {
        dismissed.add(id to mediaId)
    }
}

@Composable
internal fun TestOperationsScreen(
    queue: UploadQueue,
    status: OperationStatus = rememberOperationStatus(),
    indexing: Flow<LocalLibraryStatus?> = remember { flowOf(null) },
    additions: Flow<AlbumAdditionState> = remember { flowOf(AlbumAdditionState.Idle) },
    removals: Flow<AlbumRemovalState> = remember { flowOf(AlbumRemovalState.Idle) },
    deletions: DeletionHistory = remember { TestDeletionHistory() },
    deletion: PhoneDeletion = koinInject(),
) {
    val downloads = koinInject<MediaDownloadSource>()
    val library = koinInject<MediaLibraryIndex>()
    val permissions = koinInject<LocalMediaPermissionCoordinator>()
    val operations =
        remember(queue, downloads, deletions, deletion, library, permissions, indexing, additions, removals) {
            Operations(
                queue,
                downloads,
                deletions,
                deletion,
                library,
                permissions,
                indexing,
                additions,
                removals,
            )
        }
    OperationsScreen(operations, remember { AppNavigator() }, status)
}
