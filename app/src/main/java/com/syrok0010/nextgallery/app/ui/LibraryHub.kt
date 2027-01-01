package com.syrok0010.nextgallery.app.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R

@Composable
internal fun LibraryHub(
    visible: Boolean,
    onDismiss: () -> Unit,
    onOperations: () -> Unit,
    onFreeSpace: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    logoutEnabled: Boolean,
    operationIndicator: OperationIndicator = OperationIndicator(),
) {
    if (!visible) return
    BackHandler(enabled = true, onBack = onDismiss)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val hasOperationError = operationIndicator.error
    val hasOperationActivity = operationIndicator.active
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.36f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            ),
            shadowElevation = 12.dp,
            modifier = Modifier
                .safeDrawingPadding()
                .align(if (landscape) Alignment.CenterStart else Alignment.BottomCenter)
                .padding(
                    start = if (landscape) LibraryChromeMetrics.HubLandscapeStart else 16.dp,
                    end = 16.dp,
                    bottom = if (landscape) 16.dp else LibraryChromeMetrics.HubBottomOffset,
                ).widthIn(max = if (landscape) 340.dp else 380.dp)
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ).testTag("library_hub"),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HubHeader(hasOperationError, hasOperationActivity, onDismiss)
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HubTile(
                        icon = {
                            Icon(
                                painterResource(R.drawable.ic_transfers),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        badge = when {
                            hasOperationError -> "!"
                            hasOperationActivity -> "•"
                            else -> null
                        },
                        badgeError = hasOperationError,
                        title = stringResource(R.string.operations_title),
                        subtitle = stringResource(
                            if (hasOperationError) {
                                R.string.library_hub_needs_attention
                            } else {
                                R.string.library_hub_queue
                            },
                        ),
                        color = if (hasOperationError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        contentColor = if (hasOperationError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        onClick = onOperations,
                        testTag = "library_hub_transfers",
                    )
                    HubTile(
                        icon = {
                            Icon(
                                painterResource(R.drawable.ic_cleanup),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        title = stringResource(R.string.library_hub_free_space),
                        subtitle = stringResource(R.string.library_hub_free_space_subtitle),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        onClick = onFreeSpace,
                        testTag = "library_hub_free_space",
                    )
                }
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HubTile(
                        icon = {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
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
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        title = stringResource(R.string.action_logout),
                        subtitle = if (logoutEnabled) {
                            stringResource(R.string.library_hub_logout_subtitle)
                        } else {
                            stringResource(R.string.logout_wait_for_operations)
                        },
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.error,
                        onClick = onLogout,
                        enabled = logoutEnabled,
                        testTag = "library_hub_logout",
                    )
                }
            }
        }
    }
}

@Composable
private fun HubHeader(
    hasOperationError: Boolean,
    hasOperationActivity: Boolean,
    onDismiss: () -> Unit,
) {
    Row(
        Modifier.padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(
                    when {
                        hasOperationError -> R.string.library_hub_transfer_error
                        hasOperationActivity -> R.string.library_hub_transfer_active
                        else -> R.string.library_hub_ready
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (hasOperationError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Default.Close, stringResource(R.string.action_back))
        }
    }
}

@Composable
private fun RowScope.HubTile(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    color: Color,
    contentColor: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    badge: String? = null,
    badgeError: Boolean = false,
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
            .alpha(if (enabled) 1f else 0.48f)
            .then(if (testTag == null) Modifier else Modifier.testTag(testTag)),
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon()
                if (badge != null) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .background(
                                if (badgeError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (badgeError) {
                                MaterialTheme.colorScheme.onError
                            } else {
                                MaterialTheme.colorScheme.onPrimary
                            },
                        )
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.78f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
