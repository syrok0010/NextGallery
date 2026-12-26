package com.syrok0010.nextgallery.core.network.dav

import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.network.awaitUse
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

sealed interface CreateFileResult {
    /** [fileId] comes from `OC-FileId`; null when the server omits it. */
    data class Created(val fileId: Long?) : CreateFileResult

    data object AlreadyExists : CreateFileResult
}

/**
 * User files under `remote.php/dav/files/{user}`. Each call reads [credentials] once. Statuses
 * without a result here fail with [DavHttpException].
 */
class FilesDavClient(
    private val transport: NextcloudTransport,
    private val credentials: () -> AccountCredentials,
) {
    /**
     * PUT with `If-None-Match: *`: an existing file is reported, never overwritten. Sends
     * `X-OC-Mtime` when [modifiedAtEpochSeconds] is above [MIN_OC_MTIME_SECONDS].
     */
    suspend fun createFile(
        file: DavFilePath,
        body: RequestBody,
        modifiedAtEpochSeconds: Long? = null,
    ): CreateFileResult {
        val headers = buildMap {
            put("If-None-Match", "*")
            ocMtime(modifiedAtEpochSeconds)?.let { put("X-OC-Mtime", it) }
        }
        val response = transport.dav(credentials(), PUT, headers, body) {
            file.url(it)
        }
        return when {
            response.isSuccessful -> CreateFileResult.Created(
                ocFileId(response.header("OC-FileId")),
            )

            response.code == 412 -> CreateFileResult.AlreadyExists

            else -> response.unexpected(PUT)
        }
    }

    /** `PROPFIND Depth: 0` of the file; null when it is missing. */
    suspend fun properties(file: DavFilePath): DavFileProperties? {
        val credentials = credentials()
        return transport.propfind(
            credentials,
            file.url(credentials.serverUrl),
            depth = 0,
            ::fileProperties,
        )
    }

    /** Verification requires a strong entity tag and explicitly asks for stored checksums. */
    internal suspend fun verificationProperties(file: DavFilePath): DavFileProperties? {
        val account = credentials()
        return transport.propfind(
            account,
            file.url(account.serverUrl),
            depth = 0,
            read = { fileProperties(it, forVerification = true) },
            properties = RequestedFileProps(checksums = Requested),
        )
    }

    /**
     * Ask Nextcloud to read the file and persist its SHA-256. A null value means that the
     * extension is unavailable or did not supply a usable digest. Never infer one from PROPFIND.
     */
    suspend fun recalculateSha256(file: DavFilePath, etag: String): ReadFileResult<String?> {
        val account = credentials()
        val options = transport.dav(account, "OPTIONS") { file.url(it) }
        val supported = options.isSuccessful &&
            options.headers("DAV").any { header ->
                header.split(',').any { it.trim() == "nextcloud-checksum-update" }
            }
        if (!supported) return ReadFileResult.Read(null)

        val response = try {
            transport.dav(
                account,
                "PATCH",
                mapOf("X-Recalculate-Hash" to "sha256", "If-Match" to "\"$etag\""),
                ByteArray(0).toRequestBody(),
            ) { file.url(it) }
        } catch (_: SocketTimeoutException) {
            // Reading a large video on the server may exceed the read timeout on every retry.
            currentCoroutineContext().ensureActive()
            return ReadFileResult.Read(null)
        }
        return when (response.code) {
            404, 412 -> ReadFileResult.Changed

            204 -> ReadFileResult.Read(
                response.headers("OC-Checksum").singleOrNull()?.let(::sha256),
            )

            else -> ReadFileResult.Read(null)
        }
    }

    /**
     * `SEARCH` for the file with [fileId] in the user's files; null when none has it. Nextcloud
     * answers from its file cache, so a fresh upload is found before Memories indexes it.
     */
    suspend fun findFile(fileId: Long): DavFilePath? =
        withContext(Dispatchers.IO) {
            val credentials = credentials()
            val user = credentials.userId
            val request = transport
                .authenticatedRequestBuilder(
                    credentials,
                    davRoot(credentials.serverUrl).addPathSegment("").build().toString(),
                    accept = "application/xml",
                ).method(
                    SEARCH,
                    encodeDav(SearchRequest.fileId(user, fileId))
                        .toRequestBody(XML_MEDIA_TYPE.toMediaType()),
                ).build()
            val filesRoot = davRoot(credentials.serverUrl)
                .addPathSegment("files")
                .addPathSegment(user)
                .build()
            transport.baseClient.newCall(request).awaitUse { response ->
                if (response.code != 207) throw DavHttpException(response.code, SEARCH)
                val body = response.body.byteStream()
                body.use {
                    withMultistatusResponses(
                        it,
                    ) { foundFile(it, fileId, request.url, filesRoot, user) }
                }
            }
        }

    /**
     * Streams the file to [read] only while it still has [etag], so the bytes belong to the version
     * whose properties were read. Returns [ReadFileResult.Changed] once the file was replaced or
     * removed.
     */
    suspend fun <T> readFile(
        file: DavFilePath,
        etag: String?,
        read: suspend (InputStream) -> T,
    ): ReadFileResult<T> =
        withContext(Dispatchers.IO) {
            val credentials = credentials()
            val request = transport
                .authenticatedRequestBuilder(
                    credentials,
                    file.url(credentials.serverUrl).toString(),
                    accept = "*/*",
                ).get()
                .apply { etag?.let { header("If-Match", "\"$it\"") } }
                .build()
            transport.baseClient.newCall(request).awaitUse { response ->
                when {
                    response.isSuccessful -> ReadFileResult.Read(
                        response.body.byteStream().use {
                            read(
                                it,
                            )
                        },
                    )

                    response.code == 404 || response.code == 412 -> ReadFileResult.Changed

                    else -> throw DavHttpException(response.code, GET)
                }
            }
        }

    /** Moves a file to the Nextcloud trash, pinning the path to the looked-up ETag when present. */
    suspend fun deleteFile(file: DavFilePath, etag: String? = null): DeleteFileResult {
        val headers = etag?.let { mapOf("If-Match" to "\"$it\"") }.orEmpty()
        val response = transport.dav(credentials(), DELETE, headers) { file.url(it) }
        return when {
            response.isSuccessful -> DeleteFileResult.Deleted
            response.code == 404 -> DeleteFileResult.Missing
            response.code == 412 -> DeleteFileResult.Conflict
            else -> response.unexpected(DELETE)
        }
    }

    private companion object {
        const val PUT = "PUT"
        const val GET = "GET"
        const val DELETE = "DELETE"
        const val SEARCH = "SEARCH"
        const val XML_MEDIA_TYPE = "application/xml; charset=utf-8"
    }
}

enum class DeleteFileResult { Deleted, Missing, Conflict }

/** Values from one successful `propstat`; each is null when the server did not return it. */
data class DavFileProperties(
    val size: Long?,
    val fileId: Long?,
    val etag: String?,
    /** This may have been supplied by the uploader, even when it is well formed. */
    val sha256: String? = null,
)

private val STRONG_ETAG = Regex("\"([!#-~]+)\"")
private val SHA256 = Regex("SHA256:([a-fA-F0-9]{64})", RegexOption.IGNORE_CASE)

private fun sha256(value: String): String? =
    SHA256.matchEntire(value.trim())?.groupValues?.get(1)?.lowercase()

sealed interface ReadFileResult<out T> {
    data class Read<T>(val value: T) : ReadFileResult<T>

    /** The file no longer has the requested ETag or is gone. */
    data object Changed : ReadFileResult<Nothing>
}

/** Reads the first successful `propstat` of a multistatus body. */
internal fun fileProperties(
    body: InputStream,
    forVerification: Boolean = false,
): DavFileProperties {
    val found = withMultistatusResponses(body) { responses ->
        responses.firstOrNull()?.propstats?.firstOrNull(PropStat::found)?.prop
    }
    return DavFileProperties(
        size = found?.size?.trim()?.toLongOrNull(),
        fileId = found?.fileId?.trim()?.toLongOrNull()?.takeIf { it > 0L },
        // getetag is a quoted entity tag; If-Match adds the quotes back.
        etag = found?.etag?.trim()?.let {
            if (forVerification) {
                STRONG_ETAG.matchEntire(it)?.groupValues?.get(1)
            } else {
                it.removeSurrounding("\"").takeIf(String::isNotEmpty)
            }
        },
        sha256 = found?.checksums?.values?.mapNotNull(::sha256)?.singleOrNull(),
    )
}

/**
 * Path of the response that reports [fileId] as found. Its `href` is resolved against the request
 * [base] and must lie under [filesRoot], the user's files collection.
 */
private fun foundFile(
    responses: Sequence<MultistatusResponse>,
    fileId: Long,
    base: HttpUrl,
    filesRoot: HttpUrl,
    user: String,
): DavFilePath? {
    val prefix = filesRoot.pathSegments.filter(String::isNotEmpty)
    return responses.firstNotNullOfOrNull { response ->
        val id = response.propstats.firstOrNull(PropStat::found)?.prop?.fileId?.trim()
        val segments = base.resolve(response.href.trim())?.pathSegments?.filter(String::isNotEmpty)
        if (id?.toLongOrNull() != fileId || segments == null) return@firstNotNullOfOrNull null
        segments
            .takeIf { it.size > prefix.size && it.subList(0, prefix.size) == prefix }
            ?.let { DavFilePath(user, it.drop(prefix.size)) }
    }
}

/**
 * File id from the `OC-FileId` response header: the id zero-padded to eight digits, followed by
 * the instance id, which always starts with "oc".
 */
internal fun ocFileId(header: String?): Long? =
    header
        ?.takeWhile(Char::isDigit)
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
