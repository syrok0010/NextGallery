package com.syrok0010.nextgallery.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.content.res.Configuration
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.feature.collection.MediaTileOperation
import com.syrok0010.nextgallery.router.AppNavigator
import com.syrok0010.nextgallery.router.NextGalleryRoute
import org.koin.compose.koinInject

@Composable
internal fun LibraryHeader(
    destination: TopLevelDestination,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    isSubscreen: Boolean = false,
    navigator: AppNavigator = koinInject(),
    title: String? = null,
    statusActive: Boolean = false,
    logoutEnabled: Boolean = true,
    reindexing: Boolean = false,
    visible: Boolean = true,
    /** Kept for the old isolated header contract. The app uses the floating hub instead. */
    showLegacyMenu: Boolean = true,
    status: @Composable () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(160)),
        exit = fadeOut(tween(160)),
        modifier = Modifier.animateContentSize(),
    ) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (isSubscreen) {
                    IconButton(onClick = navigator::back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                } else if (showLegacyMenu) {
                    AppLogo()
                } else {
                    Spacer(Modifier.width(4.dp))
                }
                Crossfade(
                    targetState = statusActive,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    label = "header_status",
                ) { active ->
                    when {
                        active -> status()
                        !isSubscreen && showLegacyMenu -> Text(
                            stringResource(R.string.app_name),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                if (showLegacyMenu) {
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Default.MoreVert, stringResource(R.string.library_menu))
                        }
                        DropdownMenu(
                            expanded = menu,
                            onDismissRequest = { menu = false },
                            shape = RoundedCornerShape(16.dp),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Refresh, null) },
                                text = { Text(stringResource(R.string.action_refresh)) },
                                onClick = { menu = false; onRefresh() },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(painterResource(R.drawable.ic_transfers), null) },
                                text = { Text(stringResource(R.string.transfers_title)) },
                                onClick = {
                                    menu = false
                                    navigator.open(NextGalleryRoute.Transfers)
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, null) },
                                text = {
                                    Column {
                                        Text(stringResource(R.string.action_logout))
                                        if (!logoutEnabled) {
                                            Text(
                                                stringResource(R.string.logout_wait_for_operations),
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                    }
                                },
                                enabled = logoutEnabled,
                                onClick = { menu = false; onLogout() },
                            )
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title ?: stringResource(destination.titleRes),
                    style = MaterialTheme.typography.headlineLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (reindexing) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(start = 12.dp).size(16.dp).testTag("local_indexing_spinner"),
                        strokeWidth = 2.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppLogo() {
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(30.dp).clip(CircleShape)) {
            Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize())
        }
    }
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
    operations: OperationStatus? = null,
) {
    val transferEntries = operations?.entries().orEmpty().filter {
        it.operation == MediaTileOperation.Upload || it.operation == MediaTileOperation.Download
    }
    val hasTransfer = transferEntries.any { it.running }
    val hasError = transferEntries.any { it.failed }
    val progress = transferEntries.firstNotNullOfOrNull { it.progress } ?: 0f
    Box(modifier.testTag("library_island")) {
        if (isLandscape) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                shadowElevation = 12.dp,
                tonalElevation = 4.dp,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .97f),
            ) {
            Column(
                Modifier.padding(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IslandTabs(page, onPage, vertical = true)
                IslandSeparator()
                TransferOrb(hasTransfer, hasError, progress, onTransfers)
                HubButton(hubOpen, onHub)
            }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    shadowElevation = 12.dp,
                    tonalElevation = 4.dp,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .97f),
                    modifier = Modifier.testTag("library_nav_island"),
                ) {
                    IslandTabs(page, onPage, vertical = false)
                }
                Surface(
                    shape = CircleShape,
                    shadowElevation = 12.dp,
                    tonalElevation = 4.dp,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .97f),
                    modifier = Modifier.testTag("library_action_capsule"),
                ) {
                    Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        AnimatedVisibility(visible = hasTransfer || hasError) {
                            TransferOrb(hasTransfer, hasError, progress, onTransfers)
                        }
                        HubButton(hubOpen, onHub)
                    }
                }
            }
        }
    }
}

@Composable
private fun IslandTabs(page: NextGalleryRoute, onPage: (TopLevelDestination) -> Unit, vertical: Boolean) {
    if (vertical) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            TopLevelDestination.entries.forEach { item -> IslandTab(item, page, onPage, true) }
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            TopLevelDestination.entries.forEach { item -> IslandTab(item, page, onPage, false) }
        }
    }
}

@Composable
private fun IslandTab(
    item: TopLevelDestination,
    page: NextGalleryRoute,
    onPage: (TopLevelDestination) -> Unit,
    vertical: Boolean,
) {
    val selected = page == item.route
    Surface(
        onClick = { onPage(item) },
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("library_page:${item}").semantics { this.selected = selected },
    ) {
        if (vertical) {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(painterResource(item.iconRes), null, Modifier.size(20.dp))
                Text(stringResource(item.titleRes), style = MaterialTheme.typography.labelSmall)
            }
        } else {
            Column(
                Modifier.height(46.dp).widthIn(min = 68.dp).padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    painterResource(item.iconRes),
                    null,
                    Modifier.size(20.dp).testTag("library_page_icon:${item}"),
                )
                Text(stringResource(item.titleRes), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun IslandSeparator() {
    Box(Modifier.size(width = 28.dp, height = 1.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

@Composable
private fun TransferOrb(active: Boolean, error: Boolean, progress: Float, onClick: () -> Unit) {
    if (!active && !error) return
    val color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { if (error) 1f else progress.coerceIn(0f, 1f) },
            modifier = Modifier.size(34.dp),
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeWidth = 2.dp,
        )
        IconButton(onClick = onClick, modifier = Modifier.size(34.dp)) {
            Icon(painterResource(R.drawable.ic_transfers), stringResource(R.string.transfers_title), Modifier.size(19.dp))
        }
        if (error) {
            Box(
                Modifier.size(7.dp).align(Alignment.TopEnd).background(MaterialTheme.colorScheme.error, CircleShape),
            )
        }
    }
}

@Composable
private fun HubButton(open: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(46.dp).testTag("library_hub_button")) {
        if (open) {
            Icon(Icons.Default.Close, stringResource(R.string.library_hub))
        } else {
            Icon(painterResource(R.drawable.ic_hub), stringResource(R.string.library_hub))
        }
    }
}

@Composable
internal fun LibraryHub(
    visible: Boolean,
    onDismiss: () -> Unit,
    onTransfers: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    logoutEnabled: Boolean,
    hasTransferError: Boolean = false,
    hasTransferActivity: Boolean = false,
) {
    if (!visible) return
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = .32f))
            .clickable(onClick = onDismiss),
    ) {
        Surface(
            onClick = {},
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 8.dp,
            shadowElevation = 12.dp,
            modifier = Modifier
                .align(if (landscape) Alignment.CenterStart else Alignment.BottomCenter)
                .padding(
                    start = if (landscape) 78.dp else 12.dp,
                    end = if (landscape) 0.dp else 12.dp,
                    bottom = if (landscape) 18.dp else 82.dp,
                )
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                .testTag("library_hub"),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(
                                if (hasTransferError) R.string.library_hub_transfer_error
                                else if (hasTransferActivity) R.string.library_hub_transfer_active
                                else R.string.library_hub_ready,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.action_back)) }
                }
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HubTile(
                        icon = {
                            Icon(
                                painterResource(R.drawable.ic_transfers),
                                stringResource(R.string.transfers_title),
                                Modifier.size(20.dp),
                            )
                        },
                        title = stringResource(R.string.transfers_title),
                        subtitle = stringResource(
                            if (hasTransferError) R.string.library_hub_needs_attention else R.string.library_hub_queue,
                        ),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = onTransfers,
                        testTag = "library_hub_transfers",
                    )
                    HubTile(
                        icon = {
                            Icon(
                                painterResource(R.drawable.ic_cleanup),
                                stringResource(R.string.library_hub_free_space),
                                Modifier.size(20.dp),
                            )
                        },
                        title = stringResource(R.string.library_hub_free_space),
                        subtitle = stringResource(R.string.library_hub_free_space_subtitle),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        onClick = {},
                        enabled = false,
                        testTag = "library_hub_free_space",
                    )
                }
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HubTile(
                        icon = {
                            Icon(Icons.Default.Refresh, stringResource(R.string.action_refresh), Modifier.size(20.dp))
                        },
                        title = stringResource(R.string.action_refresh),
                        subtitle = stringResource(R.string.library_hub_refresh_subtitle),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        onClick = onRefresh,
                    )
                    HubTile(
                        icon = {
                            Icon(
                                Icons.AutoMirrored.Filled.ExitToApp,
                                stringResource(R.string.action_logout),
                                Modifier.size(20.dp),
                            )
                        },
                        title = stringResource(R.string.action_logout),
                        subtitle = if (logoutEnabled) stringResource(R.string.library_hub_logout_subtitle)
                        else stringResource(R.string.logout_wait_for_operations),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.error,
                        onClick = onLogout,
                        enabled = logoutEnabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun RowScope.HubTile(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    color: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    testTag: String? = null,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = color,
        contentColor = contentColor,
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .then(if (testTag == null) Modifier else Modifier.testTag(testTag)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            icon()
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
