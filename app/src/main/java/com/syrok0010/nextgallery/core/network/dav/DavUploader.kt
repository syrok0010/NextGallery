package com.syrok0010.nextgallery.core.network.dav

import com.syrok0010.nextgallery.core.network.capabilities.NextcloudCapabilitiesClient
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import okhttp3.MediaType
import okhttp3.RequestBody

internal sealed interface UploadMode {
    data object Create : UploadMode
    data class Replace(val expectedETag: String) : UploadMode
}

internal data class DavUpload(
    val id: String,
    val target: DavFilePath,
    val length: Long,
    val modifiedAtEpochSeconds: Long?,
    val mode: UploadMode = UploadMode.Create,
    val mediaType: MediaType? = null,
)

internal interface UploadSource {
    fun open(): InputStream

    /** Throw [IOException] if the stored parts can no longer be assembled safely. */
    fun checkUnchanged()
}

internal sealed interface WriteFileResult {
    data class Written(val fileId: Long?) : WriteFileResult
    data object Conflict : WriteFileResult
}

internal fun DavResponse.writeResult(method: String, mode: UploadMode): WriteFileResult =
    when {
        code == 412 -> WriteFileResult.Conflict
        mode is UploadMode.Replace && code != 200 && code != 204 -> unexpected(method)
        isSuccessful -> WriteFileResult.Written(ocFileId(header("OC-FileId")))
        else -> unexpected(method)
    }

/** Both creation and replacement use the server's part size and report whole-file progress. */
internal class DavUploader(
    private val files: FilesDavClient,
    private val uploads: UploadsDavClient,
    private val capabilities: NextcloudCapabilitiesClient,
) {
    private var partSize: Long? = null

    suspend fun upload(
        upload: DavUpload,
        source: UploadSource,
        onProgress: (Long, Long) -> Unit,
    ): WriteFileResult {
        val length = upload.length
        val mode = upload.mode
        val size = if (length > 0) serverPartSize() else 0L
        fun body(offset: Long, count: Long) =
            UploadRequestBody(
                count,
                upload.mediaType,
                source::open,
                offset,
            ) { sent -> onProgress(offset + sent, length) }
        if (size <= 0 || (mode == UploadMode.Create && length <= size)) {
            return files.putFile(
                upload.target,
                body(0, length),
                upload.modifiedAtEpochSeconds,
                mode,
            )
        }
        // SabreDAV ends an If-header ETag at ']'. Never send a condition it could ignore.
        if (mode is UploadMode.Replace && ']' in mode.expectedETag) {
            throw IllegalArgumentException("Unsupported destination ETag")
        }
        sendParts(upload, size, ::body)
        onProgress(length, length)
        // Even a resumed upload with no missing parts must validate the original before MOVE.
        try {
            source.checkUnchanged()
        } catch (error: IOException) {
            cancelQuietly(upload.id)
            throw error
        }
        currentCoroutineContext().ensureActive()
        val result = uploads.finish(upload)
        if (result !is WriteFileResult.Written) cancelQuietly(upload.id)
        return result ?: lostUpload()
    }

    /** Reuse stored parts only if their sizes match the current layout. */
    private suspend fun sendParts(
        upload: DavUpload,
        partSize: Long,
        part: (offset: Long, size: Long) -> RequestBody,
    ) {
        val length = upload.length
        require(length > 0L && partSize > 0L)
        val count = ((length + partSize - 1) / partSize).toInt()
        fun size(number: Int) = minOf(partSize, length - (number - 1) * partSize)
        val listed = uploads.parts(upload.id)
        fun sameLayout(parts: Map<Int, Long>) =
            parts.all { (number, bytes) -> number in 1..count && bytes == size(number) }
        val stored = if (listed != null && sameLayout(listed)) {
            listed
        } else {
            if (listed != null) uploads.cancel(upload.id)
            uploads.start(upload)
            emptyMap()
        }

        // A transport failure leaves the parts available for the same job.
        for (number in 1..count) {
            if (stored[number] == size(number)) continue
            val body = part((number - 1) * partSize, size(number))
            if (!uploads.putPart(upload, number, body)) {
                cancelQuietly(upload.id)
                lostUpload()
            }
        }
    }

    private suspend fun cancelQuietly(id: String) {
        try {
            uploads.cancel(id)
        } catch (_: IOException) {
            // Cleanup failure must not replace Conflict or a changed original with a retry.
            currentCoroutineContext().ensureActive()
        }
    }

    // With object storage a lost upload can leave its directory behind. Drop it before retry.
    private fun lostUpload(): Nothing = throw IOException("The server lost the upload")

    private suspend fun serverPartSize(): Long {
        partSize?.let { return it }
        val size = try {
            capabilities.capabilities().files?.chunkedUpload?.maxSize ?: DEFAULT_PART_SIZE
        } catch (e: SerializationException) {
            throw IOException("Invalid upload capabilities", e)
        }
        partSize = size
        return size
    }
}

private const val DEFAULT_PART_SIZE = 100L * 1024 * 1024
