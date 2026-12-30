package com.syrok0010.nextgallery.core.database

import androidx.room.withTransaction
import com.syrok0010.nextgallery.core.media.MediaAlias
import com.syrok0010.nextgallery.core.media.MediaAliasKind
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityConflict
import com.syrok0010.nextgallery.core.media.MediaIdentityRecord
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.mediaAliases
import com.syrok0010.nextgallery.core.media.reconcileMediaIdentities
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RoomMediaIdentityRegistry(
    private val database: NextGalleryDatabase,
    private val mediaIdFactory: () -> MediaId = MediaId::generate,
) : MediaIdentityRegistry {
    private val dao = database.mediaIdentityDao()
    private val writes = Mutex()
    private val mutableBindings = MutableStateFlow(MediaIdentityBindings())
    override val bindings = mutableBindings.asStateFlow()

    // Keep commits and publications in the same order, including cancellation after a commit.
    private suspend fun <T> commit(
        write: suspend (MediaIdentityBindings) -> Pair<T, MediaIdentityBindings>,
    ): T =
        writes.withLock {
            withContext(NonCancellable) {
                val (result, next) = database.withTransaction { write(bindings.value) }
                mutableBindings.value = next
                result
            }
        }

    override suspend fun resolve(
        candidates: List<MediaIdentityCandidate>,
    ): MediaIdentityResolution {
        if (candidates.isEmpty()) return MediaIdentityResolution(emptyMap(), emptyMap())

        return commit { current ->
            val rows = lookup(candidates)
            val reconciliation =
                reconcileMediaIdentities(candidates, rows.map { it.record() }, mediaIdFactory)
            persist(rows, reconciliation.records.values)
            val resolution = reconciliation.resolution
            val conflicts = resolution.conflicts
            forEachChunk(resolution.mediaIds.keys - conflicts.keys, dao::deleteConflicts)
            if (conflicts.isNotEmpty()) dao.upsertConflicts(conflicts.values.map { it.toEntity() })
            resolution to current.resolved(reconciliation)
        }
    }

    private suspend fun persist(
        rows: List<MediaIdentityEntity>,
        records: Collection<MediaIdentityRecord>,
    ) {
        val previous = rows.associateBy { it.identity.mediaId }
        val next = records.associate { it.mediaId to it.toEntity() }
        // Release moved keys before inserting or updating the surviving row in this transaction.
        val removed = (previous.keys - next.keys).map { it.value }
        removed.chunked(QUERY_CHUNK_SIZE).forEach { dao.delete(it) }
        val changed = next.filter { (id, row) -> previous[id] != row }
        val (updates, inserts) = changed.values.partition { it.identity.mediaId in previous }
        if (updates.isNotEmpty()) dao.update(updates)
        if (inserts.isNotEmpty()) dao.insert(inserts)
    }

    private suspend fun lookup(
        candidates: List<MediaIdentityCandidate>,
    ): List<MediaIdentityEntity> {
        val exact = mutableListOf<MediaIdentityEntity>()
        forEachChunk(candidates.map { it.source }) { kind, keys ->
            exact += when (kind) {
                MediaSourceKind.Local -> dao.byLocalUris(keys)
                MediaSourceKind.Memories -> dao.byFileIds(keys.map(String::toLong))
            }
        }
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
        return (exact + aliased).distinctBy { it.identity.mediaId }
    }

    private suspend fun forEachChunk(
        sources: Collection<MediaSourceIdentity>,
        action: suspend (MediaSourceKind, List<String>) -> Unit,
    ) {
        sources.groupBy({ it.source }, { it.sourceKey }).forEach { (kind, keys) ->
            keys.distinct().chunked(QUERY_CHUNK_SIZE).forEach { action(kind, it) }
        }
    }

    override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
        if (sources.isEmpty()) return
        commit { current ->
            forEachChunk(sources) { kind, keys ->
                when (kind) {
                    MediaSourceKind.Local -> {
                        dao.deleteLocalOnly(keys)
                        dao.detachLocal(keys)
                    }

                    MediaSourceKind.Memories -> {
                        val ids = keys.map(String::toLong)
                        database.memoriesTimelineDao().deleteFiles(ids)
                        dao.deleteRemoteOnly(ids)
                        dao.detachRemote(ids)
                    }
                }
                dao.deleteConflicts(kind, keys)
            }
            Unit to current.forgotten(sources)
        }
    }

    override suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean =
        commit { current ->
            val row = dao.find(existing) ?: return@commit false to current
            val previous = dao.find(linked)
            val joined = row.record().link(linked, previous?.record())
                ?: return@commit false to current
            persist(listOfNotNull(row, previous), listOf(joined))
            dao.deleteConflicts(linked.source, listOf(linked.sourceKey))
            true to current.linked(linked, joined.mediaId)
        }

    suspend fun conflicts(): List<MediaIdentityConflict> =
        dao.conflicts().map { entity ->
            MediaIdentityConflict(
                source = MediaSourceIdentity(entity.source, entity.sourceKey),
                aliases = mediaAliases(entity.auid, entity.buid),
                conflictingMediaIds = entity.conflictingMediaIds
                    .split(
                        CONFLICT_SEPARATOR,
                    ).filter(String::isNotBlank)
                    .mapTo(mutableSetOf(), ::MediaId),
            )
        }

    private fun MediaIdentityConflict.toEntity() =
        MediaIdentityConflictEntity(
            source = source.source,
            sourceKey = source.sourceKey,
            auid = aliases.valueOf(MediaAliasKind.Auid),
            buid = aliases.valueOf(MediaAliasKind.Buid),
            conflictingMediaIds = conflictingMediaIds
                .map {
                    it.value
                }.sorted()
                .joinToString(CONFLICT_SEPARATOR),
        )

    private companion object {
        // An alias query binds every value twice, once for each side of the identity row.
        const val QUERY_CHUNK_SIZE = 400
        const val CONFLICT_SEPARATOR = "\n"
    }
}

internal fun MediaIdentityEntity.record() =
    MediaIdentityRecord(
        identity,
        localAliases = mediaAliases(localAuid, localBuid),
        remoteAliases = mediaAliases(remoteAuid, remoteBuid),
    )

private fun MediaIdentityRecord.toEntity() =
    MediaIdentityEntity(
        identity = identity,
        localAuid = localAliases.valueOf(MediaAliasKind.Auid),
        localBuid = localAliases.valueOf(MediaAliasKind.Buid),
        remoteAuid = remoteAliases.valueOf(MediaAliasKind.Auid),
        remoteBuid = remoteAliases.valueOf(MediaAliasKind.Buid),
    )

private fun Set<MediaAlias>.valueOf(kind: MediaAliasKind): String? =
    firstOrNull {
        it.kind == kind
    }?.value
