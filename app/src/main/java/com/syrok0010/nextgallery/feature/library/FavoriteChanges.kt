package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.network.bestEffort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Only edited files need an override across library publications. A read started before
 * the write settled cannot overwrite the edit (or its rollback) in the index or in Room.
 * Network calls never hold the cache lock.
 */
internal class FavoriteChanges(
    private val library: MediaLibraryIndex,
    private val cache: suspend (Map<Long, Boolean>) -> Unit,
) {
    private val mutex = Mutex()
    private val edits = mutableMapOf<Long, Edit>()
    private data class Edit(val favorite: Boolean, val settledAt: Long? = null)

    @Volatile
    var revision = 0L
        private set

    suspend fun start(ids: Set<Long>, favorite: Boolean) {
        mutex.withLock {
            ids.forEach { edits[it] = Edit(favorite) }
            publish()
            bestEffort { cache(ids.associateWith { favorite }) }
        }
    }

    suspend fun finish(ids: Set<Long>, confirmed: Set<Long>, favorite: Boolean) =
        mutex.withLock {
            val failed = ids - confirmed
            revision++
            ids.forEach { edits[it] = Edit(if (it in confirmed) favorite else !favorite, revision) }
            if (failed.isNotEmpty()) {
                publish()
                bestEffort { cache(failed.associateWith { !favorite }) }
            }
        }

    suspend fun <T> reconcile(
        readRevision: Long,
        items: List<MediaItem>,
        save: suspend (List<MediaItem>) -> T,
    ): T =
        mutex.withLock {
            if (edits.isEmpty()) return@withLock save(items)
            var changed = false
            val corrected = items.map { item ->
                val id = item.remoteFileId ?: return@map item
                val edit = edits[id] ?: return@map item
                if (edit.favorite == item.isFavorite) return@map item
                if (edit.settledAt == null || edit.settledAt > readRevision) {
                    item.copy(isFavorite = edit.favorite)
                } else {
                    edits[id] = edit.copy(favorite = item.isFavorite)
                    changed = true
                    item
                }
            }
            if (changed) publish()
            save(corrected)
        }

    suspend fun fromAlbum(readRevision: Long, items: List<MediaItem>) =
        reconcile(readRevision, items) { corrected ->
            val updates = corrected
                .mapNotNull { item ->
                    val id = item.remoteFileId ?: return@mapNotNull null
                    if (id in edits) id to item.isFavorite else null
                }.toMap()
            if (updates.isNotEmpty()) bestEffort { cache(updates) }
            corrected
        }

    private fun publish() = library.publishFavorites(edits.mapValues { it.value.favorite })
}
