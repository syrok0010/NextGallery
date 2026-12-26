package com.syrok0010.nextgallery.feature.viewer

import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.Lifecycle
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.core.session.SessionUiState
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.seed
import com.syrok0010.nextgallery.feature.viewer.playback.VideoPlayerFactory
import com.syrok0010.nextgallery.feature.viewer.playback.newVodClientId
import java.io.File
import kotlinx.coroutines.flow.toList
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.compose.KoinIsolatedContext
import org.koin.compose.koinInject
import org.koin.dsl.koinApplication
import org.koin.dsl.module

class VideoPlaybackIntegrationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val inserted = mutableListOf<Uri>()
    private var credentials = AccountCredentials("http://127.0.0.1:9", "fixture", "password", "fixture")
    private val videoKoin by lazy { koinApplication {
        modules(module {
            single { ViewerDetailsLoader { ViewerMediaDetails() } }
            single { MediaLibraryStore() }
            single<MediaLibraryIndex> { get<MediaLibraryStore>() }
            single { VideoPlayerFactory(NextcloudTransport(kotlinx.serialization.json.Json), credentials) }
            single { VideoFramesFactory(rule.activity, get()) }
            single { MediaImageRequestFactory(rule.activity, credentials) }
            single<coil3.ImageLoader> { SingletonImageLoader.get(rule.activity) }
        })
    } }
    private fun setContent(content: @Composable () -> Unit) {
        rule.setContent { KoinIsolatedContext(videoKoin, content = content) }
    }

    @After fun removeSamples() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        rule.runOnUiThread { rule.activity.setContentView(android.widget.FrameLayout(rule.activity)) }
        videoKoin.close()
        inserted.forEach { resolver.delete(it, null, null) }
    }

    @Test fun localMp4RequiresPlaySupportsControlsAndPausesInBackground() {
        val item = sample()
        lateinit var player: ExoPlayer
        setContent {
            MaterialTheme {
                TestPlaybackSurface(
                    item = item,
                    modifier = Modifier.fillMaxSize(),
                    onToggleChrome = {},
                    createPlayer = { ExoPlayer.Builder(it).build().also { created -> player = created } },
                )
            }
        }
        rule.runOnIdle {
            assertFalse(player.playWhenReady)
            assertEquals(0L, player.currentPosition)
        }
        screenshot("poster")
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying && player.currentPosition > 300L }
        rule.runOnIdle { assertTrue(player.duration in 11_900L..12_100L) }
        screenshot("playing")
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { !player.playWhenReady }
        rule.onNodeWithTag(VideoPlaybackSeekTestTag).performTouchInput {
            swipe(Offset(width * 0.2f, centerY), Offset(width * 0.5f, centerY), durationMillis = 500)
        }
        // Drag coordinates include the slider touch slop; verify the gesture separately
        // from the precise seek contract, which uses the accessibility progress action.
        waitForPlayer { player.currentPosition in 5_000L..7_000L }
        screenshot("after-seek")
        rule.onNodeWithTag(VideoPlaybackSeekTestTag).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        waitForPlayer { player.currentPosition in 5_800L..6_200L }
        rule.runOnIdle { assertEquals("Seek to half duration", 6_000.0, player.currentPosition.toDouble(), 200.0) }
        rule.onNodeWithTag(VideoPlaybackMuteTestTag).performClick()
        rule.runOnIdle { assertEquals(0f, player.volume) }
        rule.onNodeWithTag(VideoPlaybackMuteTestTag).performClick()
        rule.runOnIdle { assertEquals(1f, player.volume) }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying }
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        waitForPlayer { !player.playWhenReady }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitForPlayer { !player.isPlaying }
        rule.onNodeWithTag(VideoPlaybackSeekTestTag).performSemanticsAction(SemanticsActions.SetProgress) { it(0.97f) }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.playbackState == androidx.media3.common.Player.STATE_ENDED }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying && player.currentPosition < 2_000L }
    }

    @Test fun viewerOwnsOnlyCurrentSessionAndFullscreenBackKeepsCurrentItem() {
        val video = sample()
        val neighbor = video.copy(mediaId = MediaId("neighbor"), displayName = "neighbor.mp4")
        var current: MediaItem? = null
        var closed = false
        rule.runOnUiThread { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        rule.waitUntil(10_000) { rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
        val initialOrientation = rule.activity.requestedOrientation
        val items = listOf(video, neighbor)
        setContent {
            MaterialTheme {
                MediaDetailScreen(
                    initialMediaId = video.mediaId,
                    sequence = testSequence(items),
                    tileBoundsForMediaId = { null }, onBack = { closed = true },
                    onCurrentItemChange = { current = it },
                )
            }
        }
        rule.onAllNodesWithTag(VideoPlaybackSurfaceTestTag, useUnmergedTree = true).assertCountEquals(1)
        screenshot("viewer-poster")
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) {
            !rule.onNodeWithTag(VideoPlaybackSeekTestTag).fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.onNodeWithTag(VideoPlaybackFullscreenTestTag).performClick()
        rule.waitUntil(10_000) { rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.video_playback_exit_fullscreen)).assertIsDisplayed()
        screenshot("fullscreen")
        // Chrome hidden in fullscreen comes back once fullscreen ends.
        // Off the centre, where the play button takes the tap.
        rule.onNodeWithTag(VideoPlaybackSurfaceTestTag, useUnmergedTree = true)
            .performTouchInput { click(Offset(width * 0.15f, height * 0.3f)) }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription(rule.activity.getString(R.string.video_playback_exit_fullscreen))
                .fetchSemanticsNodes().isEmpty()
        }
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitUntil(10_000) { rule.activity.requestedOrientation == initialOrientation }
        rule.waitUntil(10_000) { rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
        rule.onNodeWithTag(FilmstripTestTag).assertIsDisplayed()
        screenshot("viewer-after-fullscreen")
        rule.runOnIdle {
            assertFalse(closed)
            assertEquals(video.mediaId, current?.mediaId)
        }
        rule.onNodeWithTag(filmstripTileTestTag(1)).performClick()
        rule.onAllNodesWithTag(VideoPlaybackSurfaceTestTag, useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("0:00 / 0:00").assertIsDisplayed()
        rule.onNodeWithTag(filmstripTileTestTag(0)).performClick()
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("0:00 / 0:00").assertIsDisplayed()
    }

    @Test fun leavingSurfaceReleasesPlayerAndReturningStartsAtZero() {
        val item = sample()
        val visible = mutableStateOf(true)
        val players = mutableListOf<ExoPlayer>()
        setContent {
            if (visible.value) {
                MaterialTheme {
                    TestPlaybackSurface(
                        item,
                        Modifier.fillMaxSize(), onToggleChrome = {},
                        createPlayer = { ExoPlayer.Builder(it).build().also(players::add) },
                    )
                }
            }
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { players.single().currentPosition > 300L }
        rule.runOnIdle { visible.value = false }
        rule.waitForIdle()
        rule.runOnIdle {
            assertTrue(players.single().isReleased)
            visible.value = true
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals(2, players.size)
            assertFalse(players.last().playWhenReady)
            assertEquals(0L, players.last().currentPosition)
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun unreadableVideoShowsRetryAndCanRecover() {
        val item = sample(corrupt = true)
        val uri = Uri.parse((item.assetRef as MediaAssetRef.LocalContent).contentUri)
        setContent {
            MaterialTheme {
                TestPlaybackSurface(item, Modifier.fillMaxSize(), onToggleChrome = {})
            }
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(rule.activity.getString(R.string.video_playback_error)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(rule.activity.getString(R.string.video_playback_error)).assertIsDisplayed()
        screenshot("error")
        writeSample(uri)
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.video_playback_retry)).performClick()
        rule.waitUntil(10_000) {
            !rule.onNodeWithTag(VideoPlaybackSeekTestTag).fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.video_playback_pause)).assertIsDisplayed()
    }

    @Test fun remoteOriginalPlaysAndPagerChangeReleasesPlayer() = withRemote { fixture, remote ->
        val players = mutableListOf<ExoPlayer>()
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        setContent {
            val pagerState = rememberPagerState { 2 }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().then(Modifier.testTag("remote-pager")),
            ) { page ->
                if (page == pagerState.currentPage) MaterialTheme {
                    TestPlaybackSurface(
                        item = remote.copy(mediaId = MediaId("remote-$page")),
                        onToggleChrome = {},
                        createPlayer = { factory.create(it).also(players::add) },
                    )
                }
            }
        }
        rule.runOnIdle { assertFalse(players.single().playWhenReady) }
        assertTrue(fixture.requests.none { it[":request"]?.contains("/stream/") == true })
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { players.single().isPlaying && players.single().currentPosition > 300 }
        rule.runOnIdle { assertTrue(players.single().duration in 11_900L..12_100L) }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.onNodeWithTag(VideoPlaybackSeekTestTag).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        waitForPlayer { players.single().currentPosition in 5_800L..6_200L }
        rule.onNodeWithTag(VideoPlaybackMuteTestTag).performClick()
        rule.runOnIdle { assertEquals(0f, players.single().volume) }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { players.single().isPlaying }
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        waitForPlayer { !players.single().playWhenReady }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitForPlayer { !players.single().isPlaying }
        screenshot("remote-playing")
        assertTrue(fixture.requests.any { it[":request"] == "GET /apps/memories/api/stream/42" && it["authorization"] == fixture.authorization })
        rule.onNodeWithTag("remote-pager").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals(2, players.size)
            assertTrue(players.first().isReleased)
            assertFalse(players.last().playWhenReady)
            assertEquals(0L, players.last().currentPosition)
        }
        rule.onAllNodesWithTag(VideoPlaybackSurfaceTestTag, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun corruptLocalFallsBackToRemoteAndRetryRecoversAfterAuthError() = withRemote { fixture, remote ->
        val local = sample(corrupt = true)
        val merged = local.copy(assetRef = MediaAssetRef.LocalFirst(
            local.assetRef as MediaAssetRef.LocalContent, remote.assetRef as MediaAssetRef.MemoriesFile,
        ))
        fixture.authorization = okhttp3.Credentials.basic("fixture", "renewed")
        lateinit var player: ExoPlayer
        val koin = videoKoin.koin
        val factory = koin.get<VideoPlayerFactory>()
        setContent {
            MaterialTheme {
                TestPlaybackSurface(merged, onToggleChrome = {}, createPlayer = {
                    factory.create(it).also { created -> player = created }
                })
            }
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(rule.activity.getString(R.string.video_playback_auth_error)).fetchSemanticsNodes().isNotEmpty()
        }
        screenshot("remote-auth-error")
        fixture.authorization = okhttp3.Credentials.basic("fixture", "password")
        fixture.status = 404
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.video_playback_retry)).performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(rule.activity.getString(R.string.video_playback_remote_error)).fetchSemanticsNodes().isNotEmpty()
        }
        screenshot("remote-unavailable")
        fixture.status = 200
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.video_playback_retry)).performClick()
        waitForPlayer { player.isPlaying && player.currentPosition > 300 }
        rule.onAllNodesWithTag(VideoPlaybackSurfaceTestTag, useUnmergedTree = true).assertCountEquals(1)
        screenshot("remote-fallback-playing")
        assertTrue(fixture.requests.any { it["authorization"] == fixture.authorization })
    }

    @Test fun readableLocalCopyDoesNotRequestRemoteOriginal() = withRemote { fixture, remote ->
        val local = sample()
        val merged = local.copy(assetRef = MediaAssetRef.LocalFirst(
            local.assetRef as MediaAssetRef.LocalContent, remote.assetRef as MediaAssetRef.MemoriesFile,
        ))
        lateinit var player: ExoPlayer
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        setContent {
            MaterialTheme {
                TestPlaybackSurface(merged, onToggleChrome = {}, createPlayer = {
                    factory.create(it).also { created -> player = created }
                })
            }
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying && player.currentPosition > 300 }
        assertTrue(fixture.requests.none { it[":request"]?.contains("/stream/") == true })
    }

    @Test fun remoteHlsSwitchKeepsPausedPositionAndRetryRecovers() = withRemote { fixture, remote ->
        fixture.hls = true
        lateinit var player: ExoPlayer
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        setContent {
            MaterialTheme {
                TestPlaybackSurface(remote, onToggleChrome = {}, createPlayer = {
                    factory.create(it).also { created -> player = created }
                })
            }
        }
        assertTrue(fixture.requests.none {
            it[":request"]?.let { request -> request.contains("/stream/") || request.contains("/video/transcode/") } == true
        })
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.onNodeWithTag(VideoPlaybackSeekTestTag).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        waitForPlayer { player.currentPosition in 5800L..6200L }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("video_quality").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("video_quality").performClick()
        rule.onNodeWithText("360p").performClick()
        waitForPlayer { player.playbackState == androidx.media3.common.Player.STATE_READY && player.currentMediaItem?.localConfiguration?.uri.toString().contains("360p.m3u8") }
        rule.runOnIdle {
            assertFalse(player.playWhenReady)
            assertTrue(player.currentPosition in 5800L..6200L)
        }
        screenshot("hls-paused-quality-switch")
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying && player.currentPosition > 6500 }
        rule.onNodeWithTag(filmstripTileTestTag(0)).performClick()
        rule.waitUntil(20_000) {
            rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription] == rule.activity.getString(R.string.video_filmstrip_ready)
        }
        rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
        waitForPlayer { player.isPlaying && player.currentPosition in 3_000L..5_000L }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { !player.playWhenReady }
        rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.6f) }
        waitForPlayer { player.currentPosition in 7_000L..7_400L }
        rule.runOnIdle { assertFalse(player.playWhenReady) }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        fixture.hlsStatus = 500
        rule.onNodeWithTag("video_quality").performClick()
        rule.onNodeWithText("Auto").performClick()
        rule.waitUntil(20_000) {
            rule.onAllNodesWithText(rule.activity.getString(R.string.video_playback_remote_error)).fetchSemanticsNodes().isNotEmpty()
        }
        screenshot("hls-transcode-error")
        fixture.hlsStatus = 200
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.video_playback_retry)).performClick()
        waitForPlayer { player.playbackState == androidx.media3.common.Player.STATE_READY }
        rule.runOnIdle {
            assertTrue("HLS retry preserves the play intent from before the failure", player.playWhenReady)
            assertTrue(player.currentPosition > 6500)
        }
        assertTrue(fixture.requests.any { it[":request"]?.contains(".m4s") == true })
        assertTrue(fixture.requests.any { it[":request"]?.contains("/init.mp4") == true })
        assertTrue(fixture.requests.filter { it[":request"]?.contains("/video/transcode/") == true }
            .all { it["authorization"] == fixture.authorization })
    }

    @Test fun incompatibleRemoteAutomaticallyFallsBackToHls() = withRemote { fixture, remote ->
        fixture.hls = true
        fixture.corruptOriginal = true
        lateinit var player: ExoPlayer
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        setContent {
            MaterialTheme {
                TestPlaybackSurface(remote, onToggleChrome = {}, createPlayer = {
                    factory.create(it).also { created -> player = created }
                })
            }
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying && player.currentPosition > 300 }
        rule.runOnIdle { assertTrue(player.currentMediaItem?.localConfiguration?.uri.toString().endsWith("index.m3u8")) }
        screenshot("hls-automatic-fallback")
    }

    @Test fun retryRediscoversHlsAfterTransientManifestFailure() = withRemote { fixture, remote ->
        fixture.hls = true
        fixture.corruptOriginal = true
        fixture.hlsStatus = 503
        lateinit var player: ExoPlayer
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        setContent {
            MaterialTheme {
                TestPlaybackSurface(remote, onToggleChrome = {}, createPlayer = {
                    factory.create(it).also { created -> player = created }
                })
            }
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(rule.activity.getString(R.string.video_playback_error)).fetchSemanticsNodes().isNotEmpty()
        }
        fixture.hlsStatus = 200
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.video_playback_retry)).performClick()
        waitForPlayer { player.isPlaying }
        rule.runOnIdle { assertTrue(player.currentMediaItem?.localConfiguration?.uri.toString().endsWith("index.m3u8")) }
    }

    @Test fun viewerPlaybackOwnsOneSessionAndRejectsNeighborAndClosedSessionCommands() {
        val first = sample()
        val second = first.copy(mediaId = MediaId("second-video"))
        var selected by mutableStateOf(first)
        lateinit var owner: ViewerPlaybackState
        setContent {
            owner = rememberViewerPlaybackState(selected)
        }
        rule.waitForIdle()
        lateinit var previous: VideoPlaybackController
        rule.runOnIdle {
            previous = checkNotNull(owner.current)
            previous.seek(second.mediaId, 500, true)
            assertEquals(VideoPlaybackPhase.Poster, previous.state.phase)
            selected = second
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertTrue(previous.player.isReleased)
            previous.seek(first.mediaId, 500, true)
            assertEquals(second.mediaId, owner.current?.mediaId)
            assertFalse(checkNotNull(owner.current).player.isReleased)
            owner.close()
            assertNull(owner.current)
        }
    }

    @Test fun localFilmstripBuilds24FramesAndScrubsBeforeFirstPlay() {
        val item = sample()
        lateinit var player: ExoPlayer
        setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                    val playback = rememberViewerPlaybackState(item,
                        createPlayer = { ExoPlayer.Builder(it).build().also { created -> player = created } })
                    playback.current?.let { controller ->
                        TestVideoPage(item, controller)
                        ViewerChrome(item, playback = controller, onBack = {}, filmstrip = {})
                    }
                    Filmstrip(rememberViewerFilmstripState(testSequence(listOf(item)), item.mediaId, {}),
                        modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                        playback = playback.current ?: FilmstripPlayback.None)
                }
            }
        }
        rule.onNodeWithTag(filmstripTileTestTag(0)).performClick()
        rule.waitUntil(20_000) {
            rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.StateDescription] ==
                rule.activity.getString(R.string.video_filmstrip_ready)
        }
        rule.runOnIdle { assertFalse(player.playWhenReady) }
        rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        waitForPlayer { player.playbackState == androidx.media3.common.Player.STATE_READY }
        rule.runOnIdle {
            assertFalse(player.playWhenReady)
            assertEquals(1f, player.volume)
            assertTrue(player.currentPosition in 5800L..6200L)
        }
        screenshot("local-filmstrip-scrub")
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying && player.currentPosition > 6500 }
    }

    @Test fun remoteFrameExtractionAuthenticatesOriginalAndHlsAndFallsBackFromCorruptLocal() = withRemote { fixture, remote ->
        fixture.hls = true
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        val provider = RemoteVideoFrames(rule.activity) { factory.mediaSourceFactory(rule.activity) }
        val original = checkNotNull(factory.sources(remote.assetRef).remoteOriginal)
        val originalUri = original.uri
        val qualities = kotlinx.coroutines.runBlocking { factory.qualities(original, newVodClientId()) }
        val hlsUri = qualities.first { it.label == "Auto" }.uri
        for (uri in listOf(originalUri, hlsUri)) {
            val frames = kotlinx.coroutines.runBlocking { provider.frames(uri).toList() }
            assertTrue(frames.first() is VideoFrameEvent.Duration)
            val bitmaps = frames.filterIsInstance<VideoFrameEvent.Frame>()
            assertEquals(7, bitmaps.size)
            assertTrue(bitmaps.all { maxOf(it.bitmap.width, it.bitmap.height) <= 160 })
        }
        val corruptLocal = sample(corrupt = true)
        var discoveries = 0
        val ladder = FallbackVideoFrames(LocalVideoFrames(rule.activity), provider, originalUri) { discoveries++; qualities }
        val recovered = kotlinx.coroutines.runBlocking {
            ladder.frames((corruptLocal.assetRef as MediaAssetRef.LocalContent).contentUri).toList()
        }
        assertEquals(7, recovered.filterIsInstance<VideoFrameEvent.Frame>().size)
        assertEquals(0, discoveries)
        fixture.corruptOriginal = true
        val transcoded = kotlinx.coroutines.runBlocking { ladder.frames(originalUri).toList() }
        assertEquals(7, transcoded.filterIsInstance<VideoFrameEvent.Frame>().size)
        assertEquals(1, discoveries)
        assertTrue(fixture.requests.filter { it[":request"]?.contains("/stream/") == true ||
            it[":request"]?.contains("/video/transcode/") == true }.all { it["authorization"] == fixture.authorization })
    }

    @Test fun remoteFilmstripFailureAndRetryDoNotInterruptPlaybackOrChangeMedia() = withRemote { fixture, remote ->
        fixture.hls = true
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        lateinit var player: ExoPlayer
        setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                    val playback = rememberViewerPlaybackState(remote,
                        createPlayer = { factory.create(it).also { created -> player = created } })
                    playback.current?.let { controller ->
                        TestVideoPage(remote, controller)
                        ViewerChrome(remote, playback = controller, onBack = {}, filmstrip = {})
                    }
                    Filmstrip(rememberViewerFilmstripState(testSequence(listOf(remote)), remote.mediaId, { assertEquals(remote.mediaId, it) }),
                        modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                        playback = playback.current ?: FilmstripPlayback.None)
                }
            }
        }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        waitForPlayer { player.isPlaying }
        fixture.status = 503
        fixture.hlsStatus = 503
        rule.onNodeWithTag(filmstripTileTestTag(0)).performClick()
        rule.waitUntil(15_000) { rule.onAllNodesWithTag(VideoFilmstripRetryTestTag).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag(VideoFilmstripRetryTestTag).assertIsDisplayed()
        rule.runOnIdle { assertTrue(player.playWhenReady) }
        fixture.status = 200
        fixture.hlsStatus = 200
        rule.onNodeWithTag(VideoFilmstripRetryTestTag).performClick()
        rule.waitUntil(20_000) {
            rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.StateDescription] ==
                rule.activity.getString(R.string.video_filmstrip_ready)
        }
        rule.runOnIdle { assertTrue(player.playWhenReady) }
        rule.onNodeWithTag(VideoPlaybackPlayPauseTestTag, useUnmergedTree = true).performClick()
        rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(0.6f) }
        waitForPlayer { player.currentPosition in 6800L..7600L }
        rule.runOnIdle { assertFalse(player.playWhenReady) }
        rule.onNodeWithTag("video_quality").performClick()
        rule.onNodeWithText("360p").performClick()
        waitForPlayer { player.playbackState == androidx.media3.common.Player.STATE_READY &&
            player.currentMediaItem?.localConfiguration?.uri.toString().endsWith("360p.m3u8") }
        rule.waitUntil(20_000) {
            rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.StateDescription] ==
                rule.activity.getString(R.string.video_filmstrip_ready)
        }
        rule.runOnIdle { assertFalse(player.playWhenReady); assertTrue(player.currentPosition in 6800L..7600L) }
        screenshot("remote-filmstrip-retry-and-scrub")
        rule.onAllNodesWithTag(VideoFilmstripTestTag, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun remoteFilmstripReusesFramesAcrossQualityCollapseAndChromeChanges() = withRemote { fixture, remote ->
        fixture.hls = true
        var shown by mutableStateOf(true)
        lateinit var playback: VideoPlaybackController
        setContent {
            val cache = rememberVideoFilmstripCache()
            val owner = rememberViewerPlaybackState(remote)
            owner.current?.let { playback = it }
            val filmstrip = rememberViewerFilmstripState(testSequence(listOf(remote)), remote.mediaId, {})
            if (shown) MaterialTheme {
                Filmstrip(filmstrip, playback = owner.current ?: FilmstripPlayback.None, frameCache = cache)
            }
        }
        fun awaitFrames() {
            rule.waitUntil(20_000) {
                rule.onNodeWithTag(VideoFilmstripTestTag, useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsProperties.StateDescription] == rule.activity.getString(R.string.video_filmstrip_ready)
            }
        }
        rule.onNodeWithTag(filmstripTileTestTag(0)).performClick()
        awaitFrames()
        fun originalRequests() = fixture.requests.count { it[":request"]?.contains("/stream/") == true }
        val loadedRequests = originalRequests()
        assertTrue(loadedRequests > 0)
        assertTrue(fixture.requests.none { it[":request"]?.contains("/video/transcode/") == true })
        val factory = videoKoin.koin.get<VideoPlayerFactory>()
        val qualities = kotlinx.coroutines.runBlocking {
            factory.qualities(checkNotNull(factory.sources(remote.assetRef).remoteOriginal), newVodClientId())
        }
        rule.runOnIdle {
            playback.dispatch(VideoPlaybackInput.QualitiesLoaded(qualities))
            playback.selectQuality(qualities.first { it.label == "360p" })
        }
        waitForPlayer { playback.player.playbackState == androidx.media3.common.Player.STATE_READY }
        assertEquals(loadedRequests, originalRequests())
        rule.waitForIdle()
        rule.onNodeWithTag(filmstripTileTestTag(0)).performClick()
        rule.onNodeWithTag(filmstripTileTestTag(0)).performClick()
        awaitFrames()
        rule.runOnIdle { shown = false }
        rule.waitForIdle()
        rule.runOnIdle { shown = true }
        awaitFrames()
        assertEquals(loadedRequests, originalRequests())
    }

    private fun withRemote(block: (RemoteVideoFixture, MediaItem) -> Unit) {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("local-video.mp4").use { it.readBytes() }
        RemoteVideoFixture(bytes).use { fixture ->
            credentials = AccountCredentials(fixture.url, "fixture", "password", "fixture")
            val remote = sample().copy(assetRef = MediaAssetRef.MemoriesFile(42))
            block(fixture, remote)
        }
    }

    private fun waitForPlayer(predicate: () -> Boolean) {
        rule.waitUntil(10_000) {
            var result = false
            rule.runOnUiThread { result = predicate() }
            result
        }
    }

    private fun sample(corrupt: Boolean = false): MediaItem {
        val resolver = rule.activity.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "nextgallery-test-${System.nanoTime()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/NextGalleryTests")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        inserted += uri
        if (corrupt) resolver.openOutputStream(uri, "w")!!.use { it.write(byteArrayOf(1, 2, 3)) }
        else writeSample(uri)
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return MediaItem(
            mediaId = MediaId("test-video"), dayId = 20_000,
            displayName = "Local H.264 + AAC.mp4", mimeType = "video/mp4",
            width = 640, height = 360, etag = null, livePhotoId = null, auid = null, buid = null,
            sharedBy = null, takenAtEpochSeconds = null, isVideo = true, videoDurationSeconds = 12,
            isFavorite = false, isHidden = false, assetRef = MediaAssetRef.LocalContent(uri.toString(), 123, 1),
        )
    }

    private fun writeSample(uri: Uri) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.context.assets.open("local-video.mp4").use { input ->
            instrumentation.targetContext.contentResolver.openOutputStream(uri, "wt")!!.use { input.copyTo(it) }
        }
    }

    private fun screenshot(name: String) {
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        val directory = File(rule.activity.getExternalFilesDir(null), "video-review").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}


// Uses the same owner as MediaDetailScreen while allowing tests to observe real players.
@Composable
private fun TestPlaybackSurface(
    item: MediaItem,
    modifier: Modifier = Modifier,
    onToggleChrome: () -> Unit,
    createPlayer: (Context) -> ExoPlayer = koinInject<VideoPlayerFactory>()::create,
) {
    val playback = rememberViewerPlaybackState(item, createPlayer = createPlayer)
    val filmstrip = rememberViewerFilmstripState(testSequence(listOf(item)), item.mediaId, {})
    playback.current?.let { controller ->
        Box(modifier) {
            TestVideoPage(item, controller, onToggleChrome)
            ViewerChrome(item, playback = controller, onBack = {},
                filmstrip = { Filmstrip(filmstrip, playback = controller) }, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun TestVideoPage(
    item: MediaItem,
    controller: VideoPlaybackController,
    onToggleChrome: () -> Unit = {},
) {
    MediaViewerPage(
        item = item,
        isCurrentPage = true,
        surfaceTransform = ViewerSurfaceTransform(),
        trackSurfaceBounds = false,
        onToggleChrome = onToggleChrome,
        onActivePageStateChange = {},
        onSurfaceBoundsChange = {},
        playbackController = controller,
    )
}


@Composable
private fun testSequence(items: List<MediaItem>): ViewerSequence {
    val library = koinInject<MediaLibraryStore>()
    return androidx.compose.runtime.remember(items) {
        library.seed(items)
        ViewerSequence(items.map { it.mediaId })
    }
}
