package com.syrok0010.nextgallery.feature.collection

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.images.MediaAssetImage
import com.syrok0010.nextgallery.feature.images.MediaImagePurpose
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import org.koin.compose.koinInject

@Composable
internal fun BoxScope.SelectionActionBar(
    selectedCount: Int,
    onCancel: () -> Unit,
    actions: List<SelectionAction>,
    onPerform: (SelectionAction) -> Unit,
    selectedItems: List<MediaItem> = emptyList(),
) {
    var expanded by remember { mutableStateOf(false) }
    val visibleActions = actions.filter { it.visibleFor(selectedItems) }
    val expandable = visibleActions.size > MAX_COLLAPSED_SLOTS
    val isExpanded = expandable && expanded
    val enabled = selectedCount > 0
    val cardColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Surface(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .widthIn(max = 460.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = cardColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp)
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (selectedItems.isNotEmpty()) {
                    SelectedPreviewStack(
                        items = selectedItems.take(MAX_PREVIEW_THUMBS),
                        borderColor = cardColor,
                    )
                }
                Text(
                    text = stringResource(R.string.selection_count, selectedCount),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (expandable) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = if (isExpanded) {
                                stringResource(R.string.selection_actions_less)
                            } else {
                                stringResource(R.string.selection_actions_all, visibleActions.size)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                }
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.selection_cancel),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            val singleAction = visibleActions.singleOrNull()
            if (singleAction != null) {
                SingleActionButton(singleAction, enabled) {
                    expanded = false
                    onPerform(singleAction)
                }
                return@Column
            }

            val placement = placeSelectionActions(visibleActions, expanded = isExpanded)
            val slots = buildList {
                placement.buttons.forEach { add(ActionSlot.Item(it)) }
                if (placement.overflow.isNotEmpty()) {
                    add(ActionSlot.More(placement.overflow.size))
                }
            }
            val trailingSpacers = if (slots.size > MAX_COLLAPSED_SLOTS) {
                (MAX_COLLAPSED_SLOTS - slots.size % MAX_COLLAPSED_SLOTS) % MAX_COLLAPSED_SLOTS
            } else {
                0
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                maxItemsInEachRow = MAX_COLLAPSED_SLOTS,
            ) {
                slots.forEach { slot ->
                    when (slot) {
                        is ActionSlot.Item -> ActionTile(
                            icon = slot.action.icon,
                            label = slot.action.label,
                            enabled = enabled,
                            containerColor = when {
                                slot.action.isPrimary -> MaterialTheme.colorScheme.primary

                                slot.action.isDestructive ->
                                    MaterialTheme.colorScheme.errorContainer

                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = when {
                                slot.action.isPrimary -> MaterialTheme.colorScheme.onPrimary

                                slot.action.isDestructive ->
                                    MaterialTheme.colorScheme.onErrorContainer

                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            onClick = {
                                expanded = false
                                onPerform(slot.action)
                            },
                            modifier = Modifier.weight(1f),
                        )

                        is ActionSlot.More -> ActionTile(
                            icon = painterResource(R.drawable.ic_more),
                            label = stringResource(
                                R.string.selection_actions_more,
                                slot.hiddenCount,
                            ),
                            enabled = true,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            onClick = { expanded = true },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                repeat(trailingSpacers) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SelectedPreviewStack(
    items: List<MediaItem>,
    borderColor: Color,
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val thumbSize = 24.dp
    val step = 17.dp
    val totalWidth = thumbSize + step * (items.size - 1)
    Box(modifier = Modifier.size(width = totalWidth, height = thumbSize)) {
        items.forEachIndexed { index, item ->
            val shape = RoundedCornerShape(6.dp)
            Box(
                modifier = Modifier
                    .offset(x = step * index)
                    .size(thumbSize)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.5.dp, borderColor, shape),
            ) {
                MediaAssetImage(
                    item = item,
                    purpose = MediaImagePurpose.TimelineThumbnail,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    requestFactory = requestFactory,
                )
            }
        }
    }
}

@Composable
private fun SingleActionButton(action: SelectionAction, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        colors = if (action.isDestructive && !action.isPrimary) {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        } else {
            ButtonDefaults.buttonColors()
        },
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Icon(action.icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text(action.label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ActionTile(
    icon: Painter,
    label: String,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier.alpha(if (enabled) 1f else 0.45f),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                painter = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private sealed interface ActionSlot {
    data class Item(val action: SelectionAction) : ActionSlot
    data class More(val hiddenCount: Int) : ActionSlot
}

private const val MAX_PREVIEW_THUMBS = 3
