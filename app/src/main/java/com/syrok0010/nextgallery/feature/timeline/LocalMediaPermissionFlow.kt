package com.syrok0010.nextgallery.feature.timeline

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import org.koin.compose.koinInject

@Composable
internal fun LocalMediaPermissionFlow(
    isSignedIn: Boolean,
    permissionCoordinator: LocalMediaPermissionCoordinator = koinInject(),
) {
    val permissionMode by permissionCoordinator.mode.collectAsStateWithLifecycle()
    var showExplanation by rememberSaveable { mutableStateOf(false) }
    var permissionRequestInFlight by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        permissionCoordinator.refresh()
    }

    LifecycleResumeEffect(isSignedIn) {
        if (permissionRequestInFlight) {
            permissionRequestInFlight = false
        } else if (isSignedIn) {
            permissionCoordinator.refresh()
        }
        onPauseOrDispose {}
    }

    LaunchedEffect(isSignedIn, permissionMode) {
        if (!isSignedIn) {
            showExplanation = false
        } else if (
            permissionMode != null &&
            permissionCoordinator.shouldExplainAutomatically()
        ) {
            permissionCoordinator.markAutomaticExplanationShown()
            showExplanation = true
        }
    }

    if (showExplanation) {
        LocalMediaPermissionExplanationDialog(
            onDismiss = { showExplanation = false },
            onRequestPermission = {
                showExplanation = false
                permissionRequestInFlight = true
                permissionLauncher.launch(permissionCoordinator.requestedPermissions())
            },
        )
    }
}
