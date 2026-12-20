package com.syrok0010.nextgallery.core.network.dav

import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.network.awaitUse
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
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
            read = ::fileProperties,
        )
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

    /** Check the path still names this file before pinning the write to its ETag. */
    suspend fun setFavorite(file: DavFilePath, fileId: Long, etag: String, favorite: Boolean) =
        withContext(Dispatchers.IO) {
            val account = credentials()
            require(file.user == account.userId && fileId > 0 && etag.isNotBlank())
            require(file.segments.none { it == "." || it == ".." })
            val url = file.url(account.serverUrl)
            val actualId = transport.propfind(
                account,
                url,
                depth = 0,
                read = { body -> confirmedProperty(body, url, FileProps::fileId) },
                client = transport.strictClient,
            )
            if (actualId?.toLongOrNull() != fileId) throw IOException("DAV file identity changed")

            val update = PropertyUpdate(SetProperties(FavoriteProperty(if (favorite) 1 else 0)))
            val request = transport
                .authenticatedRequestBuilder(
                    account,
                    url.toString(),
                    "application/xml",
                ).method(PROPPATCH, encodeDav(update).toRequestBody(XML_MEDIA_TYPE.toMediaType()))
                .header("If-Match", "\"$etag\"")
                .build()
            transport.strictClient.newCall(request).awaitUse { response ->
                if (response.code != 207) throw DavHttpException(response.code, PROPPATCH)
                response.body.byteStream().use { confirmedProperty(it, url, FileProps::favorite) }
            }
            Unit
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
        const val PROPPATCH = "PROPPATCH"
        const val PUT = "PUT"
        const val GET = "GET"
        const val DELETE = "DELETE"
        const val SEARCH = "SEARCH"
        const val XML_MEDIA_TYPE = "application/xml; charset=utf-8"
    }
}

enum class DeleteFileResult { Deleted, Missing, Conflict }

/** Values from one successful `propstat`; each is null when the server did not return it. */
data class DavFileProperties(val size: Long?, val fileId: Long?, val etag: String?)

sealed interface ReadFileResult<out T> {
    data class Read<T>(val value: T) : ReadFileResult<T>

    /** The file no longer has the requested ETag or is gone. */
    data object Changed : ReadFileResult<Nothing>
}

/** Reads the first successful `propstat` of a multistatus body. */
internal fun fileProperties(body: InputStream): DavFileProperties {
    val found = withMultistatusResponses(body) { responses ->
        responses.firstOrNull()?.propstats?.firstOrNull(PropStat::found)?.prop
    }
    return DavFileProperties(
        size = found?.size?.trim()?.toLongOrNull(),
        fileId = found?.fileId?.trim()?.toLongOrNull()?.takeIf { it > 0L },
        // getetag is a quoted entity tag; If-Match adds the quotes back.
        etag = found?.etag?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() },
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

/** A successful PROPPATCH may return an empty property. Only its presence and status matter. */
private fun confirmedProperty(
    body: InputStream,
    url: HttpUrl,
    property: (FileProps) -> String?,
): String {
    val response = decodeMultistatus(body).responses.singleOrNull()
        ?: throw IOException("Expected one DAV response")
    val actual = response.href.takeIf { it.isNotBlank() }?.let(url::resolve)
    if (actual == null ||
        actual.scheme != url.scheme ||
        actual.host != url.host ||
        actual.port != url.port ||
        actual.pathSegments != url.pathSegments ||
        actual.query != null ||
        actual.fragment != null
    ) {
        throw IOException("Unexpected DAV resource")
    }
    val stat = response.propstats.singleOrNull { property(it.prop) != null }
    if (stat?.found != true) throw IOException("DAV property not confirmed")
    return requireNotNull(property(stat.prop))
}
