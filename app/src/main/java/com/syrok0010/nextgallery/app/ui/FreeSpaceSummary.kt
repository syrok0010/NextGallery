package com.syrok0010.nextgallery.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSort

@Composable
internal fun FreeSpaceSummary(
    sizeBytes: Long,
    count: Int,
    sort: FreeSpaceSort,
    onSort: (FreeSpaceSort) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        BoxWithConstraints(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            val compact = maxWidth < 300.dp * LocalDensity.current.fontScale
            val size = sizeBytes.formatBytes()
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.padding(end = 8.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_cloud_done),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            stringResource(R.string.free_space_cloud_copy),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        if (compact) {
                            stringResource(R.string.free_space_summary_compact, size, count)
                        } else {
                            pluralStringResource(R.plurals.free_space_summary, count, size, count)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                FreeSpaceSortMenu(sort, compact, onSort)
            }
        }
    }
}

@Composable
private fun FreeSpaceSortMenu(
    sort: FreeSpaceSort,
    compact: Boolean,
    onSort: (FreeSpaceSort) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.free_space_sort, stringResource(sort.label))
    Box {
        FilledTonalButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { contentDescription = description },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(stringResource(sort.buttonLabel(compact)))
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.padding(start = 4.dp).size(18.dp),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            FreeSpaceSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.label)) },
                    modifier = Modifier.semantics { selected = option == sort },
                    trailingIcon = {
                        if (option == sort) Icon(Icons.Default.Check, contentDescription = null)
                    },
                    onClick = {
                        expanded = false
                        onSort(option)
                    },
                )
            }
        }
    }
}

private val FreeSpaceSort.label: Int
    get() = when (this) {
        FreeSpaceSort.SizeDescending -> R.string.free_space_sort_size
        FreeSpaceSort.DateOldest -> R.string.free_space_sort_oldest
        FreeSpaceSort.DateNewest -> R.string.free_space_sort_newest
    }

private fun FreeSpaceSort.buttonLabel(compact: Boolean): Int =
    when (this) {
        FreeSpaceSort.SizeDescending ->
            if (compact) R.string.free_space_sort_size_compact else R.string.free_space_sort_by_size

        FreeSpaceSort.DateOldest -> if (compact) R.string.free_space_sort_oldest_compact else label

        FreeSpaceSort.DateNewest -> if (compact) R.string.free_space_sort_newest_compact else label
    }
