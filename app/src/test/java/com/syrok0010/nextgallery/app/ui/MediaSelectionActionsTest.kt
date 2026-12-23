package com.syrok0010.nextgallery.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.feature.albums.AlbumLocation
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import com.syrok0010.nextgallery.feature.collection.ViewerAction
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MediaSelectionActionsTest {
    private val localOnly = item("local", localRef())
    private val cloudOnly = item("cloud", MediaAssetRef.MemoriesFile(10L))
    private val both =
        item("both", MediaAssetRef.LocalFirst(localRef(), MediaAssetRef.MemoriesFile(20L)))

    private val download = SelectionAction(
        icon = ColorPainter(Color.White),
        label = "Download",
        visibleFor = { items -> items.any(::canDownload) },
    ) { _, _ -> }
    private val upload = SelectionAction(
        icon = ColorPainter(Color.White),
        label = "Upload",
        isPrimary = true,
        visibleFor = { items -> items.any(::canUpload) },
    ) { _, _ -> }
    private val icon = ColorPainter(Color.White)
    private val addToAlbum = SelectionAction(ColorPainter(Color.White), "To album") { _, _ -> }
    private val removeFromAlbum = SelectionAction(ColorPainter(Color.White), "Remove") { _, _ -> }
    private val delete = SelectionAction(ColorPainter(Color.Red), "Delete") { _, _ -> }

    @Test fun `timeline multi-select shows upload and download only when applicable`() {
        val actions = actionsFor(MediaActionContext.Timeline).selectionActions
        assertEquals(
            listOf("Delete", "To album", "Upload"),
            actions.filter { it.visibleFor(listOf(localOnly)) }.map { it.label },
        )
        assertEquals(
            listOf("Delete", "To album", "Download", "Favorite"),
            actions.filter { it.visibleFor(listOf(cloudOnly)) }.map { it.label },
        )
        assertEquals(
            listOf("Delete", "To album", "Download", "Upload", "Favorite"),
            actions.filter { it.visibleFor(listOf(localOnly, cloudOnly)) }.map { it.label },
        )
        assertEquals(
            listOf("Delete", "To album", "Favorite"),
            actions.filter { it.visibleFor(listOf(both)) }.map { it.label },
        )
    }

    @Test fun `timeline viewer shows exactly one copy-state action per item`() {
        val actions = actionsFor(MediaActionContext.Timeline).viewerActions

        val forLocal = actions(localOnly)
        assertEquals(listOf("To album", "Upload", "Delete"), forLocal.map { it.label })
        assertNotNull(forLocal[1].onClick)

        val forCloud = actions(cloudOnly)
        assertEquals(listOf("To album", "Download", "Favorite", "Delete"), forCloud.map { it.label })
        assertNotNull(forCloud[1].onClick)

        val forBoth = actions(both)
        assertEquals(listOf("To album", "Everywhere", "Favorite", "Delete"), forBoth.map { it.label })
        assertNull(forBoth[1].onClick)
    }

    @Test fun `active transfers are statuses and both copies take precedence over stale progress`() {
        val viewer = actionsFor(
            MediaActionContext.Timeline,
            uploading = setOf(localOnly.mediaId, both.mediaId),
            downloading = setOf(cloudOnly.mediaId),
        ).viewerActions
        for ((item, label) in listOf(localOnly to "Uploading", cloudOnly to "Downloading", both to "Everywhere")) {
            val status = viewer(item)[1]
            assertEquals(label, status.label)
            assertNull(status.onClick)
        }
    }

    @Test fun `remote album and phone folder expose only context-appropriate actions`() {
        val ownRemote = actionsFor(
            MediaActionContext.RemoteAlbum(
                location = AlbumLocation.Remote("1"),
                title = "Trips",
                canModify = true,
                removing = false,
                onRemove = { true },
            ),
        )
        assertEquals(
            listOf("Remove", "To album", "Download", "Delete", "Favorite"),
            ownRemote.selectionActions.filter { it.visibleFor(listOf(cloudOnly)) }.map { it.label },
        )

        val readOnlyRemote = actionsFor(
            MediaActionContext.RemoteAlbum(
                location = AlbumLocation.Remote("2"),
                title = "Shared",
                canModify = false,
                removing = false,
                onRemove = { false },
            ),
        )
        assertEquals(
            listOf("Download", "Favorite"),
            readOnlyRemote.selectionActions
                .filter { it.visibleFor(listOf(cloudOnly)) }
                .map { it.label },
        )

        val folder = actionsFor(
            MediaActionContext.PhoneFolder(
                AlbumLocation.Folder("external_primary", "DCIM/Camera/"),
            ),
        )
        assertEquals(
            listOf("To album", "Upload", "Delete"),
            folder.selectionActions.filter { it.visibleFor(listOf(localOnly)) }.map { it.label },
        )
        val mixed = listOf(localOnly, both.copy(isFavorite = true))
        assertEquals(
            listOf("To album", "Upload", "Delete", "Unfavorite"),
            folder.selectionActions.filter { it.visibleFor(mixed) }.map { it.label },
        )
    }

    @Test fun `download requires full access in grid and viewer including shared albums`() {
        val shared = MediaActionContext.RemoteAlbum(
            AlbumLocation.Remote("2"),
            "Shared",
            false,
            false,
            { false },
        )
        for (mode in listOf(
            null,
            LocalMediaPermissionMode.Denied,
            LocalMediaPermissionMode.Partial,
        )) {
            for (context in listOf(
                MediaActionContext.Timeline,
                shared,
                shared.copy(canModify = true),
            )) {
                val actions = actionsFor(context, mode)
                assertEquals(false, download in actions.selectionActions)
                assertEquals(false, actions.viewerActions(cloudOnly).any { it.label == "Download" })
            }
            assertEquals(listOf("Favorite"), actionsFor(shared, mode).selectionActions.filter { it.visibleFor(listOf(cloudOnly)) }.map { it.label })
        }
    }

    private fun actionsFor(
        context: MediaActionContext,
        mode: LocalMediaPermissionMode? = LocalMediaPermissionMode.Full,
        uploading: Set<MediaId> = emptySet(),
        downloading: Set<MediaId> = emptySet(),
    ) = buildMediaActions(
        context = context,
        favorites = FavoriteActions(icon, icon, "Favorite", "Unfavorite", "Saving", emptySet()) { _, _ -> true },
        transfers = TransferActions(
            context, mode, upload, download,
            ViewerAction(icon, "Uploading"),
            ViewerAction(icon, "Downloading"),
            ViewerAction(icon, "Everywhere"),
            uploading, downloading,
        ),
        addToAlbum = addToAlbum,
        removeFromAlbum = removeFromAlbum,
        delete = delete,
    )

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
