package com.syrok0010.nextgallery.core.phone

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore.MediaColumns
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaStoreFilesTest {
    @Test fun versionReadsColumnsByNameRegardlessOfOrder() {
        val row =
            MatrixCursor(
                arrayOf(
                    MediaColumns.GENERATION_MODIFIED,
                    MediaColumns.SIZE,
                    MediaColumns.DATE_MODIFIED,
                ),
            )
        row.addRow(arrayOf(7L, 2048L, 123L))
        assertEquals(PhoneVersion(2048L, 123L, 7L), version(row))
    }

    @Test fun missingAndNullColumnsStayUnknown() {
        val row = MatrixCursor(arrayOf(MediaColumns.SIZE, MediaColumns.DATE_MODIFIED))
        row.addRow(arrayOf(2048L, null))
        assertEquals(PhoneVersion(2048L, null, null), version(row))
    }

    private fun version(row: MatrixCursor): PhoneVersion? {
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ) = row

            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(
                uri: Uri,
                values: ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?,
            ) = 0
        }
        return MediaStoreFiles(
            ContentResolver.wrap(provider),
        ).version("content://media/external/images/media/1")
    }
}
