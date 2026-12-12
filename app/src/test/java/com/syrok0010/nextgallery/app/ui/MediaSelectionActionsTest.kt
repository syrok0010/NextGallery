package com.syrok0010.nextgallery.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import com.syrok0010.nextgallery.feature.albums.AlbumLocation
import com.syrok0010.nextgallery.feature.collection.SelectionAction
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaSelectionActionsTest {
    private fun action(label: String) =
        SelectionAction(ColorPainter(Color.White), label) { _, _ -> }
    private val upload = action("Upload")
    private val add = action("Add")
    private val remove = action("Remove")
    private val delete = action("Delete")

    private fun actionsFor(context: MediaActionContext) =
        buildMediaActions(context, upload, add, remove, delete)

    @Test fun `timeline preserves distinct selection and viewer order`() {
        val actions = actionsFor(MediaActionContext.Timeline)
        assertEquals(listOf(delete, add, upload), actions.selectionActions)
        assertEquals(listOf(add, upload, delete), actions.viewerActions)
    }

    @Test fun `album and folder actions respect membership permissions in both modes`() {
        val remote = MediaActionContext.RemoteAlbum(
            location = AlbumLocation.Remote("1"),
            title = "Trips",
            canModify = true,
            removing = false,
            onRemove = { true },
        )
        val folder = MediaActionContext.PhoneFolder(
            AlbumLocation.Folder("external_primary", "DCIM/Camera/"),
        )
        for ((context, expected) in listOf(
            remote to listOf(remove, add, delete),
            remote.copy(canModify = false) to emptyList(),
            folder to listOf(add, delete),
        )) {
            val actions = actionsFor(context)
            assertEquals(expected, actions.selectionActions)
            assertEquals(expected, actions.viewerActions)
        }
    }
}
