package com.syrok0010.nextgallery.feature.collection

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.Disposable
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import com.syrok0010.nextgallery.feature.images.localMemoryCacheKey
import kotlinx.coroutines.flow.distinctUntilChanged
import org.koin.compose.koinInject

/**
 * Prefetches local thumbnails just outside the visible grid viewport via Coil's [ImageLoader.enqueue]
 * so scrolling reveals tiles straight from Coil's memory cache without placeholder flicker.
 */
@Composable
internal fun MediaGridPrefetchEffect(
    layout: MediaGridLayout,
    gridState: LazyGridState,
    zoomLevel: MediaGridZoomLevel,
    enabled: Boolean,
    requestFactory: MediaImageRequestFactory = koinInject(),
    imageLoader: ImageLoader = koinInject(),
) {
    val activeRequests = remember { LinkedHashMap<MediaId, Disposable>() }

    DisposableEffect(Unit) {
        onDispose {
            activeRequests.values.forEach(Disposable::dispose)
            activeRequests.clear()
        }
    }

    LaunchedEffect(layout, gridState, zoomLevel, enabled, requestFactory, imageLoader) {
        if (!enabled) {
            activeRequests.values.forEach(Disposable::dispose)
            activeRequests.clear()
            return@LaunchedEffect
        }
        var previousFirstVisible = -1
        var scrollingDown = true
        snapshotFlow {
            val visible = gridState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) {
                null
            } else {
                visible.first().index to visible.last().index
            }
        }.distinctUntilChanged().collect { range ->
            val (firstVisible, lastVisible) = range ?: return@collect
            if (previousFirstVisible >= 0 && firstVisible != previousFirstVisible) {
                scrollingDown = firstVisible > previousFirstVisible
            }
            previousFirstVisible = firstVisible

            val candidates = selectLocalPrefetchCandidates(
                items = layout.items,
                firstVisibleIndex = firstVisible,
                lastVisibleIndex = lastVisible,
                columns = zoomLevel.columns,
                scrollingDown = scrollingDown,
            )
            val desiredIds = candidates.mapTo(HashSet(candidates.size)) { it.mediaId }
            val iterator = activeRequests.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in desiredIds) {
                    entry.value.dispose()
                    iterator.remove()
                }
            }

            val memoryCache = imageLoader.memoryCache
            val purpose = zoomLevel.imagePurpose
            for (item in candidates) {
                if (item.mediaId in activeRequests) continue
                val local = item.localCopy ?: continue
                val cacheKey = localMemoryCacheKey(local, purpose)
                if (memoryCache?.get(MemoryCache.Key(cacheKey)) != null) continue
                val request = requestFactory.localThumbnailPrefetchRequest(
                    item,
                    purpose,
                ) ?: continue
                activeRequests[item.mediaId] = imageLoader.enqueue(request)
            }
        }
    }
}

@VisibleForTesting
internal fun selectLocalPrefetchCandidates(
    items: List<MediaGridItem>,
    firstVisibleIndex: Int,
    lastVisibleIndex: Int,
    columns: Int,
    scrollingDown: Boolean,
): List<MediaItem> {
    if (items.isEmpty() || firstVisibleIndex > lastVisibleIndex) return emptyList()
    val visibleCount = (lastVisibleIndex - firstVisibleIndex + 1).coerceAtLeast(columns * 4)
    val aheadBudget = (visibleCount * 2).coerceIn(columns * 4, MAX_PREFETCH_AHEAD)
    val behindBudget = (visibleCount / 2).coerceIn(columns * 2, MAX_PREFETCH_BEHIND)
    val result = ArrayList<MediaItem>(aheadBudget + behindBudget)

    fun collectForward(start: Int, limit: Int) {
        var idx = start
        var collected = 0
        while (idx < items.size && collected < limit) {
            val item = (items[idx] as? MediaGridItem.Slot)?.slot?.mediaItem
            if (item != null && item.localCopy != null) {
                result += item
                collected++
            }
            idx++
        }
    }

    fun collectBackward(start: Int, limit: Int) {
        var idx = start
        var collected = 0
        while (idx >= 0 && collected < limit) {
            val item = (items[idx] as? MediaGridItem.Slot)?.slot?.mediaItem
            if (item != null && item.localCopy != null) {
                result += item
                collected++
            }
            idx--
        }
    }

    if (scrollingDown) {
        collectForward(lastVisibleIndex + 1, aheadBudget)
        collectBackward(firstVisibleIndex - 1, behindBudget)
    } else {
        collectBackward(firstVisibleIndex - 1, aheadBudget)
        collectForward(lastVisibleIndex + 1, behindBudget)
    }
    return result
}

private const val MAX_PREFETCH_AHEAD = 60
private const val MAX_PREFETCH_BEHIND = 18
