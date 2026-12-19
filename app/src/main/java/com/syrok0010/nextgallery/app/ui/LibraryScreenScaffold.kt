package com.syrok0010.nextgallery.app.ui

import android.widget.Toast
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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.platform.LocalContext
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
    operations: OperationStatus = rememberOperationStatus(),
    content: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current
    val logout = LocalSessionLogout.current
    val registerRefresh = LocalLibraryRefreshRegistration.current
    val localStatus by libraryIndex.localStatus.collectAsStateWithLifecycle()
    val showLocalStatus = !isSubscreen && localStatus.loading
    DisposableEffect(onRefresh) {
        registerRefresh(onRefresh)
        onDispose { registerRefresh({}) }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Box(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier) {
            LibraryHeader(
                destination = destination,
                isSubscreen = isSubscreen,
                onRefresh = onRefresh,
                onLogout = {
                    if (!operations.tryLogout(logout)) {
                        Toast
                            .makeText(
                                context,
                                R.string.logout_wait_for_operations,
                                Toast.LENGTH_SHORT,
                            ).show()
                    }
                },
                logoutEnabled = !operations.running,
                reindexing = showLocalStatus && !localStatus.initial,
                title = title,
                visible = !scrolled || isSubscreen,
                showLegacyMenu = false,
            )
        }
        if (showLocalStatus && localStatus.initial && !scrolled) {
            Box(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier) {
                LocalIndexingBanner(localStatus)
            }
        }
        if (!isSubscreen && scrolled && (currentDayId != null || showLocalStatus)) {
            Box(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier) {
                CompactLibraryContext(currentDayId, localStatus.takeIf { showLocalStatus })
            }
        }
        Box(Modifier.weight(1f), content = content)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LocalIndexingBanner(status: LocalLibraryStatus) {
    val indexed = status.progress?.indexedCount ?: 0
    val total = status.progress?.totalCount ?: 0
    val progress = if (total > 0) (indexed.toFloat() / total).coerceIn(0f, 1f) else 0f
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 6.dp)
            .testTag("local_indexing_banner"),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 1.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.local_indexing_initial_progress, indexed, total),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LinearWavyProgressIndicator(
                progress = { progress },
                modifier = Modifier.weight(1f).testTag("local_indexing_progress"),
            )
            Text(
                stringResource(R.string.local_indexing_one_time_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (date != null) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(
                    date.format(formatter),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        } else {
            Spacer(Modifier.width(1.dp))
        }
        if (status != null) {
            val indexed = status.progress?.indexedCount ?: 0
            val total = status.progress?.totalCount ?: 0
            val progress = if (total > 0) (indexed.toFloat() / total).coerceIn(0f, 1f) else 0f
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(
                    Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text(
                        stringResource(R.string.local_indexing_initial_progress, indexed, total),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    LinearWavyProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(width = 54.dp, height = 4.dp),
                    )
                }
            }
        }
    }
}
