package com.syrok0010.nextgallery.feature.images

import com.syrok0010.nextgallery.core.network.bestEffort
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.network.memories.MemoriesPreviewDto
import com.syrok0010.nextgallery.core.network.memories.MemoriesPreviewSpec
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

internal class RemoteImageRepository(
    private val memories: MemoriesApiClient,
    private val diskCache: ThumbnailDiskCache,
) {
    /**
     * Emits each key once its thumbnail is in the cache: cached keys first, then remote ones as
     * the server streams them, then the ones multipreview skipped. A key whose preview could not
     * be loaded or stored is not emitted.
     */
    fun ensureThumbnails(
        credentials: AccountCredentials,
        requestedKeys: List<ThumbnailKey>,
    ): Flow<ThumbnailKey> =
        flow {
            if (requestedKeys.isEmpty()) return@flow

            val keysByFileId = requestedKeys.distinctBy { it.fileId }.associateBy { it.fileId }
            val cachedKeys = withContext(Dispatchers.IO) {
                keysByFileId.values.filter { diskCache.contains(it.coilMemoryCacheKey()) }
            }
            cachedKeys.forEach { emit(it) }
            val cachedFileIds = cachedKeys.mapTo(mutableSetOf()) { it.fileId }
            val missingKeys = keysByFileId.values.filterNot { it.fileId in cachedFileIds }
            if (missingKeys.isEmpty()) return@flow

            suspend fun store(preview: MemoriesPreviewDto): Boolean {
                val key = keysByFileId[preview.fileId] ?: return false
                return withContext(Dispatchers.IO) {
                    diskCache.putBytes(key.coilMemoryCacheKey(), preview.bytes)
                }
            }

            val receivedFileIds = mutableSetOf<Long>()
            memories
                .multipreview(
                    missingKeys.map { MemoriesPreviewSpec(it.fileId, it.width, it.height) },
                ).collect { preview ->
                    receivedFileIds += preview.fileId
                    val key = keysByFileId[preview.fileId]
                    if (store(preview) && key != null) emit(key)
                }
            // Multipreview skips files whose preview the server has not generated yet, e.g. just
            // uploaded ones; the single preview request generates it.
            missingKeys.filterNot { it.fileId in receivedFileIds }.forEach { key ->
                val preview = bestEffort {
                    memories.preview(key.fileId, key.width, key.height)
                }.getOrNull()
                if (preview != null && store(preview)) emit(key)
            }
        }
}
