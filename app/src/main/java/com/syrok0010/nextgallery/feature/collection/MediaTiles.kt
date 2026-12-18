package com.syrok0010.nextgallery.feature.collection

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.hasLocalCopy
import com.syrok0010.nextgallery.core.media.hasRemoteCopy
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import java.time.LocalDate
import java.time.YearMonth
import org.koin.compose.koinInject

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

@Composable
internal fun MediaSlotTile(
    slot: MediaSlot,
    registerTimelineTile: (mediaId: MediaId, boundsProvider: () -> Rect?) -> () -> Unit,
    onSelect: (MediaItem) -> Unit,
    /** Null where the screen has no selection mode. */
    selection: MediaSelection? = null,
    selectionActive: Boolean = selection?.active == true,
    /** Reads snapshot state, so only tiles whose activity changed recompose. */
    tileActivity: (MediaItem) -> MediaTileActivity? = { null },
    showBadges: Boolean = true,
    trackBounds: Boolean = true,
    imagePurpose: MediaImagePurpose = MediaImagePurpose.TimelineThumbnail,
    labels: MediaTileLabels = rememberMediaTileLabels(),
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val item = slot.mediaItem

    if (item == null) {
        PlaceholderMediaTile(
            cloudCopyDescription = labels.cloudCopy,
            showBadges = showBadges,
        )
    } else {
        // Only the tile whose own state changed recomposes when selection changes; outside
        // selection mode skip per-tile derivedStateOf allocations altogether.
        val selected = if (selectionActive && selection != null) {
            remember(selection, item.mediaId) {
                derivedStateOf { selection.isSelected(item.mediaId) }
            }.value
        } else {
            false
        }
        val activity by remember(tileActivity, item) { derivedStateOf { tileActivity(item) } }
        MediaTile(
            item = item,
            labels = labels,
            requestFactory = requestFactory,
            registerTimelineTile = registerTimelineTile,
            selected = selected,
            selectionActive = selectionActive,
            activity = activity,
            showBadges = showBadges,
            trackBounds = trackBounds,
            imagePurpose = imagePurpose,
            onClick = {
                if (selection?.active == true) {
                    selection.toggle(item.mediaId)
                } else {
                    onSelect(item)
                }
            },
            // Touch reaches the grid's drag selection; this one is for accessibility services.
            onLongPress = selection?.let { { it.select(item.mediaId) } },
        )
    }
}

@Composable
private fun PlaceholderMediaTile(cloudCopyDescription: String, showBadges: Boolean) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .copyAvailabilitySemantics(cloudCopyDescription),
    ) {
        if (showBadges) {
            RemoteCloudIndicator(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp),
            )
        }
    }
}

@Composable
private fun MediaTile(
    item: MediaItem,
    labels: MediaTileLabels,
    requestFactory: MediaImageRequestFactory,
    registerTimelineTile: (mediaId: MediaId, boundsProvider: () -> Rect?) -> () -> Unit,
    selected: Boolean,
    selectionActive: Boolean,
    activity: MediaTileActivity?,
    showBadges: Boolean,
    trackBounds: Boolean,
    imagePurpose: MediaImagePurpose,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
) {
    val boundsModifier = if (trackBounds) {
        val coordinatesHolder = remember(item.mediaId) {
            TimelineTileCoordinates()
        }
        DisposableEffect(item.mediaId, registerTimelineTile) {
            val unregister = registerTimelineTile(item.mediaId, coordinatesHolder::boundsInRoot)
            onDispose(unregister)
        }
        Modifier.onGloballyPositioned { coordinates ->
            coordinatesHolder.coordinates = coordinates
        }
    } else {
        Modifier
    }
    val imageScale = if (selectionActive) {
        animateFloatAsState(
            targetValue = if (selected) SELECTED_TILE_SCALE else 1f,
            label = "tileSelectionScale",
        ).value
    } else {
        1f
    }
    val imageCorner = if (selectionActive) {
        animateDpAsState(
            targetValue = if (selected) SELECTED_TILE_CORNER else 0.dp,
            label = "tileSelectionCorner",
        ).value
    } else {
        0.dp
    }
    val activityDescription = activity?.let { activityDescription(it) }
    val copyDescription = activityDescription ?: labels.copyAvailability(
        hasLocal = item.hasLocalCopy,
        hasRemote = item.hasRemoteCopy,
    )
    val semanticsModifier = if (copyDescription.isNotEmpty() || onLongPress != null) {
        Modifier.semantics {
            if (copyDescription.isNotEmpty()) {
                stateDescription = copyDescription
            }
            if (onLongPress != null) {
                onLongClick {
                    onLongPress()
                    true
                }
            }
        }
    } else {
        Modifier
    }
    val imageModifier = Modifier
        .fillMaxSize()
        .then(
            if (imageScale != 1f || imageCorner > 0.dp) {
                Modifier.graphicsLayer {
                    scaleX = imageScale
                    scaleY = imageScale
                    shape = RoundedCornerShape(imageCorner)
                    clip = imageCorner > 0.dp
                }
            } else {
                Modifier
            },
        ).then(
            if (activity?.operation == MediaTileOperation.Delete) {
                Modifier.alpha(0.55f)
            } else {
                Modifier
            },
        )

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .then(boundsModifier)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(semanticsModifier)
            .clickable(onClick = onClick),
    ) {
        MediaAssetImage(
            item = item,
            purpose = imagePurpose,
            contentDescription = item.displayName,
            modifier = imageModifier,
            contentScale = ContentScale.Crop,
            requestFactory = requestFactory,
        )

        if (activity != null) {
            MediaTileActivityIndicator(
                activity,
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
            )
        } else if (showBadges && (item.hasLocalCopy || item.hasRemoteCopy)) {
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

        if (showBadges && item.isVideo) {
            Text(
                text = labels.videoBadge,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                        shape = MaterialTheme.shapes.extraSmall,
                    ).padding(horizontal = 6.dp, vertical = 3.dp),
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

private fun Modifier.copyAvailabilitySemantics(description: String): Modifier =
    semantics {
        stateDescription = description
    }

private class TimelineTileCoordinates {
    var coordinates: LayoutCoordinates? = null

    fun boundsInRoot(): Rect? =
        coordinates
            ?.takeIf(LayoutCoordinates::isAttached)
            ?.boundsInRoot()
}

private const val SELECTED_TILE_SCALE = 0.86f
private val SELECTED_TILE_CORNER = 10.dp
