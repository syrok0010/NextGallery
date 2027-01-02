package com.syrok0010.nextgallery.app.ui

import android.app.Activity
import android.content.ContextWrapper
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.library.MediaLibraryCoordinator
import com.syrok0010.nextgallery.core.session.SessionUiState
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.di.AuthenticatedGraph
import com.syrok0010.nextgallery.feature.auth.LoginScreen
import com.syrok0010.nextgallery.feature.images.LocalThumbnailPrewarmer
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.ProvideCanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.timeline.LocalMediaPermissionFlow
import com.syrok0010.nextgallery.feature.upload.LogoutRefusal
import com.syrok0010.nextgallery.router.AppNavigator
import com.syrok0010.nextgallery.router.NextGalleryRoute
import com.syrok0010.nextgallery.router.applyNavigationCommand
import com.syrok0010.nextgallery.router.normalizedBackStack
import com.syrok0010.nextgallery.router.topLevelRouteFromContentKey
import kotlinx.coroutines.flow.map
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.compose.scope.UnboundKoinScope
import org.koin.core.annotation.KoinDelicateAPI
import org.koin.core.annotation.KoinExperimentalAPI

internal fun transitionDirection(
    from: NextGalleryRoute?,
    to: NextGalleryRoute?,
): AnimatedContentTransitionScope.SlideDirection? {
    val fromPosition = TopLevelDestination.entries.firstOrNull { it.route == from }?.position
    val toPosition = TopLevelDestination.entries.firstOrNull { it.route == to }?.position
    return when {
        fromPosition == null || toPosition == null -> null
        toPosition > fromPosition -> AnimatedContentTransitionScope.SlideDirection.Left
        toPosition < fromPosition -> AnimatedContentTransitionScope.SlideDirection.Right
        else -> null
    }
}

private fun AnimatedContentTransitionScope<*>.horizontalTransition(
    direction: AnimatedContentTransitionScope.SlideDirection?,
) = direction?.let {
    slideIntoContainer(it, tween(300)) togetherWith slideOutOfContainer(it, tween(300))
} ?: (fadeIn(tween(200)) togetherWith fadeOut(tween(200)))

/**
 * A screen opened over a tab slides in from the end and leaves the same way. During the back
 * gesture it follows the finger and uncovers the tab.
 */
private val subscreenTransitions =
    NavDisplay.transitionSpec {
        horizontalTransition(AnimatedContentTransitionScope.SlideDirection.Left)
    } +
        NavDisplay.popTransitionSpec {
            horizontalTransition(AnimatedContentTransitionScope.SlideDirection.Right)
        } +
        NavDisplay.predictivePopTransitionSpec {
            horizontalTransition(AnimatedContentTransitionScope.SlideDirection.Right)
        }

internal val LocalLibraryRefreshRegistration = staticCompositionLocalOf<(() -> Unit) -> Unit> { {} }

@OptIn(KoinExperimentalAPI::class, KoinDelicateAPI::class)
@Composable
internal fun NextGalleryApp(
    sessionViewModel: SessionViewModel = koinViewModel(),
    graph: AuthenticatedGraph = koinInject(),
    navigator: AppNavigator = koinInject(),
) {
    val session by sessionViewModel.session.collectAsStateWithLifecycle()
    val logoutRefusal by sessionViewModel.logoutRefusal.collectAsStateWithLifecycle()
    logoutRefusal?.let { refusal ->
        AlertDialog(
            onDismissRequest = { sessionViewModel.logoutRefusal.value = null },
            text = {
                Text(
                    stringResource(
                        when (refusal) {
                            LogoutRefusal.UnfinishedWork -> R.string.uploads_logout_blocked
                            LogoutRefusal.Failed -> R.string.logout_failed
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { sessionViewModel.logoutRefusal.value = null }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
    val signedIn = session is SessionUiState.SignedIn
    val darkTheme = isSystemInDarkTheme()
    NextGalleryTheme(darkTheme = darkTheme, dynamicColor = true) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                Crossfade(
                    targetState = signedIn,
                    animationSpec = tween(200),
                    label = "sessionBoundary",
                ) { isSignedIn ->
                    if (!isSignedIn) {
                        LoginScreen()
                    } else {
                        val authenticatedScope = graph.requireScope()
                        LaunchedEffect(authenticatedScope) { graph.ensureLibraryStarted() }
                        UnboundKoinScope(authenticatedScope) {
                            AuthenticatedApp(
                                navigator = navigator,
                                darkTheme = darkTheme,
                                onLogout = sessionViewModel::logout,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthenticatedApp(navigator: AppNavigator, darkTheme: Boolean, onLogout: () -> Unit) {
    val context = LocalContext.current
    val backStack = rememberNavBackStack(NextGalleryRoute.Photos)
    val routes = normalizedBackStack(backStack.toList())
    val page = routes.last()
    var viewerVisible by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var hubOpen by remember { mutableStateOf(false) }
    var refreshAction by remember { mutableStateOf<() -> Unit>({}) }
    val operations = rememberOperationStatus()
    val transferStatus = operations.transferSummary()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val showDock = !selectionMode &&
        page !is NextGalleryRoute.Album &&
        page != NextGalleryRoute.Transfers &&
        page != NextGalleryRoute.FreeSpace
    LaunchedEffect(showDock, viewerVisible) {
        if (!showDock || viewerVisible) hubOpen = false
    }
    val screenStates = rememberSaveableStateHolder()
    LaunchedEffect(routes) {
        if (backStack.toList() != routes) {
            backStack.clear()
            backStack.addAll(routes)
        }
    }
    // UI and external links share the same retained command queue.
    val navigationLifecycle = LocalLifecycleOwner.current.lifecycle
    val prewarmer = koinInject<LocalThumbnailPrewarmer>()
    val libraryIndex = koinInject<MediaLibraryIndex>()
    LaunchedEffect(prewarmer, libraryIndex, navigationLifecycle) {
        navigationLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            prewarmer.run(
                items = libraryIndex.localItems,
                paused = libraryIndex.localStatus.map { it.loading },
            )
        }
    }
    LaunchedEffect(navigator, navigationLifecycle) {
        navigationLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            navigator.commands.collect { pending ->
                pending.firstOrNull()?.let { next ->
                    navigator.consume(next.id) { command ->
                        val target = applyNavigationCommand(
                            backStack.toList().filterIsInstance<NextGalleryRoute>(),
                            command,
                        )
                        if (backStack.toList() != target) {
                            backStack.clear()
                            backStack.addAll(target)
                        }
                    }
                }
            }
        }
    }
    LibrarySystemBars(darkTheme)
    LocalMediaPermissionFlow(isSignedIn = true)
    ProvideCanonicalMediaLibrary {
        CompositionLocalProvider(
            LocalLibraryRefreshRegistration provides { action -> refreshAction = action },
            LocalOperationStatus provides operations,
        ) {
        Box(Modifier.fillMaxSize()) {
            NavDisplay(
                backStack = routes,
                onBack = navigator::back,
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                transitionSpec = {
                    horizontalTransition(
                        transitionDirection(
                            topLevelRouteFromContentKey(initialState.entries.last().contentKey),
                            topLevelRouteFromContentKey(targetState.entries.last().contentKey),
                        ),
                    )
                },
                popTransitionSpec = {
                    horizontalTransition(
                        transitionDirection(
                            topLevelRouteFromContentKey(initialState.entries.last().contentKey),
                            topLevelRouteFromContentKey(targetState.entries.last().contentKey),
                        ),
                    )
                },
                predictivePopTransitionSpec = {
                    horizontalTransition(
                        transitionDirection(
                            topLevelRouteFromContentKey(initialState.entries.last().contentKey),
                            topLevelRouteFromContentKey(targetState.entries.last().contentKey),
                        ),
                    )
                },
                entryProvider = entryProvider {
                    entry<NextGalleryRoute.Transfers>(
                        clazzContentKey = { it.navContentKey() },
                        metadata = subscreenTransitions,
                    ) {
                        TransfersScreen()
                    }
                    entry<NextGalleryRoute.FreeSpace>(
                        clazzContentKey = { it.navContentKey() },
                        metadata = subscreenTransitions,
                    ) {
                        FreeSpaceScreen(
                            onRefresh = koinInject<MediaLibraryCoordinator>()::refreshLocal,
                        )
                    }
                    entry<NextGalleryRoute.Photos>(
                        clazzContentKey = { it.navContentKey() },
                    ) {
                        screenStates.SaveableStateProvider("photos") {
                            PhotosScreen(
                                onViewerVisibilityChanged = { viewerVisible = it },
                                onSelectionModeChanged = { selectionMode = it },
                            )
                        }
                    }
                    entry<NextGalleryRoute.Album>(
                        clazzContentKey = { it.navContentKey() },
                        metadata = subscreenTransitions,
                    ) { album ->
                        AlbumScreen(album)
                    }
                    entry<NextGalleryRoute.Albums>(
                        clazzContentKey = { it.navContentKey() },
                    ) {
                        screenStates.SaveableStateProvider("albums") {
                            AlbumsScreen()
                        }
                    }
                },
            )
            LibraryHub(
                visible = hubOpen && showDock && !viewerVisible,
                onDismiss = { hubOpen = false },
                onTransfers = {
                    hubOpen = false
                    navigator.open(NextGalleryRoute.Transfers)
                },
                onFreeSpace = {
                    hubOpen = false
                    navigator.open(NextGalleryRoute.FreeSpace)
                },
                onRefresh = {
                    refreshAction()
                    hubOpen = false
                },
                onLogout = {
                    hubOpen = false
                    if (!operations.tryLogout(onLogout)) {
                        Toast
                            .makeText(
                                context,
                                R.string.logout_wait_for_operations,
                                Toast.LENGTH_SHORT,
                            ).show()
                    }
                },
                logoutEnabled = !operations.running,
                transferStatus = transferStatus,
            )
            if (showDock) {
                // Keep the dock above the hub scrim so the close toggle stays crisp and connected.
                AnimatedVisibility(
                    visible = !viewerVisible,
                    enter = slideInVertically(
                        tween(IslandMoveMillis),
                    ) { it } +
                        fadeIn(tween(IslandMoveMillis)),
                    exit = slideOutVertically(
                        tween(IslandMoveMillis),
                    ) { it } +
                        fadeOut(tween(IslandMoveMillis)),
                    modifier = Modifier
                        .align(if (landscape) Alignment.CenterStart else Alignment.BottomCenter)
                        .safeDrawingPadding()
                        .padding(
                            start = if (landscape) LibraryChromeMetrics.RailStartMargin else 0.dp,
                            bottom = if (landscape) 0.dp else LibraryChromeMetrics.DockBottomMargin,
                        ),
                ) {
                    LibraryIsland(
                        page = page,
                        onPage = { destination ->
                            hubOpen = false
                            navigator.select(destination.route)
                        },
                        isLandscape = landscape,
                        hubOpen = hubOpen,
                        onHub = { hubOpen = !hubOpen },
                    )
                }
                }
            }
        }
    }
}

@Composable
private fun LibrarySystemBars(darkTheme: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, darkTheme) {
        val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>()
            .firstOrNull()
        val controller = activity?.let { WindowCompat.getInsetsController(it.window, view) }
        val oldStatus = controller?.isAppearanceLightStatusBars
        val oldNavigation = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = !darkTheme
        controller?.isAppearanceLightNavigationBars = !darkTheme
        onDispose {
            oldStatus?.let { controller.isAppearanceLightStatusBars = it }
            oldNavigation?.let { controller.isAppearanceLightNavigationBars = it }
        }
    }
}

/** About as long as the viewer takes to open. */
private const val IslandMoveMillis = 220
