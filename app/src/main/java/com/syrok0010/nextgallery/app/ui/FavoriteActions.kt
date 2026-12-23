package com.syrok0010.nextgallery.app.ui

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.ViewerAction
import com.syrok0010.nextgallery.feature.collection.forViewer
import com.syrok0010.nextgallery.feature.favorites.CloudFavorites
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal class FavoriteActions(
    addIcon: Painter,
    removeIcon: Painter,
    addLabel: String,
    removeLabel: String,
    private val savingLabel: String,
    private val pending: Set<Long>,
    private val set: (Set<Long>, Boolean) -> Boolean,
) {
    val add = action(addIcon, addLabel, true)
    val remove = action(removeIcon, removeLabel, false)

    fun forViewer(item: MediaItem): ViewerAction? {
        val id = item.remoteFileId ?: return null
        val action = if (item.isFavorite) remove else add
        return if (id in pending) {
            ViewerAction(action.icon, savingLabel)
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
            val ids = items.mapNotNullTo(mutableSetOf()) { item ->
                item.remoteFileId?.takeIf { item.isFavorite != favorite }
            }
            if (ids.isNotEmpty() && set(ids, favorite)) onDone()
        }
}

@Composable
internal fun rememberFavoriteActions(
    favorites: CloudFavorites = koinInject(),
    scope: CoroutineScope = koinInject(),
): FavoriteActions {
    val context = LocalContext.current.applicationContext
    var pending by remember { mutableStateOf(emptySet<Long>()) }
    return FavoriteActions(
        rememberVectorPainter(Icons.Default.FavoriteBorder),
        rememberVectorPainter(Icons.Default.Favorite),
        stringResource(R.string.favorite_add),
        stringResource(R.string.favorite_remove),
        stringResource(R.string.favorite_saving),
        pending,
    ) { ids, favorite ->
        if (ids.any { it in pending }) return@FavoriteActions false
        pending += ids
        scope.launch {
            try {
                if (!favorites.set(ids, favorite)) {
                    Toast.makeText(context, R.string.favorite_failed, Toast.LENGTH_SHORT).show()
                }
            } finally {
                pending -= ids
            }
        }
        true
    }
}
