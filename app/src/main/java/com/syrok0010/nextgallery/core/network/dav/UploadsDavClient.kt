package com.syrok0010.nextgallery.core.network.dav

import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.InputStream
import okhttp3.HttpUrl
import okhttp3.RequestBody

/**
 * Nextcloud chunked upload under `remote.php/dav/uploads/{user}/{id}`. Parts stored there outlive
 * a dropped connection; [finish] assembles them into the target file. The server deletes an upload
 * nobody touched for a day. Unexpected statuses fail with [DavHttpException].
 */
class UploadsDavClient(
    private val transport: NextcloudTransport,
    private val credentials: AccountCredentials,
) {
    /** Sizes of the stored parts by number; null when the upload does not exist. */
    suspend fun parts(id: String): Map<Int, Long>? =
        transport.propfind(credentials, uploadUrl(id), depth = 1, ::storedParts)

    /** Object storage needs the destination up front and on every part. */
    internal suspend fun start(upload: DavUpload) {
        val headers = mapOf("Destination" to upload.destination())
        val response = transport.dav(credentials, MKCOL, headers) { uploadUrl(upload.id) }
        // An existing directory is reusable only for the corresponding journalled job.
        if (response.code == 405 && upload.mode == UploadMode.Create) return
        if (!response.isSuccessful) response.unexpected(MKCOL)
    }

    /** Returns false when the upload is gone. */
    internal suspend fun putPart(upload: DavUpload, number: Int, body: RequestBody): Boolean {
        val headers = mapOf(
            "Destination" to upload.destination(),
            "OC-Total-Length" to upload.length.toString(),
        )
        val response = transport.dav(credentials, PUT, headers, body) {
            uploadUrl(upload.id, number.toString())
        }
        return when {
            response.isSuccessful -> true

            // 412: object storage lost the state of the upload.
            response.code == 404 || response.code == 412 -> false

            else -> response.unexpected(PUT)
        }
    }

    /** A missing upload must start over. A failed destination condition is a conflict. */
    internal suspend fun finish(upload: DavUpload): WriteFileResult? {
        val destination = upload.destination()
        val headers = buildMap {
            put("Destination", destination)
            put("OC-Total-Length", upload.length.toString())
            when (val mode = upload.mode) {
                UploadMode.Create -> put("Overwrite", "F")

                is UploadMode.Replace -> {
                    // If-Match would protect uploads/{id}/.file. Bind the ETag to Destination.
                    put("If", "<$destination> ([\"${mode.expectedETag}\"])")
                    put("Overwrite", "T")
                }
            }
            ocMtime(upload.modifiedAtEpochSeconds)?.let { put("X-OC-Mtime", it) }
        }
        val response = transport.dav(
            credentials,
            MOVE,
            headers,
            readTimeoutMillis = LONG_DAV_READ_TIMEOUT_MILLIS,
        ) { uploadUrl(upload.id, ".file") }
        return if (response.code == 404) null else response.writeResult(MOVE, upload.mode)
    }

    /** Drops the upload and its parts; a missing one is already dropped. */
    suspend fun cancel(id: String) {
        val response = transport.dav(credentials, DELETE) { uploadUrl(id) }
        if (!response.isSuccessful && response.code != 404) response.unexpected(DELETE)
    }

    private fun DavUpload.destination() = target.url(credentials.serverUrl).toString()

    private fun uploadUrl(id: String, child: String? = null): HttpUrl =
        davRoot(credentials.serverUrl)
            .addPathSegment("uploads")
            .addPathSegment(credentials.userId)
            .addPathSegment(id)
            .apply { child?.let(::addPathSegment) }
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
