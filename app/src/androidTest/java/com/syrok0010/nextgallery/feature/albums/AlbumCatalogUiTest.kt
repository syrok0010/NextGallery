package com.syrok0010.nextgallery.feature.albums

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.library.LocalIndexingOperations
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.app.ui.*
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import com.syrok0010.nextgallery.router.AppNavigator
import com.syrok0010.nextgallery.string
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumCatalogUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun cardsStretchToTallestInRowWithoutMovingCoversAndOpenTheirOwnAlbum() {
        var opened: AlbumSummary? = null
        val albums = listOf(
            AlbumSummary(
                "short",
                "Отпуск",
                AlbumOrigin.Nextcloud,
                6,
                "Анна",
                location = AlbumLocation.Remote("anna/Отпуск"),
            ),
            AlbumSummary(
                "long",
                "Отпуск с очень длинным названием папки",
                AlbumOrigin.Phone,
                12,
                "Pictures/Путешествия/Отпуск",
                location = AlbumLocation.Folder("external_primary", "Pictures/Путешествия/Отпуск/"),
            ),
        )
        rule.setContent {
            NextGalleryTheme {
                Box(
                    Modifier.width(340.dp),
                ) { AlbumCardRow(albums, onOpen = { opened = it }, cover = {}) }
            }
        }
        val left = rule.onNodeWithTag("album_card:short").fetchSemanticsNode().boundsInRoot
        val right = rule.onNodeWithTag("album_card:long").fetchSemanticsNode().boundsInRoot
        assertEquals(left.height, right.height, .5f)
        assertEquals(left.top, right.top, .5f)
        rule.onNodeWithTag("album_card:short").performClick()
        rule.runOnIdle { assertEquals(albums[0], opened) }
        rule.onNodeWithTag("album_card:long").performClick()
        rule.runOnIdle { assertEquals(albums[1], opened) }
    }

    @Test fun initialIndexingRendersThroughOperationStatusPillAndOpensPanel() {
        val library = MediaLibraryStore()
        library.publishLocalStatus(
            LocalLibraryStatus(
                hasAccess = true,
                loading = true,
                initial = true,
                progress = LocalMediaIndexProgress(
                    indexedCount = 200,
                    totalCount = 1_000,
                ),
            ),
        )
        lateinit var source: LocalIndexingOperations
        rule.setContent {
            NextGalleryTheme {
                val scope = rememberCoroutineScope()
                source = remember { LocalIndexingOperations(library.localStatus, scope) }
                val operations = rememberOperationStatus(sources = listOf(source))
                OperationStatusPill(
                    status = operations,
                    visible = true,
                    navigator = AppNavigator(),
                )
            }
        }
        rule.onNodeWithTag("operation_status").assertIsDisplayed()
        rule.onNodeWithTag("operation_status_progress").assertIsDisplayed()
        rule.onNodeWithText(string(R.string.local_indexing_one_time_note)).assertIsDisplayed()

        rule.onNodeWithTag("operation_status").performClick()
        rule.onNodeWithTag("operation_status_list").assertIsDisplayed()

        val snapshot = source.operations.value.single()
        assertEquals(OperationKind.LocalIndexing, snapshot.kind)
        assertFalse(snapshot.blocksLogout)
    }
}
