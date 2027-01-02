package com.syrok0010.nextgallery.feature.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.di.MediaTestContext
import com.syrok0010.nextgallery.feature.collection.MediaSlot
import com.syrok0010.nextgallery.feature.collection.MediaSlotKey
import com.syrok0010.nextgallery.feature.collection.rememberViewerSequence
import com.syrok0010.nextgallery.feature.library.ProvideCanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.rememberMediaItem
import com.syrok0010.nextgallery.feature.library.seed
import com.syrok0010.nextgallery.feature.timeline.MemoriesConfig
import com.syrok0010.nextgallery.feature.timeline.TimelineDay
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerSequenceMemoizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun unrelatedStateKeepsSequenceAndHydrationRebuildsIt() {
        val initialSnapshot = snapshot(null)
        val hydratedItem = mediaItem("hydrated", fileId = 22)
        val snapshotState = mutableStateOf(initialSnapshot)
        val unrelatedState = mutableIntStateOf(0)
        val currentSequence = AtomicReference<ViewerSequence>()

        composeRule.setContent {
            val unrelatedValue = unrelatedState.intValue
            val sequence = rememberViewerSequence(snapshotState.value.slots)
            SideEffect {
                check(unrelatedValue >= 0)
                currentSequence.set(sequence)
            }
        }
        composeRule.waitForIdle()
        val initialSequence = currentSequence.get()

        composeRule.runOnIdle { unrelatedState.intValue++ }
        composeRule.waitForIdle()
        assertSame(initialSequence, currentSequence.get())

        composeRule.runOnIdle { snapshotState.value = snapshot(hydratedItem) }
        composeRule.waitForIdle()

        assertNotSame(initialSequence, currentSequence.get())
        assertEquals(listOf(hydratedItem.mediaId), currentSequence.get().ids)
    }

    @Test
    fun reusedPageNeverDisplaysThePreviousPhotoWhileWaitingForItsNewId() {
        val first = mediaItem("first", 11)
        val next = mediaItem("next", 22)
        val store = MediaLibraryStore().apply { seed(listOf(first)) }
        val requested = mutableStateOf(first.mediaId)
        val rendered = mutableListOf<MediaItem?>()
        composeRule.setContent {
            MediaTestContext(store = store) {
                val photo = rememberMediaItem(requested.value)
                SideEffect { rendered.add(photo) }
            }
        }

        composeRule.runOnIdle {
            assertEquals(first, rendered.last())
            rendered.clear()
            requested.value = next.mediaId
        }
        composeRule.runOnIdle {
            assertEquals(setOf<MediaItem?>(null), rendered.toSet())
            store.seed(listOf(first, next))
        }
        composeRule.runOnIdle {
            assertEquals(next, rendered.last())
            assertEquals(setOf(next), rendered.filterNotNull().toSet())
        }
    }

    @Test
    fun sharedLibraryProviderIsolatesPerItemUpdatesAndClearsReusedTiles() {
        val first = mediaItem("first", 11)
        val second = mediaItem("second", 22)
        val third = mediaItem("third", 33)
        val store = MediaLibraryStore().apply { seed(listOf(first, second)) }
        val requested = mutableStateOf(first.mediaId)
        val firstRendered = mutableListOf<MediaItem?>()
        var secondCompositions = 0
        composeRule.setContent {
            MediaTestContext(store = store) {
                ProvideCanonicalMediaLibrary {
                    ObservedSlot(requested = requested, onValue = { firstRendered.add(it) })
                    StaticSlot(id = second.mediaId, expected = second) { secondCompositions++ }
                }
            }
        }

        composeRule.runOnIdle {
            assertEquals(first, firstRendered.last())
            assertEquals(1, secondCompositions)
            firstRendered.clear()
            store.seed(listOf(first.copy(displayName = "updated.jpg"), second))
        }
        composeRule.runOnIdle {
            assertEquals("updated.jpg", firstRendered.last()?.displayName)
            assertEquals(1, secondCompositions)
            firstRendered.clear()
            requested.value = third.mediaId
        }
        composeRule.runOnIdle {
            assertEquals(setOf<MediaItem?>(null), firstRendered.toSet())
            store.seed(listOf(first, second, third))
        }
        composeRule.runOnIdle {
            assertEquals(third, firstRendered.last())
            assertEquals(1, secondCompositions)
        }
    }

    @Test
    fun reorderAndCurrentMergeKeepTheSamePagerSurface() {
        val first = mediaItem("first", 11)
        val current = mediaItem("current", 22)
        val last = mediaItem("last", 33)
        val mergedCurrent = current.copy(
            displayName = "merged-current.jpg",
            assetRef = MediaAssetRef.LocalFirst(
                local = MediaAssetRef.LocalContent(
                    contentUri = "content://media/current",
                    modifiedAtEpochSeconds = 123,
                    sizeBytes = 1,
                ),
                remote = MediaAssetRef.MemoriesFile(photoFileId = 22),
            ),
        )
        val snapshotState = mutableStateOf(snapshot(first, current, last))
        val currentSequence = AtomicReference<ViewerSequence>()
        val pagerState = AtomicReference<PagerState>()
        val observedCurrentMediaId = AtomicReference<MediaId>()
        val surfaceCompositions = ConcurrentHashMap<MediaId, Int>()

        val observedName = AtomicReference<String>()
        composeRule.setContent {
            MediaTestContext(items = snapshotState.value.items) {
                val sequence = rememberViewerSequence(
                    slots = snapshotState.value.slots,
                )
                val state = rememberPagerState(
                    initialPage = checkNotNull(sequence.pageIndex(current.mediaId)),
                ) { sequence.ids.size }
                SideEffect {
                    currentSequence.set(sequence)
                    pagerState.set(state)
                }
                LaunchedEffect(state.currentPage, sequence.ids) {
                    observedCurrentMediaId.set(sequence.ids[state.currentPage])
                }
                HorizontalPager(
                    state = state,
                    key = sequence::pageKey,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val item = sequence.ids[page]
                    val photo = rememberMediaItem(item)
                    SideEffect { if (item == current.mediaId) observedName.set(photo?.displayName) }
                    DisposableEffect(item) {
                        surfaceCompositions.compute(item) { _, count -> (count ?: 0) + 1 }
                        onDispose { }
                    }
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, surfaceCompositions[current.mediaId])

        val beforeMetadata = currentSequence.get()
        composeRule.runOnIdle {
            snapshotState.value = snapshot(first, current.copy(displayName = "updated.jpg"), last)
        }
        composeRule.waitForIdle()
        assertSame(beforeMetadata, currentSequence.get())
        assertEquals("updated.jpg", observedName.get())

        composeRule.runOnIdle {
            snapshotState.value = snapshot(last, first, mergedCurrent)
        }
        composeRule.waitUntil {
            pagerState.get().currentPage == 2 &&
                currentSequence.get().ids[pagerState.get().currentPage] == current.mediaId
        }

        composeRule.waitForIdle()
        assertEquals("merged-current.jpg", observedName.get())
        assertEquals(current.mediaId, observedCurrentMediaId.get())
        assertEquals(1, surfaceCompositions[current.mediaId])
    }

    private fun snapshot(vararg mediaItems: MediaItem?): TimelineSnapshot {
        val slots = mediaItems.mapIndexed { index, item ->
            MediaSlot(
                key = MediaSlotKey(dayId = DAY_ID, indexInDay = index),
                dayId = DAY_ID,
                indexInDay = index,
                mediaItem = item,
            )
        }
        return TimelineSnapshot(
            items = mediaItems.filterNotNull(),
            config = MemoriesConfig(
                version = "11.1.4",
                timelinePath = "/Photos",
                albumsEnabled = false,
                recognizeEnabled = false,
                faceRecognitionEnabled = false,
                previewGeneratorEnabled = false,
                stackRawFiles = false,
                dedupIdentical = false,
            ),
            days = listOf(TimelineDay(dayId = DAY_ID, count = slots.size)),
            slots = slots,
            loadedDayIds = emptySet(),

            totalMediaCountHint = slots.size,
        )
    }

    private fun mediaItem(id: String, fileId: Long): MediaItem =
        MediaItem(
            mediaId = MediaId("media-$id"),
            dayId = DAY_ID,
            displayName = "$id.jpg",
            mimeType = "image/jpeg",
            width = null,
            height = null,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = null,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = MediaAssetRef.MemoriesFile(photoFileId = fileId),
        )

    private companion object {
        const val DAY_ID = 20_645
    }
}

@Composable
private fun ObservedSlot(requested: State<MediaId>, onValue: (MediaItem?) -> Unit) {
    val photo = rememberMediaItem(requested.value)
    SideEffect { onValue(photo) }
}

@Composable
private fun StaticSlot(id: MediaId, expected: MediaItem, onCompose: () -> Unit) {
    val photo = rememberMediaItem(id)
    SideEffect {
        check(photo == expected)
        onCompose()
    }
}
