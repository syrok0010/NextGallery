package com.syrok0010.nextgallery.feature.upload

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.syrok0010.nextgallery.app.ui.OperationStatus
import com.syrok0010.nextgallery.app.ui.Operations
import com.syrok0010.nextgallery.app.ui.OperationsScreen
import com.syrok0010.nextgallery.app.ui.rememberOperationStatus
import com.syrok0010.nextgallery.feature.albums.AlbumAdditionState
import com.syrok0010.nextgallery.feature.albums.AlbumRemovalState
import com.syrok0010.nextgallery.feature.download.MediaDownloadSource
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.router.AppNavigator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.koin.compose.koinInject

@Composable
internal fun TestOperationsScreen(
    queue: UploadQueue,
    status: OperationStatus = rememberOperationStatus(),
    indexing: Flow<LocalLibraryStatus?> = remember { flowOf(null) },
    additions: Flow<AlbumAdditionState> = remember { flowOf(AlbumAdditionState.Idle) },
    removals: Flow<AlbumRemovalState> = remember { flowOf(AlbumRemovalState.Idle) },
) {
    val downloads = koinInject<MediaDownloadSource>()
    val library = koinInject<MediaLibraryIndex>()
    val permissions = koinInject<LocalMediaPermissionCoordinator>()
    val operations =
        remember(queue, downloads, library, permissions, indexing, additions, removals) {
            Operations(queue, downloads, library, permissions, indexing, additions, removals)
        }
    OperationsScreen(operations, remember { AppNavigator() }, status)
}
