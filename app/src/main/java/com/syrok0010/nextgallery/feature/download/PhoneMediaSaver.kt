package com.syrok0010.nextgallery.feature.download

import android.content.ContentResolver
import android.content.ContentUris
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.contentValuesOf
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Sink
import okio.sink

internal enum class DownloadMediaKind {
    Image,
    Video,
}

/** Validated display name without path separators or traversal segments. */
@JvmInline
internal value class DownloadDisplayName private constructor(val value: String) {
    companion object {
        fun sanitize(raw: String, fallback: String = "media"): DownloadDisplayName =
            DownloadDisplayName(
                raw
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .trim()
                    .takeIf { it.isNotEmpty() && it != "." && it != ".." }
                    ?: fallback,
            )
    }
}

internal data class DownloadMediaRequest(
    val displayName: DownloadDisplayName,
    val mimeType: String?,
    val kind: DownloadMediaKind,
    val takenAtEpochSeconds: Long?,
)

/**
 * Persists downloaded bytes into the device media library and passes [onSaved] the canonical MediaStore
 * content URI (`content://media/external/.../<id>`) matching the local media indexer.
 */
internal fun interface PhoneMediaSaver {
    suspend fun save(
        request: DownloadMediaRequest,
        onSaved: suspend (String) -> Unit,
        write: suspend (Sink) -> Unit,
    )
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
        onSaved: suspend (String) -> Unit,
        write: suspend (Sink) -> Unit,
    ): Unit =
        withContext(Dispatchers.IO) {
            val insertCollection = when (request.kind) {
                DownloadMediaKind.Image ->
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

                DownloadMediaKind.Video ->
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val canonicalCollection = when (request.kind) {
                DownloadMediaKind.Image -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                DownloadMediaKind.Video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
            val relativePath = when (request.kind) {
                DownloadMediaKind.Image -> "${Environment.DIRECTORY_PICTURES}/$DOWNLOAD_SUBDIR"
                DownloadMediaKind.Video -> "${Environment.DIRECTORY_MOVIES}/$DOWNLOAD_SUBDIR"
            }
            val values = contentValuesOf(
                MediaStore.MediaColumns.DISPLAY_NAME to request.displayName.value,
                MediaStore.MediaColumns.RELATIVE_PATH to relativePath,
                MediaStore.MediaColumns.IS_PENDING to 1,
            ).apply {
                request.mimeType?.takeIf(String::isNotBlank)?.let {
                    put(MediaStore.MediaColumns.MIME_TYPE, it)
                }
                request.takenAtEpochSeconds?.takeIf { it > 0L }?.let { epochSeconds ->
                    put(MediaStore.MediaColumns.DATE_TAKEN, epochSeconds * 1_000L)
                }
            }
            val insertedUri = contentResolver.insert(insertCollection, values)
                ?: throw IOException("Could not create MediaStore entry")
            try {
                val output = contentResolver.openOutputStream(insertedUri)
                    ?: throw IOException("Could not open MediaStore output stream")
                output.sink().use { sink ->
                    write(sink)
                    sink.flush()
                }
                currentCoroutineContext().ensureActive()
                val published = contentResolver.update(
                    insertedUri,
                    contentValuesOf(MediaStore.MediaColumns.IS_PENDING to 0),
                    null,
                    null,
                )
                check(published == 1) { "Could not publish MediaStore entry" }
                // Normalize to EXTERNAL_CONTENT_URI so the sourceKey matches AndroidMediaStoreReader.
                val id = ContentUris.parseId(insertedUri)
                val canonicalUri = ContentUris.withAppendedId(canonicalCollection, id).toString()
                withContext(NonCancellable) { onSaved(canonicalUri) }
            } catch (error: Throwable) {
                runCatching { contentResolver.delete(insertedUri, null, null) }
                throw error
            }
        }

    private companion object {
        const val DOWNLOAD_SUBDIR = "NextGallery"
    }
}
