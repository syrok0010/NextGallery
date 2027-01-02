package com.syrok0010.nextgallery.feature.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.lerp
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import kotlin.math.roundToInt
import org.koin.compose.koinInject

/**
 * Pinch-to-zoom transition overlay mounted only while [zoomState] has an active gesture.
 * Reads [MediaGridZoomState.rawZ] only in Placement so moving within a level pair triggers
 * zero recompositions and zero tile re-measurements.
 */
@Composable
internal fun MediaGridZoomOverlay(
    zoomState: MediaGridZoomState,
    requestFactory: MediaImageRequestFactory = koinInject(),
    library: MediaLibraryIndex = koinInject(),
) {
    val slots = zoomState.slots
    if (!zoomState.isGestureActive || slots.isEmpty()) return
    // Snapshot once per gesture/slot set so mounting hundreds of zoom tiles adds zero subscriptions.
    val mediaById = remember(slots, library) { library.current.byId }

    val activeSegment by remember(zoomState) {
        var previousSegment: Int? = null
        var previousRawZ: Float? = null
        derivedStateOf {
            val rawZ = zoomState.rawZ
            val preferLower = previousRawZ?.let { rawZ < it } ?: false
            val next = zoomState.zoomRange.resolveZoomSegment(
                rawZ = rawZ,
                previousSegment = previousSegment,
                preferLowerAtBoundary = preferLower,
            )
            previousSegment = next
            previousRawZ = rawZ
            next
        }
    }

    val anchor = zoomState.anchor
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clipToBounds(),
    ) {
        val viewportWidthPx = constraints.maxWidth.toFloat()
        val viewportHeightPx = constraints.maxHeight.toFloat()
        val horizontalPaddingPx = with(density) { MediaGridMetrics.HorizontalPadding.toPx() }
        val gapPx = with(density) { MediaGridMetrics.TileGap.toPx() }
        val headerHeightPx = zoomState.measuredHeaderHeightPx
            ?: with(density) { MediaGridMetrics.SectionHeaderHeight.toPx() }

        val levels = MediaGridZoomLevel.entries
        val fromLevel = levels[activeSegment]
        val toLevel = levels[activeSegment + 1]
        val input = ZoomTransitionInput(
            slots = slots,
            fromLevel = fromLevel,
            toLevel = toLevel,
            anchor = anchor,
            viewport = ZoomViewport(
                widthPx = viewportWidthPx,
                heightPx = viewportHeightPx,
                horizontalPaddingPx = horizontalPaddingPx,
                gapPx = gapPx,
                headerHeightPx = headerHeightPx,
            ),
            groupingPolicy = zoomState.groupingPolicy,
        )

        val plan = remember(
            input,
        ) {
            buildZoomTransitionPlan(input)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = MediaGridMetrics.HorizontalPadding),
        ) {
            ZoomTransitionView(
                plan = plan,
                headerHeightPx = headerHeightPx,
                segment = activeSegment,
                zoomState = zoomState,
                mediaById = mediaById,
                requestFactory = requestFactory,
            )
        }
    }
}

@Composable
private fun ZoomTransitionView(
    plan: ZoomTransitionPlan,
    headerHeightPx: Float,
    segment: Int,
    zoomState: MediaGridZoomState,
    mediaById: Map<MediaId, MediaItem>,
    requestFactory: MediaImageRequestFactory,
) {
    val baseTilePx = maxOf(plan.fromTileSizePx, plan.toTileSizePx).roundToInt().coerceAtLeast(1)
    val headerHeightInt = headerHeightPx.roundToInt().coerceAtLeast(1)

    Layout(
        content = {
            plan.cells.fastForEach { cell ->
                if (cell.hasSameMedia) {
                    val slot = requireNotNull(cell.fromSlot)
                    ZoomTile(
                        item = slot.mediaId?.let(mediaById::get),
                        imagePurpose = plan.fromLevel.imagePurpose,
                        requestFactory = requestFactory,
                    )
                } else {
                    cell.fromSlot?.let {
                        ZoomTile(
                            item = it.mediaId?.let(mediaById::get),
                            imagePurpose = plan.fromLevel.imagePurpose,
                            requestFactory = requestFactory,
                        )
                    }
                    cell.toSlot?.let {
                        ZoomTile(
                            item = it.mediaId?.let(mediaById::get),
                            imagePurpose = plan.toLevel.imagePurpose,
                            requestFactory = requestFactory,
                        )
                    }
                }
            }
            plan.headers.fastForEach { header ->
                when (val item = header.item) {
                    is MediaGridItem.DayHeader -> MediaDayHeader(item.dayId)
                    is MediaGridItem.MonthHeader -> MediaMonthHeader(item.month)
                    is MediaGridItem.Slot -> Unit
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val tileConstraints = Constraints.fixed(baseTilePx, baseTilePx)
        val headerConstraints = Constraints.fixed(constraints.maxWidth, headerHeightInt)

        val tileCount = measurables.size - plan.headers.size
        val placeables = ArrayList<Placeable>(measurables.size)
        for (i in 0 until tileCount) {
            placeables += measurables[i].measure(tileConstraints)
        }
        for (i in tileCount until measurables.size) {
            placeables += measurables[i].measure(headerConstraints)
        }

        layout(constraints.maxWidth, constraints.maxHeight) {
            val rawZ = zoomState.rawZ
            val t = (rawZ - segment.toFloat()).coerceIn(0f, 1f)
            val tileSize = zoomState.zoomRange.zoomTileSizePx(
                rawZ,
                segment,
                plan.fromTileSizePx,
                plan.toTileSizePx,
            )
            val scale = tileSize / baseTilePx.toFloat()
            val alphaFrom = 1f - t
            val alphaTo = t
            val fadeOutAlpha = (1f - t / HeaderFadeWindow).coerceIn(0f, 1f)
            val fadeInAlpha = ((t - (1f - HeaderFadeWindow)) / HeaderFadeWindow).coerceIn(0f, 1f)
            val viewportW = constraints.maxWidth.toFloat()
            val viewportH = constraints.maxHeight.toFloat()

            var pIdx = 0
            for (i in plan.cells.indices) {
                val cell = plan.cells[i]
                val x = lerp(cell.fromX, cell.toX, t)
                val y = lerp(cell.fromY, cell.toY, t)
                val visible = x + tileSize > 0f &&
                    x < viewportW &&
                    y + tileSize > 0f &&
                    y < viewportH

                if (cell.hasSameMedia) {
                    val placeable = placeables[pIdx++]
                    if (visible) {
                        placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = scale
                            scaleY = scale
                        }
                    }
                } else {
                    if (cell.fromSlot != null) {
                        val placeable = placeables[pIdx++]
                        if (visible && alphaFrom > 0.001f) {
                            placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scale
                                scaleY = scale
                                alpha = alphaFrom
                            }
                        }
                    }
                    if (cell.toSlot != null) {
                        val placeable = placeables[pIdx++]
                        if (visible && alphaTo > 0.001f) {
                            placeable.placeWithLayer(x = x.roundToInt(), y = y.roundToInt()) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scale
                                scaleY = scale
                                alpha = alphaTo
                            }
                        }
                    }
                }
            }

            for (i in plan.headers.indices) {
                val header = plan.headers[i]
                val placeable = placeables[pIdx++]
                val fromY = header.fromY
                val toY = header.toY
                val headerAlpha: Float
                val y: Float
                when {
                    fromY != null && toY != null -> {
                        headerAlpha = 1f
                        y = lerp(fromY, toY, t)
                    }

                    fromY != null -> {
                        headerAlpha = fadeOutAlpha
                        y = fromY
                    }

                    toY != null -> {
                        headerAlpha = fadeInAlpha
                        y = toY
                    }

                    else -> continue
                }
                if (headerAlpha <= 0.001f) continue
                if (y + headerHeightPx > 0f && y < viewportH) {
                    placeable.placeWithLayer(x = 0, y = y.roundToInt()) {
                        alpha = headerAlpha
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomTile(
    item: MediaItem?,
    imagePurpose: MediaImagePurpose,
    requestFactory: MediaImageRequestFactory,
) {
    if (item == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
    } else {
        MediaAssetImage(
            item = item,
            purpose = imagePurpose,
            contentDescription = item.displayName,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop,
            requestFactory = requestFactory,
        )
    }
}

private const val HeaderFadeWindow = 0.15f
