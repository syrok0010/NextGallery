package com.syrok0010.nextgallery.feature.download

import android.content.ContentResolver
import android.content.ContentUris
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.contentValuesOf
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DownloadMediaRequest(
    val displayName: String,
    val mimeType: String?,
    val isVideo: Boolean,
    val takenAtEpochSeconds: Long?,
)

/**
 * Persists downloaded bytes into the device media library and returns the canonical MediaStore
 * content URI (`content://media/external/.../<id>`) matching the local media indexer.
 */
internal fun interface PhoneMediaSaver {
    suspend fun save(request: DownloadMediaRequest, write: suspend (OutputStream) -> Unit): String
}

/**
 * Inserts new images into `Pictures/NextGallery` and videos into `Movies/NextGallery` using
 * Android scoped storage (`IS_PENDING`). Writing own entries requires no storage permission on
 * Android 10+.
 */
internal class AndroidPhoneMediaSaver(private val contentResolver: ContentResolver) :
    PhoneMediaSaver {
    override suspend fun save(
        request: DownloadMediaRequest,
        write: suspend (OutputStream) -> Unit,
    ): String =
        withContext(Dispatchers.IO) {
            val collection = if (request.isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val relativePath = if (request.isVideo) {
                "${Environment.DIRECTORY_MOVIES}/$DOWNLOAD_SUBDIR"
            } else {
                "${Environment.DIRECTORY_PICTURES}/$DOWNLOAD_SUBDIR"
            }
            val values = contentValuesOf(
                MediaStore.MediaColumns.DISPLAY_NAME to sanitizeDisplayName(request.displayName),
                MediaStore.MediaColumns.RELATIVE_PATH to relativePath,
                MediaStore.MediaColumns.IS_PENDING to 1,
            ).apply {
                request.mimeType?.takeIf(String::isNotBlank)?.let {
                    put(MediaStore.MediaColumns.MIME_TYPE, it)
                }
                request.takenAtEpochSeconds?.takeIf { it > 0L }?.let { epochSeconds ->
                    put(MediaStore.Images.ImageColumns.DATE_TAKEN, epochSeconds * 1_000L)
                }
            }
            val insertedUri = contentResolver.insert(collection, values)
                ?: throw IOException("Could not create MediaStore entry")
            try {
                val output = contentResolver.openOutputStream(insertedUri)
                    ?: throw IOException("Could not open MediaStore output stream")
                output.use { write(it) }
                contentResolver.update(
                    insertedUri,
                    contentValuesOf(MediaStore.MediaColumns.IS_PENDING to 0),
                    null,
                    null,
                )
                // Normalize to EXTERNAL_CONTENT_URI so the sourceKey matches AndroidMediaStoreReader.
                val id = ContentUris.parseId(insertedUri)
                ContentUris.withAppendedId(collection, id).toString()
            } catch (error: Throwable) {
                runCatching { contentResolver.delete(insertedUri, null, null) }
                throw error
            }
        }

    private companion object {
        const val DOWNLOAD_SUBDIR = "NextGallery"
    }
}

internal fun sanitizeDisplayName(name: String, fallback: String = "media"): String =
    name
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .trim()
        .takeIf { it.isNotEmpty() && it != "." && it != ".." }
        ?: fallback
