package com.syrok0010.nextgallery.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.feature.collection.MediaTileOperation
import com.syrok0010.nextgallery.router.NextGalleryRoute

/** Shared geometry for the floating dock, landscape rail, hub sheet, and content clearance. */
internal object LibraryChromeMetrics {
    val DockOuterPadding = 4.dp
    val DockItemHeight = 48.dp
    val DockHeight = DockItemHeight + DockOuterPadding * 2
    val DockBottomMargin = 16.dp
    val HubBottomOffset = DockBottomMargin + DockHeight + 12.dp
    val RailStartMargin = 12.dp
    val RailItemWidth = 68.dp
    val RailWidth = RailItemWidth + DockOuterPadding * 2
    val RailClearance = RailStartMargin + RailWidth + 8.dp
    val HubLandscapeStart = RailStartMargin + RailWidth + 12.dp
}

/** Upload/download status summarized once for the floating dock and hub sheet. */
internal data class TransferDockStatus(
    val active: Boolean = false,
    val error: Boolean = false,
    /** 0..1 while running with known progress; null for indeterminate or idle. */
    val progress: Float? = null,
)

@Composable
internal fun OperationStatus.rememberTransferDockStatus(): TransferDockStatus {
    val transfers = entries().filter {
        it.operation == MediaTileOperation.Upload || it.operation == MediaTileOperation.Download
    }
    val running = transfers.filter { it.running }
    return TransferDockStatus(
        active = running.isNotEmpty(),
        error = transfers.any { it.failed },
        progress = running.firstNotNullOfOrNull { it.progress },
    )
}

@Composable
internal fun LibraryIsland(
    page: NextGalleryRoute,
    onPage: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
    isLandscape: Boolean = false,
    hubOpen: Boolean = false,
    onHub: () -> Unit = {},
    onTransfers: () -> Unit = {},
    transferStatus: TransferDockStatus = TransferDockStatus(),
) {
    val showTransfer = transferStatus.active || transferStatus.error
    Box(modifier.testTag("library_island")) {
        if (isLandscape) {
            DockSurface(modifier = Modifier.testTag("library_nav_rail")) {
                Column(
                    Modifier.padding(LibraryChromeMetrics.DockOuterPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TopLevelDestination.entries.forEach { item ->
                        IslandTab(item, page, onPage, vertical = true)
                    }
                    IslandSeparator()
                    AnimatedVisibility(
                        visible = showTransfer,
                        enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(140)),
                    ) {
                        TransferOrb(transferStatus, onTransfers)
                    }
                    HubButton(hubOpen, onHub)
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DockSurface(modifier = Modifier.testTag("library_nav_island")) {
                    Row(
                        Modifier.padding(LibraryChromeMetrics.DockOuterPadding),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TopLevelDestination.entries.forEach { item ->
                            IslandTab(item, page, onPage, vertical = false)
                        }
                    }
                }
                DockSurface(modifier = Modifier.testTag("library_action_capsule")) {
                    Row(
                        Modifier.padding(LibraryChromeMetrics.DockOuterPadding),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AnimatedVisibility(
                            visible = showTransfer,
                            enter = fadeIn(tween(180)) + expandHorizontally(tween(180)),
                            exit = fadeOut(tween(140)) + shrinkHorizontally(tween(140)),
                        ) {
                            TransferOrb(transferStatus, onTransfers)
                        }
                        HubButton(hubOpen, onHub)
                    }
                }
            }
        }
    }
}

@Composable
private fun DockSurface(
    modifier: Modifier = Modifier,
    shadowElevation: Dp = 8.dp,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = CircleShape,
        shadowElevation = shadowElevation,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = modifier,
        content = content,
    )
}

@Composable
private fun IslandTab(
    item: TopLevelDestination,
    page: NextGalleryRoute,
    onPage: (TopLevelDestination) -> Unit,
    vertical: Boolean,
) {
    val selected = page == item.route
    val sizeModifier = if (vertical) {
        Modifier
            .width(LibraryChromeMetrics.RailItemWidth)
            .height(LibraryChromeMetrics.DockItemHeight)
    } else {
        Modifier
            .height(LibraryChromeMetrics.DockItemHeight)
            .widthIn(min = 76.dp)
    }
    Surface(
        onClick = { onPage(item) },
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = sizeModifier
            .testTag("library_page:$item")
            .semantics { this.selected = selected },
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = if (vertical) 4.dp else 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Icon(
                painterResource(item.iconRes),
                null,
                Modifier
                    .size(20.dp)
                    .testTag("library_page_icon:$item"),
            )
            Text(
                stringResource(item.titleRes),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun IslandSeparator() {
    Box(
        Modifier
            .size(width = 28.dp, height = 1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

@Composable
private fun TransferOrb(status: TransferDockStatus, onClick: () -> Unit) {
    val isError = status.error
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    val ringColor = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.primary
    }
    Box(
        Modifier.size(LibraryChromeMetrics.DockItemHeight),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
            modifier = Modifier
                .size(LibraryChromeMetrics.DockItemHeight)
                .testTag("library_transfer_orb"),
        ) {
            Box(contentAlignment = Alignment.Center) {
                when {
                    isError -> CircularProgressIndicator(
                        progress = { 1f },
                        modifier = Modifier.size(40.dp),
                        color = ringColor,
                        trackColor = Color.Transparent,
                        strokeWidth = 2.dp,
                        gapSize = 0.dp,
                    )

                    status.progress != null -> CircularProgressIndicator(
                        progress = { status.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.size(40.dp),
                        color = ringColor,
                        trackColor = contentColor.copy(alpha = 0.2f),
                        strokeWidth = 2.5.dp,
                        gapSize = 0.dp,
                    )

                    else -> CircularProgressIndicator(
                        modifier = Modifier.size(40.dp),
                        color = ringColor,
                        trackColor = contentColor.copy(alpha = 0.2f),
                        strokeWidth = 2.5.dp,
                    )
                }
                Icon(
                    painterResource(R.drawable.ic_transfers),
                    stringResource(R.string.transfers_title),
                    Modifier.size(19.dp),
                )
            }
        }
        if (isError) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(9.dp)
                    .background(MaterialTheme.colorScheme.error, CircleShape)
                    .border(1.5.dp, containerColor, CircleShape),
            )
        }
    }
}

@Composable
private fun HubButton(open: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (open) MaterialTheme.colorScheme.primary else Color.Transparent,
        contentColor = if (open) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        modifier = Modifier
            .size(LibraryChromeMetrics.DockItemHeight)
            .testTag("library_hub_button"),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (open) {
                Icon(
                    Icons.Default.Close,
                    stringResource(R.string.library_hub),
                    Modifier.size(22.dp),
                )
            } else {
                Icon(
                    painterResource(R.drawable.ic_hub),
                    stringResource(R.string.library_hub),
                    Modifier.size(22.dp),
                )
            }
        }
    }
}
