package com.syrok0010.nextgallery.feature.favorites

import androidx.annotation.MainThread
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.library.FavoriteChanges
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.timeline.remote.MemoriesFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/** One session-owned batch. A failed file must not roll back its successful neighbours. */
internal class CloudFavorites(
    private val library: MediaLibraryIndex,
    private val changes: FavoriteChanges,
    private val writer: FavoriteWriter,
    private val scope: CoroutineScope,
) {
    private val mutablePending = MutableStateFlow<Set<Long>>(emptySet())
    val pending = mutablePending.asStateFlow()
    private val mutableFailed = MutableStateFlow(false)
    val failed = mutableFailed.asStateFlow()

    fun dismissFailure() {
        mutableFailed.value = false
    }

    @MainThread
    fun set(items: List<MediaItem>, favorite: Boolean): Boolean {
        val known = library.state.value
        val ids = items.mapNotNullTo(mutableSetOf()) { item ->
            val current = known[item.mediaId] ?: return@mapNotNullTo null
            current.remoteFileId?.takeIf {
                it == item.remoteFileId && current.isFavorite != favorite && it !in pending.value
            }
        }
        if (ids.isEmpty()) return false
        mutablePending.value += ids
        scope.launch {
            val confirmed = mutableSetOf<Long>()
            try {
                changes.start(ids, favorite)
                for (batch in ids.chunked(PARALLEL_WRITES)) {
                    val results = batch.map { id -> async { write(id, favorite) } }.awaitAll()
                    confirmed.addAll(results.filterNotNull())
                }
            } finally {
                withContext(NonCancellable) {
                    changes.finish(ids, confirmed, favorite)
                    mutablePending.value -= ids
                }
            }
            if (confirmed.size != ids.size) mutableFailed.value = true
        }
        return true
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
