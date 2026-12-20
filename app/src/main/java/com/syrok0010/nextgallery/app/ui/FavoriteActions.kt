package com.syrok0010.nextgallery.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.ViewerAction
import com.syrok0010.nextgallery.feature.collection.forViewer
import com.syrok0010.nextgallery.feature.favorites.CloudFavorites
import org.koin.compose.koinInject

internal class FavoriteActions(
    addIcon: Painter,
    removeIcon: Painter,
    addLabel: String,
    removeLabel: String,
    private val pending: Set<Long>,
    private val set: (List<MediaItem>, Boolean) -> Boolean,
) {
    val add = action(addIcon, addLabel, true)
    val remove = action(removeIcon, removeLabel, false)

    fun forViewer(item: MediaItem): ViewerAction? {
        val id = item.remoteFileId ?: return null
        val action = if (item.isFavorite) remove else add
        return if (id in pending) {
            ViewerAction(
                action.icon,
                action.label,
            )
        } else {
            action.forViewer(item)
        }
    }

    private fun action(icon: Painter, label: String, favorite: Boolean) =
        SelectionAction(
            icon = icon,
            label = label,
            visibleFor = { items ->
                val cloud = items.filter { it.remoteFileId != null }
                cloud.isNotEmpty() &&
                    cloud.none { it.remoteFileId in pending } &&
                    cloud.any { !it.isFavorite } == favorite
            },
        ) { items, onDone ->
            if (set(items, favorite)) onDone()
        }
}

@Composable
internal fun rememberFavoriteActions(favorites: CloudFavorites = koinInject()): FavoriteActions {
    val pending by favorites.pending.collectAsStateWithLifecycle()
    return FavoriteActions(
        rememberVectorPainter(Icons.Default.FavoriteBorder),
        rememberVectorPainter(Icons.Default.Favorite),
        stringResource(R.string.favorite_add),
        stringResource(R.string.favorite_remove),
        pending,
        favorites::set,
    )
}
