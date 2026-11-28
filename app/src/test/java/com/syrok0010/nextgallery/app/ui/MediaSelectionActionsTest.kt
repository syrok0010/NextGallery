package com.syrok0010.nextgallery.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.SelectionActionDone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MediaSelectionActionsTest {
    private val localOnly = item("local", localRef())
    private val cloudOnly = item("cloud", MediaAssetRef.MemoriesFile(10L))
    private val both =
        item("both", MediaAssetRef.LocalFirst(localRef(), MediaAssetRef.MemoriesFile(20L)))

    private val factory = MediaActionFactory(
        downloadAction = SelectionAction(
            icon = ColorPainter(Color.White),
            label = "Download",
            visibleFor = { items -> items.any(::canDownload) },
        ) { _, _ -> },
        uploadAction = SelectionAction(
            icon = ColorPainter(Color.White),
            label = "Upload",
            isPrimary = true,
            visibleFor = { items -> items.any(::canUpload) },
        ) { _, _ -> },
        everywhereAction = SelectionAction(
            icon = ColorPainter(Color.White),
            label = "Everywhere",
            visibleFor = { items -> items.any(::hasBothCopies) },
            done = SelectionActionDone(ColorPainter(Color.White), "Everywhere") { true },
        ) { _, _ -> },
        deleteIcon = ColorPainter(Color.Red),
        deleteLabel = "Delete",
        albumIcon = ColorPainter(Color.White),
        albumLabel = "To album",
        removeFromAlbumIcon = ColorPainter(Color.White),
        removeFromAlbumLabel = "Remove",
    )

    @Test fun `multi-select shows upload and download only when applicable`() {
        val actions = factory.selectionCopyActions()
        assertEquals(
            listOf("Upload"),
            actions.filter { it.visibleFor(listOf(localOnly)) }.map { it.label },
        )
        assertEquals(
            listOf("Download"),
            actions.filter { it.visibleFor(listOf(cloudOnly)) }.map { it.label },
        )
        assertEquals(
            listOf("Download", "Upload"),
            actions.filter { it.visibleFor(listOf(localOnly, cloudOnly)) }.map { it.label },
        )
        assertEquals(
            emptyList<String>(),
            actions.filter { it.visibleFor(listOf(both)) }.map { it.label },
        )
    }

    @Test fun `viewer shows exactly one copy-state action per item`() {
        val actions = factory.viewerCopyActions()

        val forLocal = actions.filter { it.visibleFor(listOf(localOnly)) }
        assertEquals(listOf("Upload"), forLocal.map { it.label })
        assertNull(forLocal.single().done)

        val forCloud = actions.filter { it.visibleFor(listOf(cloudOnly)) }
        assertEquals(listOf("Download"), forCloud.map { it.label })
        assertNull(forCloud.single().done)

        val forBoth = actions.filter { it.visibleFor(listOf(both)) }
        assertEquals(listOf("Everywhere"), forBoth.map { it.label })
        assertNotNull(forBoth.single().done)
    }

    private fun localRef() =
        MediaAssetRef.LocalContent(
            contentUri = "content://media/external/images/media/1",
            modifiedAtEpochSeconds = 1_700_000_000L,
            sizeBytes = 100L,
        )

    private fun item(id: String, ref: MediaAssetRef) =
        MediaItem(
            mediaId = MediaId(id),
            dayId = 20_000,
            displayName = "$id.jpg",
            mimeType = "image/jpeg",
            width = 100,
            height = 100,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = 1_700_000_000L,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = ref,
        )
}
