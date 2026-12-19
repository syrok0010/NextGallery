package com.syrok0010.nextgallery.app.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
    operations: OperationStatus = currentOperationStatus(),
    content: @Composable BoxScope.() -> Unit,
) {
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
            )
        }
        if (operations.active) {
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
