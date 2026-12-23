package com.syrok0010.nextgallery.app.ui

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/** Shared presentation for the library chrome and page content. */
@Composable
internal fun LibraryScreenScaffold(
    destination: TopLevelDestination,
    viewerVisible: Boolean = false,
    onRefresh: () -> Unit,
    isSubscreen: Boolean = false,
    title: String? = null,
    scrolled: Boolean = false,
    titleAction: @Composable (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val operations = LocalOperationStatus.current
    val registerRefresh = LocalLibraryRefreshRegistration.current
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
                title = title,
                visible = !scrolled || isSubscreen,
                titleAction = titleAction,
            )
        }
        AnimatedVisibility(
            visible = operations.active,
            enter = expandVertically(tween(220), expandFrom = Alignment.Top) +
                slideInVertically(tween(220)) { -it } +
                fadeIn(tween(180)),
            exit = shrinkVertically(tween(220), shrinkTowards = Alignment.Top) +
                slideOutVertically(tween(200)) { -it } +
                fadeOut(tween(150)),
        ) {
            Box(
                Modifier
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .then(if (viewerVisible) Modifier.clearAndSetSemantics {} else Modifier),
            ) {
                OperationStatusPill(
                    status = operations,
                    visible = !viewerVisible,
                )
            }
        }
        Box(Modifier.weight(1f), content = content)
    }
}
