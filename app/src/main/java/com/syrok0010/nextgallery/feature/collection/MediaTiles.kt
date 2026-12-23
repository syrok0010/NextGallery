package com.syrok0010.nextgallery.feature.collection

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.media.hasRemoteCopy
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import java.time.LocalDate
import java.time.YearMonth

@Composable
internal fun MediaDayHeader(dayId: Int, modifier: Modifier = Modifier) {
    val formatter = rememberDateFormatter(R.string.timeline_day_header_pattern)
    val title = remember(dayId, formatter) {
        LocalDate.ofEpochDay(dayId.toLong()).format(formatter)
    }
    MediaSectionHeader(title = title, modifier = modifier)
}

@Composable
internal fun MediaMonthHeader(month: YearMonth, modifier: Modifier = Modifier) {
    val formatter = rememberDateFormatter(R.string.timeline_month_header_pattern)
    val title = remember(month, formatter) {
        month.format(formatter).replaceFirstChar { it.titlecase() }
    }
    MediaSectionHeader(title = title, modifier = modifier)
}

@Composable
private fun MediaSectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 6.dp),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Immutable
internal data class MediaTileLabels(
    val cloudCopy: String,
    val localCopy: String,
    val bothCopies: String,
    val videoBadge: String,
) {
    fun copyAvailability(hasLocal: Boolean, hasRemote: Boolean): String =
        when {
            hasLocal && hasRemote -> bothCopies
            hasLocal -> localCopy
            hasRemote -> cloudCopy
            else -> ""
        }
}

@Composable
internal fun rememberMediaTileLabels(): MediaTileLabels {
    val cloud = stringResource(R.string.media_cloud_copy)
    val local = stringResource(R.string.media_local_copy)
    val video = stringResource(R.string.media_video_badge)
    return remember(cloud, local, video) {
        MediaTileLabels(
            cloudCopy = cloud,
            localCopy = local,
            bothCopies = "$local, $cloud",
            videoBadge = video,
        )
    }
}

/** Shared by all visible tiles. Selection and operation state are read by each tile. */
internal class MediaTileContext(
    val host: MediaGridHost,
    private val zoom: MediaGridZoomState,
    val presentation: MediaGridPresentation,
    val labels: MediaTileLabels,
    val requestFactory: MediaImageRequestFactory,
) {
    val zoomLevel get() = zoom.settledLevel

    fun onTap(item: MediaItem) {
        zoom.onTileTap(item, selectionActive = host.selection?.active == true) {
            host.onTap(it.mediaId)
        }
    }
}

@Composable
internal fun MediaSlotTile(
    slot: MediaSlot,
    context: MediaTileContext,
    deferUncachedImage: Boolean,
) {
    val item = slot.mediaItem
    if (item == null) {
        PlaceholderMediaTile()
        return
    }
    val level = context.zoomLevel
    val tileContent = remember(item, level, context.presentation.tileContentFactory) {
        context.presentation.tileContentFactory.create(item, level)
    }
    if (level.zoomsOnTap && context.host.selection?.active != true) {
        DenseMediaTile(item, context, tileContent, deferUncachedImage)
    } else {
        InteractiveMediaTile(item, context, tileContent)
    }
}

@Composable
private fun PlaceholderMediaTile() {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
}

/**
 * Lightweight tile for dense overview levels (e.g. 12-column Months) where tapping zooms in
 * instead of opening the viewer and badges/selection overlays are absent.
 */
@Composable
private fun DenseMediaTile(
    item: MediaItem,
    context: MediaTileContext,
    tileContent: MediaTileContent,
    deferUncachedImage: Boolean,
) {
    val currentOnClick by rememberUpdatedState { context.onTap(item) }
    val requestFactory = context.requestFactory
    val imagePurpose = context.zoomLevel.imagePurpose
    val shouldLoadImage = !deferUncachedImage ||
        requestFactory.hasCachedThumbnail(item, imagePurpose)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(item.mediaId) {
                detectTapGestures(onTap = { currentOnClick() })
            },
    ) {
        if (shouldLoadImage) {
            MediaAssetImage(
                item = item,
                purpose = imagePurpose,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                requestFactory = requestFactory,
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(),
        ) {
            MediaTileFooter(tileContent)
        }
    }
}

@Composable
private fun InteractiveMediaTile(
    item: MediaItem,
    context: MediaTileContext,
    tileContent: MediaTileContent,
) {
    val selection = context.host.selection
    val selectionActive = selection?.active == true
    val selected = if (selection != null && selectionActive) {
        remember(selection, item.mediaId) {
            derivedStateOf { selection.isSelected(item.mediaId) }
        }.value
    } else {
        false
    }
    val activity = context.presentation.tileActivity?.let { activityFor ->
        remember(activityFor, item) { derivedStateOf { activityFor(item) } }.value
    }
    val labels = context.labels
    val copyDescription = activity?.let { activityDescription(it) } ?: labels.copyAvailability(
        hasLocal = item.hasLocalCopy,
        hasRemote = item.hasRemoteCopy,
    )

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .then(context.host.tileModifier(item.mediaId))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics(mergeDescendants = true) {
                contentDescription = item.displayName
                if (copyDescription.isNotEmpty()) {
                    stateDescription = copyDescription
                }
                if (selection != null) {
                    onLongClick {
                        selection.select(item.mediaId)
                        true
                    }
                }
            }.clickable { context.onTap(item) },
    ) {
        MediaAssetImage(
            item = item,
            purpose = context.zoomLevel.imagePurpose,
            contentDescription = null,
            modifier = Modifier
                .fillMaxSize()
                .selectionTileTransform(selected = selected, selectionActive = selectionActive)
                .then(
                    if (activity?.operation == MediaTileOperation.Delete) {
                        Modifier.alpha(0.55f)
                    } else {
                        Modifier
                    },
                ),
            contentScale = ContentScale.Crop,
            requestFactory = context.requestFactory,
        )

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(),
        ) {
            MediaTileFooter(tileContent)
        }

        if (activity != null) {
            MediaTileActivityIndicator(
                activity,
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
            )
        } else if (tileContent.showCopyBadges && (item.hasLocalCopy || item.hasRemoteCopy)) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (item.hasLocalCopy) {
                    LocalDeviceIndicator()
                }
                if (item.hasRemoteCopy) {
                    RemoteCloudIndicator()
                }
            }
        }

        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(24.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                    .border(2.dp, MaterialTheme.colorScheme.onPrimary, CircleShape),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.align(Alignment.Center).size(16.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        } else if (selectionActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(24.dp)
                    .background(Color.Black.copy(alpha = 0.32f), CircleShape)
                    .border(1.5.dp, Color.White.copy(alpha = 0.8f), CircleShape),
            )
        }

        if (tileContent.showVideoBadge && item.isVideo) {
            VideoPlayIndicator(
                contentDescription = labels.videoBadge,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
            )
        }
    }
}

@Composable
private fun MediaTileFooter(content: MediaTileContent) {
    if (content.primaryText == null && content.secondaryText == null) return
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .8f))),
            ).padding(start = 6.dp, end = 6.dp, top = 18.dp, bottom = 5.dp),
    ) {
        content.primaryText?.let {
            Text(it, color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
        content.secondaryText?.let {
            Text(
                it,
                color = Color.White.copy(alpha = .9f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun activityDescription(activity: MediaTileActivity): String {
    val operation = stringResource(
        when (activity.operation) {
            MediaTileOperation.Upload -> R.string.media_activity_upload
            MediaTileOperation.Download -> R.string.media_activity_download
            MediaTileOperation.AddToAlbum -> R.string.media_activity_album
            MediaTileOperation.RemoveFromAlbum -> R.string.album_remove_action
            MediaTileOperation.Delete -> R.string.media_activity_delete
        },
    )
    return activity.progress?.let {
        stringResource(R.string.media_activity_progress, operation, (it * 100).toInt())
    } ?: operation
}

@Composable
private fun VideoPlayIndicator(contentDescription: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(22.dp)
            .background(Color.Black.copy(alpha = 0.48f), CircleShape)
            .testTag("video-play-indicator"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_video_play),
            contentDescription = contentDescription,
            modifier = Modifier.size(14.dp),
            tint = Color.White.copy(alpha = 0.94f),
        )
    }
}

@Composable
private fun RemoteCloudIndicator(modifier: Modifier = Modifier) {
    MediaCopyIndicator(
        iconRes = R.drawable.ic_cloud,
        testTag = "remote-cloud-indicator",
        modifier = modifier,
        foregroundOffsetY = 0.5.dp,
    )
}

@Composable
private fun LocalDeviceIndicator(modifier: Modifier = Modifier) {
    MediaCopyIndicator(
        iconRes = R.drawable.ic_phone,
        testTag = "local-device-indicator",
        modifier = modifier,
    )
}

@Composable
private fun MediaCopyIndicator(
    @DrawableRes iconRes: Int,
    testTag: String,
    modifier: Modifier = Modifier,
    foregroundOffsetY: Dp = 0.dp,
) {
    Box(
        modifier = modifier
            .size(16.dp)
            .testTag(testTag),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = foregroundOffsetY)
                .size(14.dp),
            tint = Color.Black.copy(alpha = 0.58f),
        )
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.Center)
                .size(12.dp),
            tint = Color.White.copy(alpha = 0.92f),
        )
    }
}

@Composable
private fun Modifier.selectionTileTransform(
    selected: Boolean,
    selectionActive: Boolean,
): Modifier {
    if (!selectionActive) return this
    val imageScale by animateFloatAsState(
        targetValue = if (selected) SELECTED_TILE_SCALE else 1f,
        label = "tileSelectionScale",
    )
    val imageCorner by animateDpAsState(
        targetValue = if (selected) SELECTED_TILE_CORNER else 0.dp,
        label = "tileSelectionCorner",
    )
    if (imageScale == 1f && imageCorner == 0.dp) return this
    return graphicsLayer {
        scaleX = imageScale
        scaleY = imageScale
        shape = RoundedCornerShape(imageCorner)
        clip = imageCorner > 0.dp
    }
}

private const val SELECTED_TILE_SCALE = 0.86f
private val SELECTED_TILE_CORNER = 10.dp
