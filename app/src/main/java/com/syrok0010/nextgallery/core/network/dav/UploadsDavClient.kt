package com.syrok0010.nextgallery.core.network.dav

import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.InputStream
import okhttp3.HttpUrl
import okhttp3.RequestBody

/**
 * Nextcloud chunked upload under `remote.php/dav/uploads/{user}/{id}`. Parts stored there outlive
 * a dropped connection; [finish] assembles them into the target file. The server deletes an upload
 * nobody touched for a day. Each call reads [credentials] once; statuses without a result here
 * fail with [DavHttpException].
 */
class UploadsDavClient(
    private val transport: NextcloudTransport,
    private val credentials: () -> AccountCredentials,
) {
    /** Sizes of the stored parts by number; null when the upload does not exist. */
    suspend fun parts(id: String): Map<Int, Long>? {
        val credentials = credentials()
        return transport.propfind(credentials, upload(credentials, id), depth = 1, ::storedParts)
    }

    /**
     * `MKCOL`. Object storage writes the parts straight into [target], so it has to be named
     * up front and on every part.
     */
    internal suspend fun start(id: String, target: DavFilePath, mode: UploadMode) {
        val response = send(MKCOL, id, target)
        // An existing directory is reusable only for the corresponding journalled job.
        if (response.code == 405 && mode == UploadMode.Create) return
        if (!response.isSuccessful) response.unexpected(MKCOL)
    }

    /** Stores part [number] of a file of [total] bytes; false when the upload is gone. */
    suspend fun putPart(
        id: String,
        number: Int,
        target: DavFilePath,
        total: Long,
        body: RequestBody,
    ): Boolean {
        val response = send(PUT, id, target, number.toString(), total, body)
        return when {
            response.isSuccessful -> true

            // 412: object storage lost the state of the upload.
            response.code == 404 || response.code == 412 -> false

            else -> response.unexpected(PUT)
        }
    }

    /** A missing upload must start over. A failed destination condition is a conflict. */
    internal suspend fun finish(
        id: String,
        target: DavFilePath,
        total: Long,
        modifiedAtEpochSeconds: Long?,
        mode: UploadMode,
    ): WriteFileResult? {
        val response = send(
            MOVE,
            id,
            target,
            ".file",
            total,
            mode = mode,
            modifiedAtEpochSeconds = modifiedAtEpochSeconds,
        )
        return if (response.code == 404) null else response.writeResult(MOVE, mode)
    }

    /** Drops the upload and its parts; a missing one is already dropped. */
    suspend fun cancel(id: String) {
        val credentials = credentials()
        val response = transport.dav(credentials, DELETE) { upload(credentials, id) }
        if (!response.isSuccessful && response.code != 404) response.unexpected(DELETE)
    }

    private suspend fun send(
        method: String,
        id: String,
        target: DavFilePath,
        child: String? = null,
        total: Long? = null,
        body: RequestBody? = null,
        mode: UploadMode? = null,
        modifiedAtEpochSeconds: Long? = null,
    ): DavResponse {
        val credentials = credentials()
        val headers = buildMap {
            val destination = target.url(credentials.serverUrl).toString()
            put("Destination", destination)
            total?.let { put("OC-Total-Length", it.toString()) }
            when (mode) {
                null -> Unit

                UploadMode.Create -> put("Overwrite", "F")

                is UploadMode.Replace -> {
                    // If-Match would protect uploads/{id}/.file. Bind the ETag to Destination.
                    put("If", "<$destination> ([\"${mode.expectedETag}\"])")
                    put("Overwrite", "T")
                }
            }
            ocMtime(modifiedAtEpochSeconds)?.let { put("X-OC-Mtime", it) }
        }
        return transport.dav(credentials, method, headers, body) {
            upload(credentials, id).newBuilder().apply { child?.let(::addPathSegment) }.build()
        }
    }

    private fun upload(credentials: AccountCredentials, id: String): HttpUrl =
        davRoot(credentials.serverUrl)
            .addPathSegment("uploads")
            .addPathSegment(credentials.userId)
            .addPathSegment(id)
            .build()

    private companion object {
        const val MKCOL = "MKCOL"
        const val PUT = "PUT"
        const val MOVE = "MOVE"
        const val DELETE = "DELETE"
    }
}

/** Numbered children with a size; the collection itself and `.file` are not parts. */
internal fun storedParts(body: InputStream): Map<Int, Long> =
    withMultistatusResponses(body) { responses ->
        responses
            .mapNotNull { response ->
                val number = response.href.trim().trimEnd('/').substringAfterLast('/').toIntOrNull()
                val size = response.propstats
                    .firstOrNull(
                        PropStat::found,
                    )?.prop
                    ?.size
                    ?.trim()
                    ?.toLongOrNull()
                if (number != null && size != null) number to size else null
            }.toMap()
    }
