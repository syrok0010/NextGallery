package com.syrok0010.nextgallery.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import org.koin.compose.koinInject

internal val LocalCanonicalMediaLibrary =
    staticCompositionLocalOf<State<CanonicalMediaLibrary>?> { null }

/**
 * Collects the library snapshot once for the subtree so individual tiles and pages read through
 * [derivedStateOf] instead of opening a lifecycle-aware flow collector per visible tile.
 */
@Composable
internal fun ProvideCanonicalMediaLibrary(content: @Composable () -> Unit) {
    if (LocalCanonicalMediaLibrary.current != null) {
        content()
        return
    }
    val library = koinInject<MediaLibraryIndex>()
    val snapshot = key(library) {
        library.changes.collectAsStateWithLifecycle(library.current)
    }
    CompositionLocalProvider(LocalCanonicalMediaLibrary provides snapshot, content = content)
}

/** Only composed tiles and pages observe items. A recycled tile must never show the previous ID. */
@Composable
internal fun rememberMediaItem(id: MediaId?): MediaItem? {
    if (id == null) return null
    val shared = LocalCanonicalMediaLibrary.current
    if (shared != null) {
        return remember(shared, id) {
            derivedStateOf { shared.value.byId[id] }
        }.value
    }
    val library = koinInject<MediaLibraryIndex>()
    return key(library, id) {
        val flow = remember { library.observe(id) }
        flow.collectAsStateWithLifecycle(library[id]).value
    }
}
