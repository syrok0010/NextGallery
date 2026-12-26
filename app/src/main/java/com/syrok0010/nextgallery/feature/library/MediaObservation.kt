package com.syrok0010.nextgallery.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import org.koin.compose.koinInject

/** Only composed tiles and pages subscribe. A recycled tile must never show the previous ID. */
@Composable
internal fun rememberMediaItem(id: MediaId?): MediaItem? {
    if (id == null) return null
    val library = koinInject<MediaLibraryIndex>()
    return key(library, id) {
        val flow = remember { library.observe(id) }
        flow.collectAsStateWithLifecycle(library[id]).value
    }
}
