package com.syrok0010.nextgallery.core.database

import androidx.room.withTransaction
import com.syrok0010.nextgallery.core.media.MediaAlias
import com.syrok0010.nextgallery.core.media.MediaAliasKind
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityChange
import com.syrok0010.nextgallery.core.media.MediaIdentityChangeListener
import com.syrok0010.nextgallery.core.media.MediaIdentityRecord
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.mediaAliases
import com.syrok0010.nextgallery.core.media.reconcileMediaIdentities
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RoomMediaIdentityRegistry(
    private val database: MediaIdentityDatabase,
    private val mediaIdFactory: () -> MediaId = MediaId::generate,
) : MediaIdentityRegistry {
    private val dao = database.mediaIdentityDao()
    private val writes = Mutex()
    private val listeners = CopyOnWriteArrayList<MediaIdentityChangeListener>()

    override fun addChangeListener(listener: MediaIdentityChangeListener): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    private fun notifyChanged(change: MediaIdentityChange) {
        listeners.forEach { it.onIdentityChanged(change) }
    }

    // Keep commits and listener notifications in the same order, including cancellation after a commit.
    private suspend fun <T> commit(write: suspend () -> Pair<T, MediaIdentityChange?>): T =
        writes.withLock {
            withContext(NonCancellable) {
                val (result, change) = database.withTransaction { write() }
                if (change != null) notifyChanged(change)
                result
            }
        }

    override suspend fun resolve(
        candidates: List<MediaIdentityCandidate>,
    ): MediaIdentityResolution {
        if (candidates.isEmpty()) return MediaIdentityResolution(emptyMap(), emptyMap())

        return commit {
            val rows = lookup(candidates)
            val reconciliation =
                reconcileMediaIdentities(candidates, rows.map { it.record() }, mediaIdFactory)
            persist(rows, reconciliation.records.values)
            reconciliation.resolution to null
        }
    }

    override suspend fun findMediaIds(
        sources: Collection<MediaSourceIdentity>,
    ): Map<MediaSourceIdentity, MediaId> {
        if (sources.isEmpty()) return emptyMap()
        val uris = mutableSetOf<String>()
        val ids = mutableSetOf<Long>()
        for (source in sources) {
            when (source) {
                is MediaSourceIdentity.Local -> uris += source.uri
                is MediaSourceIdentity.Remote -> ids += source.fileId
            }
        }
        return buildMap(sources.size) {
            if (uris.size > QUERY_CHUNK_SIZE) {
                for (row in dao.allLocalMediaIds()) {
                    if (row.localUri in uris) {
                        put(MediaSourceIdentity.Local(row.localUri), MediaId(row.mediaId))
                    }
                }
            } else if (uris.isNotEmpty()) {
                for (row in dao.byLocalUris(uris)) {
                    row.localUri?.let { put(MediaSourceIdentity.Local(it), MediaId(row.mediaId)) }
                }
            }
            if (ids.size > QUERY_CHUNK_SIZE) {
                for (row in dao.allRemoteMediaIds()) {
                    if (row.fileId in ids) {
                        put(MediaSourceIdentity.Remote(row.fileId), MediaId(row.mediaId))
                    }
                }
            } else if (ids.isNotEmpty()) {
                for (row in dao.byFileIds(ids)) {
                    row.fileId?.let { put(MediaSourceIdentity.Remote(it), MediaId(row.mediaId)) }
                }
            }
        }
    }

    private suspend fun persist(
        rows: List<MediaIdentityEntity>,
        records: Collection<MediaIdentityRecord>,
    ) {
        val previous = rows.associateBy { it.mediaId }
        val next = records.associate { it.mediaId.value to it.toEntity() }
        // Release moved keys before inserting or updating the surviving row in this transaction.
        val removed = (previous.keys - next.keys).toList()
        removed.chunked(QUERY_CHUNK_SIZE).forEach { dao.delete(it) }
        val changed = next.filter { (id, row) -> previous[id] != row }
        val (updates, inserts) = changed.values.partition { it.mediaId in previous }
        if (updates.isNotEmpty()) dao.update(updates)
        if (inserts.isNotEmpty()) dao.insert(inserts)
    }

    private suspend fun lookup(
        candidates: List<MediaIdentityCandidate>,
    ): List<MediaIdentityEntity> {
        val exact = mutableListOf<MediaIdentityEntity>()
        forEachChunk(
            candidates.map { it.source },
            local = { exact += dao.byLocalUris(it) },
            remote = { exact += dao.byFileIds(it) },
        )
        val aliased = candidates
            .flatMapTo(mutableSetOf()) { it.aliases }
            .groupBy { it.kind }
            .flatMap { (kind, aliases) ->
                aliases.map { it.value }.chunked(QUERY_CHUNK_SIZE).flatMap { values ->
                    when (kind) {
                        MediaAliasKind.Auid -> dao.byAuid(values)
                        MediaAliasKind.Buid -> dao.byBuid(values)
                    }
                }
            }
        return (exact + aliased).distinctBy { it.mediaId }
    }

    private suspend fun forEachChunk(
        sources: Collection<MediaSourceIdentity>,
        local: suspend (List<String>) -> Unit,
        remote: suspend (List<Long>) -> Unit,
    ) {
        val uris = mutableSetOf<String>()
        val ids = mutableSetOf<Long>()
        for (source in sources) {
            when (source) {
                is MediaSourceIdentity.Local -> uris += source.uri
                is MediaSourceIdentity.Remote -> ids += source.fileId
            }
        }
        uris.chunked(QUERY_CHUNK_SIZE).forEach { local(it) }
        ids.chunked(QUERY_CHUNK_SIZE).forEach { remote(it) }
    }

    override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
        if (sources.isEmpty()) return
        commit {
            forEachChunk(
                sources,
                local = { uris ->
                    dao.deleteLocalOnly(uris)
                    dao.detachLocal(uris)
                },
                remote = { ids ->
                    dao.deleteRemoteOnly(ids)
                    dao.detachRemote(ids)
                },
            )
            Unit to MediaIdentityChange.Forgotten(sources.toSet())
        }
    }

    override suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean =
        commit {
            val row = dao.find(existing) ?: return@commit false to null
            val previous = dao.find(linked)
            val joined = row.record().link(linked, previous?.record())
                ?: return@commit false to null
            persist(listOfNotNull(row, previous), listOf(joined))
            val change = if (previous?.mediaId == joined.mediaId.value) {
                null
            } else {
                MediaIdentityChange.Linked(linked, joined.mediaId)
            }
            true to change
        }

    override suspend fun retireLocalAliases(presentUris: Set<String>) {
        commit {
            dao
                .localUrisWithAliases()
                .filterNot { it in presentUris }
                .chunked(QUERY_CHUNK_SIZE)
                .forEach { dao.clearLocalAliases(it) }
            Unit to null
        }
    }

    override suspend fun retireRemoteAliases(staleFileIds: Collection<Long>) {
        if (staleFileIds.isEmpty()) return
        commit {
            staleFileIds.distinct().chunked(QUERY_CHUNK_SIZE).forEach { dao.clearRemoteAliases(it) }
            Unit to null
        }
    }

    private companion object {
        // An alias query binds every value twice, once for each side of the identity row.
        const val QUERY_CHUNK_SIZE = 400
    }
}

internal fun MediaIdentityEntity.record() =
    MediaIdentityRecord(
        toIdentity(),
        localAliases = mediaAliases(localAuid, localBuid),
        remoteAliases = mediaAliases(remoteAuid, remoteBuid),
    )

private fun MediaIdentityRecord.toEntity() =
    MediaIdentityEntity(
        mediaId = identity.mediaId.value,
        localUri = identity.localUri,
        fileId = identity.fileId,
        localAuid = localAliases.valueOf(MediaAliasKind.Auid),
        localBuid = localAliases.valueOf(MediaAliasKind.Buid),
        remoteAuid = remoteAliases.valueOf(MediaAliasKind.Auid),
        remoteBuid = remoteAliases.valueOf(MediaAliasKind.Buid),
    )

private fun Set<MediaAlias>.valueOf(kind: MediaAliasKind): String? =
    firstOrNull {
        it.kind == kind
    }?.value
