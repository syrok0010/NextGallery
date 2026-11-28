package com.syrok0010.nextgallery.feature.download

import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import java.io.InputStream

/** Streams the original remote file for a Memories file id. */
internal interface RemoteMediaStream {
    suspend fun <T> stream(
        fileId: Long,
        read: suspend (body: InputStream, contentLength: Long, contentType: String?) -> T,
    ): T
}

internal class MemoriesRemoteMediaStream(private val memories: MemoriesApiClient) :
    RemoteMediaStream {
    override suspend fun <T> stream(
        fileId: Long,
        read: suspend (body: InputStream, contentLength: Long, contentType: String?) -> T,
    ): T = memories.stream(fileId, read)
}
