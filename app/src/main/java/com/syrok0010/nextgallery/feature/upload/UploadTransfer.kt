package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavHttpException
import com.syrok0010.nextgallery.core.network.dav.DavUpload
import com.syrok0010.nextgallery.core.network.dav.DavUploader
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.session.AccountCredentials
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okio.ByteString.Companion.encodeUtf8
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
        val source = PhoneUploadSource(phone, selection)
        val length = source.length()
        onProgress(0L, length)
        return placeUpload(
            dav,
            path,
            selection,
            length,
            create = { target ->
                // Object storage binds a chunked upload directory to its initial Destination;
                // isolate neighbour targets so resumed parts never assemble under another path.
                val uploadId = if (target == path) {
                    id
                } else {
                    val suffix = target.segments
                        .joinToString("/")
                        .encodeUtf8()
                        .sha256()
                        .hex()
                        .take(8)
                    "$id-$suffix"
                }
                uploader.upload(
                    upload = DavUpload(
                        uploadId, target, length, selection.uploadMtimeSeconds(),
                        mediaType = selection.mimeType?.toMediaTypeOrNull(),
                    ),
                    source = source,
                    onProgress = onProgress,
                )
            },
            openLocal = source::open,
        )
    }
}
