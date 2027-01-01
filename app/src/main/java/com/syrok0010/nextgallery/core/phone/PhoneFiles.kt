package com.syrok0010.nextgallery.core.phone

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.core.database.getLongOrNull
import java.io.IOException
import java.io.InputStream
import kotlinx.serialization.Serializable

/** Some providers expose only the size. Each caller decides whether that is sufficient. */
@Serializable
internal data class PhoneVersion(val size: Long, val modified: Long?, val generation: Long?)

internal interface PhoneFiles {
    fun version(uri: String): PhoneVersion?
    fun originalLength(uri: String): Long
    fun openOriginal(uri: String): InputStream
    fun openRedacted(uri: String): InputStream
}

internal class MediaStoreFiles(private val resolver: ContentResolver) : PhoneFiles {
    override fun version(uri: String): PhoneVersion? {
        val fields =
            arrayOf(MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.GENERATION_MODIFIED)
        return resolver.query(Uri.parse(uri), fields, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            PhoneVersion(
                size = cursor.longOrNull(MediaColumns.SIZE) ?: -1L,
                modified = cursor.longOrNull(MediaColumns.DATE_MODIFIED),
                generation = cursor.longOrNull(MediaColumns.GENERATION_MODIFIED),
            )
        }
    }

    private fun Cursor.longOrNull(column: String): Long? =
        getColumnIndex(column).takeIf { it >= 0 }?.let { getLongOrNull(it) }

    private fun original(uri: String) = MediaStore.setRequireOriginal(Uri.parse(uri))

    override fun originalLength(uri: String): Long =
        resolver.openAssetFileDescriptor(original(uri), "r")?.use { it.length } ?: -1L

    override fun openOriginal(uri: String) = read { original(uri) }

    override fun openRedacted(uri: String) =
        read {
            MediaStore.getRedactedUri(resolver, Uri.parse(uri))
        }

    private inline fun read(uri: () -> Uri?): InputStream =
        try {
            uri()?.let(resolver::openInputStream) ?: throw IOException("Missing media stream")
        } catch (error: UnsupportedOperationException) {
            throw IOException("Media representation unavailable", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("Unsupported media URI", error)
        }
}
