package com.syrok0010.nextgallery.app.ui

import android.content.res.Configuration
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.time.LocalDate
import org.koin.compose.koinInject

/** Shared presentation for the library chrome and page content. */
@Composable
internal fun LibraryScreenScaffold(
    destination: TopLevelDestination,
    viewerVisible: Boolean = false,
    onRefresh: () -> Unit,
    isSubscreen: Boolean = false,
    title: String? = null,
    scrolled: Boolean = false,
    currentDayId: Int? = null,
    libraryIndex: MediaLibraryIndex = koinInject(),
    content: @Composable BoxScope.() -> Unit,
) {
    val registerRefresh = LocalLibraryRefreshRegistration.current
    val localStatus by libraryIndex.localStatus.collectAsStateWithLifecycle()
    val showLocalStatus = !isSubscreen && localStatus.loading
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val railClearance = if (!isSubscreen && landscape) LibraryChromeMetrics.RailClearance else 0.dp
    DisposableEffect(onRefresh) {
        registerRefresh(onRefresh)
        onDispose { registerRefresh({}) }
    }
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(start = railClearance),
    ) {
        Box(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier) {
            LibraryHeader(
                destination = destination,
                isSubscreen = isSubscreen,
                reindexing = showLocalStatus && !localStatus.initial,
                title = title,
                visible = !scrolled || isSubscreen,
            )
        }
        if (showLocalStatus && localStatus.initial && !scrolled) {
            Box(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier) {
                LocalIndexingBanner(localStatus)
            }
        }
        Box(Modifier.weight(1f)) {
            content()
            if (!isSubscreen) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .then(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = scrolled && (currentDayId != null || showLocalStatus),
                        enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { -it / 2 },
                        exit = fadeOut(tween(120)) + slideOutVertically(tween(150)) { -it / 2 },
                    ) {
                        CompactLibraryContext(currentDayId, localStatus.takeIf { showLocalStatus })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LocalIndexingBanner(status: LocalLibraryStatus) {
    val indexed = status.progress?.indexedCount ?: 0
    val total = status.progress?.totalCount ?: 0
    val progress = if (total > 0) (indexed.toFloat() / total).coerceIn(0f, 1f) else 0f
    val percent = (progress * 100).toInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 6.dp)
            .testTag("local_indexing_banner"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            ),
        ) {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.local_indexing_initial_progress, indexed, total),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (total > 0) {
                        Text(
                            "$percent%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                LinearWavyProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("local_indexing_progress"),
                )
            }
        }
        Text(
            stringResource(R.string.local_indexing_one_time_note),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 18.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CompactLibraryContext(dayId: Int?, status: LocalLibraryStatus?) {
    val date = dayId?.let { LocalDate.ofEpochDay(it.toLong()) }
    val formatter = rememberDateFormatter(
        if (date != null && date.year == LocalDate.now().year) {
            R.string.timeline_scroll_date_current_year_pattern
        } else {
            R.string.timeline_scroll_date_with_year_pattern
        },
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (date != null) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                ),
                shadowElevation = 4.dp,
            ) {
                Text(
                    date.format(formatter),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        } else {
            Spacer(Modifier.width(1.dp))
        }
        if (status != null) {
            val indexed = status.progress?.indexedCount ?: 0
            val total = status.progress?.totalCount ?: 0
            val progress = if (total > 0) (indexed.toFloat() / total).coerceIn(0f, 1f) else 0f
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                ),
                shadowElevation = 4.dp,
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (total > 0) "${(progress * 100).toInt()}%" else "$indexed",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    LinearWavyProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.width(56.dp),
                    )
                }
            }
        }
    }
}
