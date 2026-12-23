package com.syrok0010.nextgallery.feature.favorites

import com.syrok0010.nextgallery.core.network.bestEffort
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.timeline.remote.MemoriesFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal fun interface FavoriteWriter {
    suspend fun set(fileId: Long, favorite: Boolean)
}

internal class MemoriesFavoriteWriter(
    private val credentials: AccountCredentials,
    private val files: MemoriesFiles,
    private val dav: FilesDavClient,
) : FavoriteWriter {
    override suspend fun set(fileId: Long, favorite: Boolean) {
        val file = files.file(fileId)
        require(file.id == fileId && file.owner == credentials.userId && file.canUpdate)
        val path = DavFilePath.of(credentials.userId, file.path)
        require(path.name == file.name)
        dav.setFavorite(path, fileId, requireNotNull(file.etag), favorite)
    }
}

internal class CloudFavorites(
    private val writer: FavoriteWriter,
    private val publish: (Set<Long>, Boolean) -> Unit,
    private val cache: suspend (Set<Long>, Boolean) -> Unit,
) {
    /** Publish only confirmed writes. A failed file does not prevent the rest of the selection. */
    suspend fun set(fileIds: Set<Long>, favorite: Boolean): Boolean =
        coroutineScope {
            val confirmed = mutableSetOf<Long>()
            for (batch in fileIds.chunked(PARALLEL_WRITES)) {
                val written = batch.map { id -> async { write(id, favorite) } }.awaitAll()
                confirmed.addAll(written.filterNotNull())
            }
            if (confirmed.isNotEmpty()) {
                publish(confirmed, favorite)
                bestEffort { cache(confirmed, favorite) }
            }
            confirmed.size == fileIds.size
        }

    private suspend fun write(id: Long, favorite: Boolean): Long? =
        try {
            writer.set(id, favorite)
            id
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private companion object {
        const val PARALLEL_WRITES = 4
    }
}
