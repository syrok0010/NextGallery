package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.feature.albums.AlbumOrigin
import com.syrok0010.nextgallery.feature.albums.Albums
import com.syrok0010.nextgallery.feature.albums.AlbumsPanel
import com.syrok0010.nextgallery.router.AppNavigator
import com.syrok0010.nextgallery.router.NextGalleryRoute
import org.koin.compose.koinInject

@Composable
internal fun AlbumsScreen(navigator: AppNavigator = koinInject(), albums: Albums = koinInject()) {
    val state by albums.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var filter by rememberSaveable { mutableStateOf<AlbumOrigin?>(null) }
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 24
        }
    }
    LibraryScreenScaffold(
        TopLevelDestination.Albums,
        onRefresh = albums::refreshCatalog,
        scrolled = scrolled,
    ) {
        AlbumsPanel(state, listState, filter, {
            filter = it
        }, albums::refreshCatalog, { album ->
            album.location?.let {
                navigator.open(NextGalleryRoute.Album(it, album.name))
            }
        })
    }
}
