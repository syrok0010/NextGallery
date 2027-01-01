package com.syrok0010.nextgallery.core.network.dav

import com.syrok0010.nextgallery.core.network.capabilities.NextcloudCapabilitiesClient
import java.io.IOException
import java.io.InputStream
import kotlinx.serialization.SerializationException
import okhttp3.MediaType

internal sealed interface UploadMode {
    data object Create : UploadMode
    data class Replace(val expectedETag: String) : UploadMode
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
        target: DavFilePath,
        mode: UploadMode,
        length: Long,
        modifiedAtEpochSeconds: Long?,
        open: () -> InputStream,
        mediaType: MediaType? = null,
        uploadId: String,
        beforeAssembly: () -> Unit = {},
        onProgress: (Long, Long) -> Unit,
    ): WriteFileResult {
        val size = if (length > 0) serverPartSize() else 0L
        fun body(offset: Long, count: Long) =
            UploadRequestBody(
                count,
                mediaType,
                open,
                offset,
            ) { sent -> onProgress(offset + sent, length) }
        if (size <= 0 || (mode == UploadMode.Create && length <= size)) {
            return files.putFile(
                target,
                body(0, length),
                modifiedAtEpochSeconds,
                mode,
            )
        }
        // SabreDAV ends an If-header ETag at ']'. Never send a condition it could ignore.
        if (mode is UploadMode.Replace && ']' in mode.expectedETag) {
            throw IllegalArgumentException("Unsupported destination ETag")
        }
        return uploadInParts(
            uploads,
            uploadId,
            target,
            length,
            size,
            ::body,
            modifiedAtEpochSeconds,
            mode,
        ) {
            onProgress(length, length)
            beforeAssembly()
        }
    }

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
