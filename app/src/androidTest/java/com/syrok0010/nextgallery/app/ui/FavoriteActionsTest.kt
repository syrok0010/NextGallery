package com.syrok0010.nextgallery.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.network.memories.MemoriesPhotoDto
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.di.MediaTestContext
import com.syrok0010.nextgallery.feature.collection.MediaCollectionScreen
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.feature.collection.toMediaSlots
import com.syrok0010.nextgallery.feature.favorites.CloudFavorites
import com.syrok0010.nextgallery.feature.favorites.FavoriteWriter
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.toMemoriesMediaItem
import com.syrok0010.nextgallery.string
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FavoriteActionsTest {
    @get:Rule val rule = createComposeRule()
    private val library = MediaLibraryIndex()
    private val cloud = MemoriesPhotoDto(
        1,
        10,
        basename = "cloud.jpg",
    ).toMemoriesMediaItem(MediaId("cloud"))
    private val local = MediaAssetRef.LocalContent("content://phone", null, 1)
    private val phone = cloud.copy(
        mediaId = MediaId("local"),
        displayName = "phone.jpg",
        assetRef = local,
    )
    private val both = cloud.copy(
        mediaId = MediaId("both"),
        displayName = "both.jpg",
        assetRef = MediaAssetRef.LocalFirst(local, MediaAssetRef.MemoriesFile(2)),
    )

    @Test fun viewerKeepsPreviousValueUntilConfirmationAndAllowsRetryAfterFailure() {
        val reply = CompletableDeferred<Unit>()
        var attempts = 0
        show { _, _ ->
            if (++attempts == 1) {
                reply.await()
                throw IOException()
            }
        }
        rule.onNodeWithContentDescription(cloud.displayName).performClick()
        rule.onNodeWithText(string(R.string.favorite_add)).performClick()
        rule.onNodeWithText(string(R.string.favorite_saving)).assertIsNotEnabled()
        rule.onNodeWithText(string(R.string.favorite_remove)).assertDoesNotExist()
        rule.runOnIdle {
            assertFalse(library[cloud.mediaId]!!.isFavorite)
            reply.complete(Unit)
        }
        rule.onNodeWithText(string(R.string.favorite_add)).assertIsEnabled().performClick()
        rule.onNodeWithText(string(R.string.favorite_remove)).assertIsEnabled()
        rule.runOnIdle { assertEquals(2, attempts) }
    }

    @Test fun selectionOnlyUpdatesCloudCopiesAndCanRemoveThemAgain() {
        val writes = mutableListOf<Pair<Long, Boolean>>()
        show { id, value -> writes.add(id to value) }
        repeat(2) { pass ->
            rule.onNodeWithContentDescription(phone.displayName).performTouchInput { longClick() }
            rule.onNodeWithText(string(R.string.favorite_add)).assertDoesNotExist()
            rule.onNodeWithText(string(R.string.favorite_remove)).assertDoesNotExist()
            rule.onNodeWithContentDescription(cloud.displayName).performClick()
            rule.onNodeWithContentDescription(both.displayName).performClick()
            val label = if (pass == 0) R.string.favorite_add else R.string.favorite_remove
            rule.onNodeWithText(string(label)).performClick()
        }
        rule.runOnIdle {
            assertEquals(
                listOf(1L to true, 1L to false, 2L to true, 2L to false),
                writes.sortedBy { it.first },
            )
        }
    }

    private fun show(writer: FavoriteWriter) {
        library.publish(listOf(cloud, phone, both))
        rule.setContent {
            MediaTestContext {
                NextGalleryTheme {
                    val scope = rememberCoroutineScope()
                    val favorites = remember {
                        CloudFavorites(writer, library::updateFavorites) { _, _ -> }
                    }
                    val actions = rememberFavoriteActions(favorites, scope)
                    val known by library.state.collectAsStateWithLifecycle()
                    MediaCollectionScreen(
                        slots = known.values.toList().toMediaSlots(),
                        emptyContent = {},
                        selection = rememberMediaSelection(),
                        selectionActions = listOf(actions.add, actions.remove),
                        viewerActions = { listOfNotNull(actions.forViewer(it)) },
                        scaffold = { _, _, content -> content() },
                    )
                }
            }
        }
    }
}
