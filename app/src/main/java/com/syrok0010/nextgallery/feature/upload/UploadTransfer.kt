package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavHttpException
import com.syrok0010.nextgallery.core.network.dav.DavUploader
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.UploadMode
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import retrofit2.HttpException

/**
 * [selection] is on the server at [path]: uploaded now ([created]) or already there with the same
 * bytes. [path] may be a neighbour name when the original one holds a different file. [fileId] is
 * the server file id when DAV returned it.
 */
internal data class UploadedFile(
    val selection: UploadSelection,
    val path: DavFilePath,
    val created: Boolean,
    val fileId: Long? = null,
)

/**
 * Writes a new timeline file (ADR 0014). One instance serves one pass, so
 * the folder is read from Memories once per pass.
 */
internal class UploadTransfer(
    private val phone: PhoneFiles,
    private val dav: FilesDavClient,
    private val uploader: DavUploader,
    private val memories: MemoriesApiClient,
    private val queue: UploadQueue,
) {
    private var directory: String? = null

    /**
     * The original name in the timeline folder; after a restart its neighbours are checked again.
     * Returns null when no free name is left for a file that differs from the taken ones.
     */
    suspend fun upload(account: AccountCredentials, job: UploadJob, onProgress: (Long, Long) -> Unit): UploadedFile? {
        return try {
            val pinned = job.destination?.let { DavFilePath(account.userId, it) }
                ?: queue.pin(job, DavFilePath.of(account.userId, directory(), job.selection.displayName))
            put(job.id, pinned, job.selection, onProgress)
        } catch (_: SourceUnavailable) {
            throw UploadException(UploadProblem.Source)
        } catch (error: HttpException) {
            throw UploadException(UploadProblem.Http, error.code())
        } catch (error: DavHttpException) {
            val problem = if (error.code == 404 || error.code == 409) UploadProblem.Directory else UploadProblem.Http
            throw UploadException(problem, error.code)
        }
    }

    private suspend fun directory(): String = directory ?: timelineDirectory().also { directory = it }

    private suspend fun timelineDirectory(): String {
        val config = try {
            memories.config()
        } catch (error: HttpException) {
            throw UploadException(UploadProblem.Memories, error.code())
        }
        return uploadDestination(config.timelinePath) ?: throw UploadException(UploadProblem.Timeline)
    }

    private suspend fun put(
        id: String,
        path: DavFilePath,
        selection: UploadSelection,
        onProgress: (Long, Long) -> Unit,
    ): UploadedFile? {
        val length = readSource { phone.originalLength(selection.contentUri) }
        onProgress(0L, length)
        val openLocal = { readSource { phone.openOriginal(selection.contentUri) } }
        return placeUpload(
            dav,
            path,
            selection,
            length,
            create = { target ->
                uploader.upload(
                    target = target,
                    mode = UploadMode.Create,
                    length = length,
                    modifiedAtEpochSeconds = selection.uploadMtimeSeconds(),
                    open = openLocal,
                    mediaType = selection.mimeType?.toMediaTypeOrNull(),
                    uploadId = id,
                    onProgress = onProgress,
                )
            },
            openLocal = openLocal,
        )
    }

    /**
     * The local file can no longer be read. An [IOException], so OkHttp passes it out of the
     * request body unchanged instead of rethrowing it on its dispatcher thread.
     */
    private class SourceUnavailable(cause: Throwable? = null) : IOException(cause)

    /** Turns a file that vanished or lost its permission into [SourceUnavailable]. */
    private inline fun <T> readSource(open: () -> T): T =
        try {
            open()
        } catch (error: IOException) {
            throw SourceUnavailable(error)
        } catch (error: UnsupportedOperationException) {
            throw SourceUnavailable(error)
        } catch (error: SecurityException) {
            throw SourceUnavailable(error)
        }
}
