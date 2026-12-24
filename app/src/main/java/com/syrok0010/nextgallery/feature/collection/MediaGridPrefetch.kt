package com.syrok0010.nextgallery.feature.collection

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import coil3.ImageLoader
import coil3.request.Disposable
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.runningFold
import org.koin.compose.koinInject

/**
 * Prefetches local thumbnails just outside the visible grid viewport via Coil's [ImageLoader.enqueue]
 * so scrolling reveals tiles straight from Coil's memory cache without placeholder flicker.
 */
@Composable
internal fun MediaGridPrefetchEffect(
    layout: MediaGridLayout,
    zoomLevel: MediaGridZoomLevel,
    enabled: Boolean,
    library: MediaLibraryIndex = koinInject(),
    requestFactory: MediaImageRequestFactory = koinInject(),
    imageLoader: ImageLoader = koinInject(),
) {
    if (!enabled) return
    LaunchedEffect(layout, zoomLevel, library, requestFactory, imageLoader) {
        // Yield briefly after fast fling, scrollbar drag, or zoom so the visible viewport gets
        // priority on disk/decode slots before off-screen prefetch starts.
        delay(PREFETCH_SETTLE_DELAY_MILLIS)
        val activeRequests = LinkedHashMap<MediaId, Disposable>()
        try {
            snapshotFlow { layout.visibleSlots() }
                .filterNotNull()
                .distinctUntilChanged()
                .runningFold<IntRange, PrefetchViewport?>(null) { previous, visibleSlots ->
                    val scrollingDown = when {
                        previous == null -> true

                        visibleSlots.first != previous.visibleSlots.first ->
                            visibleSlots.first > previous.visibleSlots.first

                        else -> previous.scrollingDown
                    }
                    PrefetchViewport(visibleSlots, scrollingDown)
                }.filterNotNull()
                .collect { viewport ->
                    val candidates = selectLocalPrefetchCandidates(
                        layout = layout,
                        visibleSlots = viewport.visibleSlots,
                        columns = zoomLevel.columns,
                        scrollingDown = viewport.scrollingDown,
                    )
                    reconcilePrefetchRequests(
                        activeRequests = activeRequests,
                        candidates = candidates.mapNotNull(library.current.byId::get),
                        purpose = zoomLevel.imagePurpose,
                        requestFactory = requestFactory,
                        imageLoader = imageLoader,
                    )
                }
        } finally {
            activeRequests.values.forEach(Disposable::dispose)
        }
    }
}

private data class PrefetchViewport(val visibleSlots: IntRange, val scrollingDown: Boolean)

private fun reconcilePrefetchRequests(
    activeRequests: MutableMap<MediaId, Disposable>,
    candidates: List<MediaItem>,
    purpose: MediaImagePurpose,
    requestFactory: MediaImageRequestFactory,
    imageLoader: ImageLoader,
) {
    val desiredIds = candidates.mapTo(HashSet(candidates.size)) { it.mediaId }
    val iterator = activeRequests.entries.iterator()
    while (iterator.hasNext()) {
        val entry = iterator.next()
        if (entry.key !in desiredIds || entry.value.isDisposed) {
            entry.value.dispose()
            iterator.remove()
        }
    }
    for (item in candidates) {
        if (item.mediaId in activeRequests) continue
        val request = requestFactory.localThumbnailPrefetchRequest(item, purpose) ?: continue
        activeRequests[item.mediaId] = imageLoader.enqueue(request)
    }
}

@VisibleForTesting
internal fun selectLocalPrefetchCandidates(
    layout: MediaGridLayout,
    visibleSlots: IntRange,
    columns: Int,
    scrollingDown: Boolean,
): List<MediaId> {
    if (visibleSlots.isEmpty() || columns <= 0) return emptyList()
    val visibleCount = (visibleSlots.last - visibleSlots.first + 1).coerceAtLeast(columns * 4)
    val aheadBudget = (visibleCount * 2).coerceIn(0, MAX_PREFETCH_AHEAD)
    val behindBudget = (visibleCount / 2).coerceIn(0, MAX_PREFETCH_BEHIND)
    val aheadScanLimit = physicalScanLimit(aheadBudget, columns)
    val behindScanLimit = physicalScanLimit(behindBudget, columns)
    val isLocal = MediaSlot::hasLocalCopy
    return if (scrollingDown) {
        layout.mediaAfter(visibleSlots.last, aheadBudget, isLocal, aheadScanLimit) +
            layout.mediaBefore(visibleSlots.first, behindBudget, isLocal, behindScanLimit)
    } else {
        layout.mediaBefore(visibleSlots.first, aheadBudget, isLocal, aheadScanLimit) +
            layout.mediaAfter(visibleSlots.last, behindBudget, isLocal, behindScanLimit)
    }
}

private fun physicalScanLimit(itemBudget: Int, columns: Int): Int {
    if (itemBudget <= 0) return 0
    return ((itemBudget + columns - 1) / columns) * columns
}

private const val MAX_PREFETCH_AHEAD = 60
private const val MAX_PREFETCH_BEHIND = 18
private const val PREFETCH_SETTLE_DELAY_MILLIS = 250L
