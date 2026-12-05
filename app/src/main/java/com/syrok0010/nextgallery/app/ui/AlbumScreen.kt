package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.feature.albums.AlbumContentsStatus
import com.syrok0010.nextgallery.feature.albums.AlbumContentsViewModel
import com.syrok0010.nextgallery.feature.albums.AlbumLocation
import com.syrok0010.nextgallery.feature.collection.MediaCollectionScreen
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.collection.toMediaSlots
import com.syrok0010.nextgallery.router.NextGalleryRoute
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun AlbumScreen(
    album: NextGalleryRoute.Album,
    viewModel: AlbumContentsViewModel = koinViewModel { parametersOf(album.location) },
) {
    val contents by viewModel.state.collectAsStateWithLifecycle()
    val slots = remember(contents.items) { contents.items.toMediaSlots() }
    val operations = rememberOperationStatus()
    val tileActivity = remember(operations) { operations::tileActivity }
    val selection = rememberMediaSelection()
    val removing by viewModel.removing.collectAsStateWithLifecycle()
    val departedIds by viewModel.departedIds.collectAsStateWithLifecycle()
    LaunchedEffect(departedIds) { selection.remove(departedIds) }
    val actionContext = when (val location = album.location) {
        is AlbumLocation.Remote -> MediaActionContext.RemoteAlbum(
            location = location,
            title = album.title,
            canModify = viewModel.canModify,
            removing = removing,
            onRemove = { ids -> viewModel.removeMembers(album.title, ids) },
        )

        is AlbumLocation.Folder -> MediaActionContext.PhoneFolder(location)
    }
    val actions = rememberMediaActions(
        context = actionContext,
        selection = selection,
    )
    MediaCollectionScreen(
        slots = slots,
        emptyContent = { AlbumContentsStatus(contents, viewModel::refresh) },
        tileActivity = tileActivity,
        selection = selection.takeIf { actions.selectionActions.isNotEmpty() },
        selectionActions = actions.selectionActions,
        viewerActions = actions.viewerActions,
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
}
