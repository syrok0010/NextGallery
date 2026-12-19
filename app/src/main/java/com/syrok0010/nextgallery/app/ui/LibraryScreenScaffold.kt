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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.rememberDateFormatter
import java.time.LocalDate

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
    operations: OperationStatus = rememberOperationStatus(),
    content: @Composable BoxScope.() -> Unit,
) {
    val registerRefresh = LocalLibraryRefreshRegistration.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val railClearance = if (!isSubscreen && landscape) LibraryChromeMetrics.RailClearance else 0.dp
    DisposableEffect(onRefresh) {
        registerRefresh(onRefresh)
        onDispose { registerRefresh({}) }
    }
    val hideTopPill = !isSubscreen && scrolled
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
                title = title,
                visible = !scrolled || isSubscreen,
            )
        }
        if (operations.active && !hideTopPill) {
            Box(
                Modifier
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .then(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier),
            ) {
                OperationStatusPill(
                    status = operations,
                    visible = !viewerVisible,
                    fillWidth = true,
                    showWavyProgress = true,
                    showSingleDetails = true,
                )
            }
        }
        Box(Modifier.weight(1f)) {
            content()
            if (!isSubscreen) {
                val showFloatingContext = scrolled && (currentDayId != null || operations.active)
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .then(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showFloatingContext,
                        enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { -it / 2 },
                        exit = fadeOut(tween(120)) + slideOutVertically(tween(150)) { -it / 2 },
                    ) {
                        CompactLibraryContext(
                            dayId = currentDayId,
                            operations = operations.takeIf { it.active },
                            viewerVisible = viewerVisible,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactLibraryContext(
    dayId: Int?,
    operations: OperationStatus?,
    viewerVisible: Boolean,
) {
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
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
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
        }
        Spacer(Modifier.weight(1f))
        if (operations != null) {
            OperationStatusPill(
                status = operations,
                visible = !viewerVisible,
                modifier = Modifier.weight(1f, fill = false),
                fillWidth = false,
                elevated = true,
            )
        }
    }
}
