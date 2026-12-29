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
            ::fileProperties,
        )
    }

    /** Only the response to this conditional PATCH can vouch for a SHA-256. */
    internal suspend fun recalculateSha256(
        file: DavFilePath,
        etag: String,
    ): ReadFileResult<String?> {
        val response = transport.dav(
            credentials(),
            "PATCH",
            mapOf("X-Recalculate-Hash" to "sha256", "If-Match" to "\"$etag\""),
            ByteArray(0).toRequestBody(),
        ) { file.url(it) }
        return when (response.code) {
            404, 412 -> ReadFileResult.Changed

            204 -> ReadFileResult.Read(
                response.headers("OC-Checksum").singleOrNull()?.let(::sha256),
            )

            401, 429, in 500..599 -> response.unexpected("PATCH")

            else -> ReadFileResult.Read(null)
        }
    }

    /**
     * `SEARCH` for the file with [fileId] in the user's files; null when none has it. Nextcloud
     * answers from its file cache, so a fresh upload is found before Memories indexes it.
     */
    suspend fun findFile(fileId: Long): DavFilePath? = findFiles(listOf(fileId))[fileId]?.path

    /** Bound the number of OR terms per SEARCH independently of Android's request size. */
    internal suspend fun findFiles(ids: Collection<Long>): Map<Long, DavFile> =
        buildMap {
            for (group in ids.distinct().chunked(100)) putAll(search(group.toSet()))
        }

    private suspend fun search(ids: Set<Long>): Map<Long, DavFile> =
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
                    encodeDav(SearchRequest.files(user, ids))
                        .toRequestBody(XML_MEDIA_TYPE.toMediaType()),
                ).build()
            transport.baseClient.newCall(request).awaitUse { response ->
                if (response.code != 207) throw DavHttpException(response.code, SEARCH)
                response.body.byteStream().use { body ->
                    withMultistatusResponses(body) { responses ->
                        parseSearchResults(responses, ids, request.url, user)
                    }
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
data class DavFileProperties(val size: Long?, val fileId: Long?, val etag: String?)

internal data class DavFile(val path: DavFilePath, val properties: DavFileProperties)

private val STRONG_ETAG = Regex("\"([!#-~]+)\"")
private val SHA256 = Regex("SHA256:([a-fA-F0-9]{64})", RegexOption.IGNORE_CASE)

private fun strongEtag(value: String?): String? =
    value?.trim()?.let { STRONG_ETAG.matchEntire(it)?.groupValues?.get(1) }

private fun sha256(value: String): String? =
    SHA256.matchEntire(value.trim())?.groupValues?.get(1)?.lowercase()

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
        etag = found?.etag?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() },
    )
}

private fun parseSearchResults(
    responses: Sequence<MultistatusResponse>,
    ids: Set<Long>,
    davRoot: HttpUrl,
    user: String,
): Map<Long, DavFile> {
    val prefix = davRoot.pathSegments.filter(String::isNotEmpty) + listOf("files", user)

    fun parseFile(response: MultistatusResponse): Pair<Long, DavFile>? {
        val props = response.propstats.firstOrNull(PropStat::found)?.prop ?: return null
        val id = props.fileId?.trim()?.toLongOrNull() ?: return null
        if (id <= 0 || id !in ids) return null

        val url = davRoot.resolve(response.href.trim()) ?: return null
        val parts = url.pathSegments.filter(String::isNotEmpty)
        if (parts.size <= prefix.size || parts.take(prefix.size) != prefix) return null

        val path = DavFilePath(user, parts.drop(prefix.size))
        val size = props.size?.trim()?.toLongOrNull()
        return id to DavFile(path, DavFileProperties(size, id, strongEtag(props.etag)))
    }

    return responses
        .mapNotNull(::parseFile)
        // A file can be mounted at several paths with different permissions.
        .groupBy { (id, _) -> id }
        .values
        .mapNotNull { matches -> matches.singleOrNull() }
        .toMap()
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
